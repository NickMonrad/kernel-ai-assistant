"""v6 TTS generation (private; never committed). Positives and near-miss negatives, ASR-gated with tiny.en.

Usage:
  gen_v6.py qwen   --model 0.6B|1.7B --kind pos|neg --n N [--target_kept K] [--spellings ...] [--tokens 96]
  gen_v6.py piper  --kind pos|neg --voices V ... [--speeds ...]
  gen_v6.py kokoro --kind pos|neg --voices V ... [--speeds ...]

Every attempt appends one JSON row to logs/v6-gen.jsonl (counts only are reported in git).
Clips are written as v6_*.wav under positives/<engine>/<voice>/ or negatives_adversarial/<engine>/<voice>/.
"""
import argparse
import json
import pathlib
import re
import sys
import time
from fractions import Fraction

import numpy as np
import soundfile as sf
from scipy.signal import resample_poly

from common import ASR, ROOT, TEMPLATES, NEG_PHRASES, HELD_OUT, judge_positive, norm_key, to_16k_mono, hf_snapshot  # noqa: E402
from engines import mark_wake, PIPER_DIR, REF_TXT, REF_WAV  # noqa: E402

REF = REF_WAV
LOG = ROOT / "logs" / "v6-gen.jsonl"
SR = 16000

# New carriers for v6. Every carrier is checked against the #2012 eval phrases below (exact normalised match).
CARRIERS_V6 = [
    "Hey {W}, what's the time in Wellington?",
    "Hey {W}, I need to buy bread and milk.",
    "Hey {W}, switch on the heater please.",
    "Hey {W}, what's the score of the game?",
    "Hey {W}, book a table for two at seven.",
    "Hey {W}, how far is it to the airport?",
    "Hey {W}, read the headlines for me.",
    "Hey {W}, who won the match last night?",
    "Hey {W}, is the front door locked?",
    "Hey {W}, start the dishwasher now.",
    "Hey {W}, how long will the oven take?",
    "Hey {W}, remind me about the dentist on Friday.",
    "Hey {W}, what's the temperature outside?",
    "Hey {W}, play my morning playlist.",
    "Hey {W}, set a reminder for the bins.",
    "Hey {W}, how do you spell necessary?",
    "Hey {W}, can you hear me at the back?",
    "Hey {W}, call my brother please.",
    "Hey {W}, what's the traffic like on the motorway?",
    "Hey {W}, turn the fan up a bit.",
    "Hey {W}. Are you still there?",
    "Hey {W}. What's on tonight?",
    "Hey {W}, the washing is done, right?",
    "Hey... {W}, can you help me with something?",
    "Hey, {W}, I have a question.",
    "Hey {W}! Good news, the bus is early.",
    "Hey {W}? Are you there, or what?",
    "Right, hey {W}, one more thing.",
    "Hey {W}, is it a public holiday on Monday?",
    "Hey {W}, tell me something interesting.",
    "Yeah, hey {W}, what's the weather?",
    "Hey {W}, skip this song.",
    "Hey {W}, lock the back gate.",
    "Hey {W}, when is high tide today?",
    "Hey {W}, convert ten dollars into euros.",
    "Hey {W}, what's a good name for a puppy?",
]

# #2012 eval phrases (GENUINE and NEAR_MISS values). Read from the harness file so the check
# is against the real eval set, not a copy.
EVAL_NORM = HELD_OUT
for _t in CARRIERS_V6:
    assert norm_key(_t.format(W="Jandal")) not in EVAL_NORM, _t
    assert norm_key(_t.format(W="Jandle")) not in EVAL_NORM, _t

# Positive spellings. Jan-dull scored 0/10 on Qwen (see README); the spelling test picks replacements.
SPELL_CANDIDATES = ["Jandal", "Jandle", "Jandahl", "Jundal", "Jandull"]

# Near-miss phrases: owner list (29 Nov) plus NEG_PHRASES from common.py (already filtered against the eval set).
OWNER_NEAR_MISS = [
    "Hey handle", "Hey Randall", "Hey sandal", "Hey dental", "Hey Jan", "Hey Daniel", "Hey channel",
    "Hey candle", "Hey vandal", "Jandal", "Hey Siri", "Hey Google", "OK Jandal", "Hey there",
    "Hey Jandals are", "Hey, handle that", "Hey, sandals are by the door",
]
NEAR_MISS_V6 = list(dict.fromkeys(OWNER_NEAR_MISS + [p for p in NEG_PHRASES if p not in OWNER_NEAR_MISS]))
WAKE_HEY_RE = re.compile(r"\bhey\W*(?:jandal|jandle|jandel)\b")


def judge_negative_v6(asr_text):
    """Negatives are rejected only when the TTS clip actually says the wake phrase (hey + jandal)."""
    if WAKE_HEY_RE.search(asr_text.lower()):
        return False, "asr-says-wake"
    return True, "kept"


def log_row(row):
    LOG.parent.mkdir(parents=True, exist_ok=True)
    with LOG.open("a") as fh:
        fh.write(json.dumps(row) + "\n")


def write_clip(path: pathlib.Path, x: np.ndarray):
    path.parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(path), x, SR, subtype="PCM_16")


def rate_change(x: np.ndarray, speed: float) -> np.ndarray:
    """speed > 1 is faster and shorter. Fraction limited to keep the filter cheap."""
    if abs(speed - 1.0) < 1e-6:
        return x
    f = Fraction(1.0 / speed).limit_denominator(100)
    return resample_poly(x, f.numerator, f.denominator).astype(np.float32)


def judge(kind, text):
    return judge_positive(text) if kind == "pos" else judge_negative_v6(text)


def qwen_items(kind, n, spellings, seed0, speed=1.0):
    items = []
    if kind == "pos":
        for i in range(n):
            carrier = CARRIERS_V6[i % len(CARRIERS_V6)] if i % 3 else TEMPLATES[i % len(TEMPLATES)]
            sp = spellings[i % len(spellings)]
            speed = [1.0, 0.92, 1.08][(i // len(CARRIERS_V6)) % 3]
            items.append({"text": carrier.format(W=sp), "carrier": i % len(CARRIERS_V6), "spelling": sp,
                          "seed": seed0 + i, "speed": speed})
    else:
        for i in range(n):
            p = NEAR_MISS_V6[i % len(NEAR_MISS_V6)]
            items.append({"text": p, "carrier": i % len(NEAR_MISS_V6), "spelling": "", "seed": seed0 + i, "speed": speed})
    return items


def run_qwen(args):
    import torch
    from qwen_tts import Qwen3TTSModel
    torch.set_num_threads(16)
    repo = "models--Qwen--Qwen3-TTS-12Hz-0.6B-Base" if args.model == "0.6B" else "models--Qwen--Qwen3-TTS-12Hz-1.7B-Base"
    dtype = torch.float32 if args.model == "0.6B" else torch.bfloat16
    m = Qwen3TTSModel.from_pretrained(hf_snapshot(repo), device_map="cpu", dtype=dtype)
    prompt = m.create_voice_clone_prompt(ref_audio=str(REF), ref_text=REF_TXT.read_text().strip(), x_vector_only_mode=False)
    asr = ASR()
    engine = f"qwen3-{args.model.lower().replace('.', '')}"
    voice = "owner-clone"
    out_dir = ROOT / ("positives" if args.kind == "pos" else "negatives_adversarial") / engine / voice
    spellings = args.spellings or ["Jandal"]
    items = qwen_items(args.kind, args.n, spellings, args.seed0, args.speed)
    kept = total = 0
    for k, it in enumerate(items):
        if args.target_kept and kept >= args.target_kept:
            break
        torch.manual_seed(it["seed"])
        t0 = time.time()
        wavs, sr = m.generate_voice_clone(text=[it["text"]], language=["English"], voice_clone_prompt=[prompt[0]],
                                          do_sample=True, max_new_tokens=args.tokens)
        gen_s = time.time() - t0
        x = rate_change(to_16k_mono(wavs[0], sr), it["speed"])
        ok, reason = judge(args.kind, asr.transcribe(x))
        total += 1
        tag = f"{it['carrier']:03d}_{it['spelling'].lower() or 'nm'}_s{it['seed']}_x{int(it['speed'] * 100)}"
        if ok:
            kept += 1
            write_clip(out_dir / f"q6_{args.model.lower().replace('.', '')}_{tag}.wav", x)
        log_row({"engine": engine, "kind": args.kind, "voice": voice, "idx": k, "carrier": it["carrier"],
                 "spelling": it["spelling"], "seed": it["seed"], "speed": it["speed"], "keep": ok,
                 "reason": reason, "gen_s": round(gen_s, 1), "dur_s": round(len(x) / SR, 2),
                 "text_kind": "near-miss" if args.kind == "neg" else "wake"})
        print(f"[{k + 1}/{len(items)}] kept={kept}/{total} gen_s={gen_s:.1f} {reason}", flush=True)
    print(f"finished engine={engine} kind={args.kind} kept={kept} of {total}", flush=True)


def run_piper(args):
    from piper import PiperVoice
    from piper import SynthesisConfig
    asr = ASR()
    rows = 0
    for voice in args.voices:
        pv = PiperVoice.load(str(PIPER_DIR / f"{voice}.onnx"))
        out_dir = ROOT / ("positives" if args.kind == "pos" else "negatives_adversarial") / "piper" / voice
        texts = list(enumerate(CARRIERS_V6[::args.carrier_step])) if args.kind == "pos" else list(enumerate(NEAR_MISS_V6))
        kept = total = 0
        for speed in args.speeds:
            for i, t in texts:
                spelling = args.spellings[i % len(args.spellings)] if args.kind == "pos" else ""
                text = t.format(W=spelling) if args.kind == "pos" else t
                chunks = list(pv.synthesize(text, syn_config=SynthesisConfig(length_scale=1.0 / speed)))
                x = np.concatenate([c.audio_int16_array for c in chunks]).astype(np.float32) / 32768.0
                x = to_16k_mono(x, chunks[0].sample_rate)
                ok, reason = judge(args.kind, asr.transcribe(x))
                total += 1
                if ok:
                    kept += 1
                    write_clip(out_dir / f"v6_{i:03d}_{spelling.lower() or 'nm'}_x{int(speed * 100)}.wav", x)
                log_row({"engine": "piper", "kind": args.kind, "voice": voice, "idx": i, "carrier": i,
                         "spelling": spelling, "seed": 0, "speed": speed, "keep": ok, "reason": reason,
                         "dur_s": round(len(x) / SR, 2),
                         "text_kind": "near-miss" if args.kind == "neg" else "wake"})
                rows += 1
        print(f"piper {voice} kind={args.kind} kept={kept}/{total}", flush=True)
    print(f"piper done rows={rows}", flush=True)


def run_kokoro(args):
    from kokoro import KPipeline
    asr = ASR()
    first = KPipeline(lang_code="a", device="cpu")
    pipes = {"a": first, "b": KPipeline(lang_code="b", model=first.model, device="cpu")}
    for voice in args.voices:
        pipe = pipes["b" if voice.startswith("b") else "a"]
        out_dir = ROOT / ("positives" if args.kind == "pos" else "negatives_adversarial") / "kokoro-82m" / voice
        texts = list(enumerate(CARRIERS_V6[::args.carrier_step])) if args.kind == "pos" else list(enumerate(NEAR_MISS_V6))
        kept = total = 0
        for speed in args.speeds:
            for i, t in texts:
                spelling = args.spellings[i % len(args.spellings)] if args.kind == "pos" else ""
                text = mark_wake(t.format(W=spelling)) if args.kind == "pos" else mark_wake(t)
                parts = [r.audio.detach().cpu().numpy() for r in pipe(text, voice=voice, speed=speed) if r.audio is not None]
                x = to_16k_mono(np.concatenate(parts).astype(np.float32), 24000)
                ok, reason = judge(args.kind, asr.transcribe(x))
                total += 1
                if ok:
                    kept += 1
                    write_clip(out_dir / f"v6_{i:03d}_{spelling.lower() or 'nm'}_x{int(speed * 100)}.wav", x)
                log_row({"engine": "kokoro-82m", "kind": args.kind, "voice": voice, "idx": i, "carrier": i,
                         "spelling": spelling, "seed": 0, "speed": speed, "keep": ok, "reason": reason,
                         "dur_s": round(len(x) / SR, 2),
                         "text_kind": "near-miss" if args.kind == "neg" else "wake"})
        print(f"kokoro {voice} kind={args.kind} kept={kept}/{total}", flush=True)


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="engine", required=True)
    q = sub.add_parser("qwen")
    q.add_argument("--model", choices=["0.6B", "1.7B"], default="0.6B")
    q.add_argument("--kind", choices=["pos", "neg"], required=True)
    q.add_argument("--n", type=int, required=True)
    q.add_argument("--target_kept", type=int, default=0)
    q.add_argument("--spellings", nargs="*", default=None)
    q.add_argument("--tokens", type=int, default=96)
    q.add_argument("--seed0", type=int, default=5000)
    q.add_argument("--speed", type=float, default=1.0, help="neg only: time-stretch applied to every take (take 2 uses 0.92)")
    for name in ("piper", "kokoro"):
        p = sub.add_parser(name)
        p.add_argument("--kind", choices=["pos", "neg"], required=True)
        p.add_argument("--voices", nargs="+", required=True)
        p.add_argument("--speeds", nargs="+", type=float, default=[0.92, 1.0, 1.08])
        p.add_argument("--carrier_step", type=int, default=2, help="use every Nth v6 carrier")
        p.add_argument("--spellings", nargs="+", default=["Jandal", "Jandle"])
    args = ap.parse_args()
    {"qwen": run_qwen, "piper": run_piper, "kokoro": run_kokoro}[args.engine](args)


if __name__ == "__main__":
    main()
