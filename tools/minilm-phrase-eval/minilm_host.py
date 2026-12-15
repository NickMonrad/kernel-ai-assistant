"""Host port of the production MiniLM intent path, for offline measurement only (not shipped).

Mirrors, with the same source of truth where it is cheap to read it:
- MiniLMPhraseVectorizer.embed: lowercase + trim, WordPiece encode, model output, L2 normalise.
- WordPieceTokenizer.encode (lowerCase=false, the production default).
- MiniLMIntentScorer.score: best and second intent by max dot product, then the confidence and margin gates.
- QuickIntentRouter similarityThreshold and FAST_PATH_INTENTS, parsed from the Kotlin source.

Host float32 output differs from the on-device runtime in the last digits. parity.py reports how far it is
from the committed intent_phrase_vectors.bin.
"""

from __future__ import annotations

import hashlib
import json
import re
import struct
import unicodedata
from dataclasses import dataclass
from pathlib import Path

import numpy as np

REPO_ROOT = Path(__file__).resolve().parents[2]
ASSETS = REPO_ROOT / "app/src/main/assets"
MODEL = ASSETS / "minilm-l6-v2-int8.tflite"
VOCAB = REPO_ROOT / "core/voice/src/lexicon/assets/vocab.txt"
PHRASES = ASSETS / "intent_phrases.json"
VECTORS = ASSETS / "intent_phrase_vectors.bin"
NON_CALENDAR_CORPUS = REPO_ROOT / "core/skills/src/test/resources/non_calendar_corpus.json"
ROUTER_SOURCE = REPO_ROOT / "core/skills/src/main/java/com/kernel/ai/core/skills/QuickIntentRouter.kt"
SCORER_SOURCE = REPO_ROOT / "core/skills/src/main/java/com/kernel/ai/core/skills/MiniLMIntentScorer.kt"

MAX_SEQ_LEN = 64
DIM = 384
BAND_FLOOR = 0.75  # reference band from #2253; the gate itself is the router's similarityThreshold
CLS, SEP, UNK = "[CLS]", "[SEP]", "[UNK]"


def _kotlin_float(source: str, pattern: str) -> float:
    match = re.search(pattern, source)
    if match is None:
        raise RuntimeError(f"Could not find {pattern!r} in Kotlin source")
    return float(match.group(1))


def _strip_kotlin_comments(text: str) -> str:
    return re.sub(r"//[^\n]*", "", text)


@dataclass(frozen=True)
class Gates:
    similarity: float  # QuickIntentRouter.similarityThreshold (classifier hit gate)
    confidence: float  # MiniLMIntentScorer.CONFIDENCE_THRESHOLD
    margin: float  # MiniLMIntentScorer.AMBIGUITY_MARGIN
    fast_path: frozenset[str]  # QuickIntentRouter.FAST_PATH_INTENTS


def load_gates() -> Gates:
    router = ROUTER_SOURCE.read_text(encoding="utf-8")
    scorer = SCORER_SOURCE.read_text(encoding="utf-8")
    similarity = _kotlin_float(router, r"similarityThreshold: Float = ([0-9.]+)f")
    confidence = _kotlin_float(scorer, r"CONFIDENCE_THRESHOLD = ([0-9.]+)f")
    margin = _kotlin_float(scorer, r"AMBIGUITY_MARGIN = ([0-9.]+)f")
    block = re.search(r"FAST_PATH_INTENTS = setOf\((.*?)\n\s*\)", router, re.DOTALL)
    if block is None:
        raise RuntimeError("Could not find FAST_PATH_INTENTS in QuickIntentRouter.kt")
    fast = frozenset(re.findall(r'"([a-z0-9_]+)"', _strip_kotlin_comments(block.group(1))))
    if not fast:
        raise RuntimeError("FAST_PATH_INTENTS parsed empty")
    return Gates(similarity, confidence, margin, fast)


def load_vocab(path: Path = VOCAB) -> dict[str, int]:
    return {token.rstrip("\n"): index for index, token in enumerate(path.read_text(encoding="utf-8").splitlines())}


def _is_punct(char: str) -> bool:
    cp = ord(char)
    if 33 <= cp <= 47 or 58 <= cp <= 64 or 91 <= cp <= 96 or 123 <= cp <= 126:
        return True
    return unicodedata.category(char).startswith("P")


def _is_ws(char: str) -> bool:
    return char in " \t\n\r" or unicodedata.category(char) == "Zs"


def basic_tokenize(text: str) -> list[str]:
    cleaned = "".join(
        c for c in text
        if not (ord(c) in (0, 0xFFFD) or (unicodedata.category(c) in ("Cc", "Cf") and c not in "\t\n\r"))
    )
    tokens: list[str] = []
    buffer: list[str] = []
    for char in cleaned:
        if _is_ws(char):
            if buffer:
                tokens.append("".join(buffer))
                buffer.clear()
        elif _is_punct(char):
            if buffer:
                tokens.append("".join(buffer))
                buffer.clear()
            tokens.append(char)
        else:
            buffer.append(char)
    if buffer:
        tokens.append("".join(buffer))
    return tokens


def wordpiece(word: str, vocab: dict[str, int], max_word_length: int = 200) -> list[str]:
    if len(word) > max_word_length:
        return [UNK]
    pieces: list[str] = []
    start = 0
    while start < len(word):
        end = len(word)
        found = None
        while start < end:
            candidate = word[start:end] if start == 0 else "##" + word[start:end]
            if candidate in vocab:
                found = candidate
                break
            end -= 1
        if found is None:
            return [UNK]
        pieces.append(found)
        start = end
    return pieces


def encode(text: str, vocab: dict[str, int]) -> tuple[np.ndarray, np.ndarray]:
    pieces: list[str] = []
    for token in basic_tokenize(text):
        pieces.extend(wordpiece(token, vocab))
    keep = min(MAX_SEQ_LEN - 2, len(pieces))
    ids = np.zeros(MAX_SEQ_LEN, np.int32)
    mask = np.zeros(MAX_SEQ_LEN, np.int32)
    ids[0] = vocab[CLS]
    mask[0] = 1
    for index in range(keep):
        ids[index + 1] = vocab.get(pieces[index], vocab[UNK])
        mask[index + 1] = 1
    ids[keep + 1] = vocab[SEP]
    mask[keep + 1] = 1
    return ids, mask


class Encoder:
    """Runs the shipped int8 MiniLM TFLite model through LiteRT on the host."""

    def __init__(self, model: Path = MODEL, vocab: Path = VOCAB) -> None:
        from ai_edge_litert.interpreter import Interpreter

        self.vocab = load_vocab(vocab)
        self.interpreter = Interpreter(model_path=str(model), num_threads=2)
        for detail in self.interpreter.get_input_details():
            self.interpreter.resize_tensor_input(detail["index"], [1, MAX_SEQ_LEN])
        self.interpreter.allocate_tensors()
        self.input_indices = [detail["index"] for detail in self.interpreter.get_input_details()]
        self.output_index = self.interpreter.get_output_details()[0]["index"]

    def embed(self, text: str) -> np.ndarray:
        ids, mask = encode(text.lower().strip(), self.vocab)
        # Production passes [inputIds, attentionMask] in input-tensor order.
        self.interpreter.set_tensor(self.input_indices[0], ids[None, :])
        self.interpreter.set_tensor(self.input_indices[1], mask[None, :])
        self.interpreter.invoke()
        vector = self.interpreter.get_tensor(self.output_index)[0].astype(np.float32)
        return vector / np.linalg.norm(vector)


def load_phrase_intents(path: Path = PHRASES) -> dict[str, list[str]]:
    intents = json.loads(path.read_text(encoding="utf-8"))["intents"]
    return {name: list(value["phrases"]) for name, value in intents.items()}


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_committed_vectors(path: Path = VECTORS) -> dict[str, np.ndarray]:
    """Parses the version-1 big-endian asset; layout in docs/minilm-intent-phrase-vectors.md."""
    data = path.read_bytes()
    _dim, intent_count, _phrase_count = struct.unpack(">III", data[12:24])
    offset = 152
    result: dict[str, np.ndarray] = {}
    for _ in range(intent_count):
        (name_length,) = struct.unpack(">I", data[offset:offset + 4])
        offset += 4
        name = data[offset:offset + name_length].decode("utf-8")
        offset += name_length
        (count,) = struct.unpack(">I", data[offset:offset + 4])
        offset += 4
        size = count * DIM * 4
        result[name] = np.frombuffer(data[offset:offset + size], dtype=">f4").reshape(count, DIM).astype(np.float32)
        offset += size
    return result


def committed_source_hashes(path: Path = VECTORS) -> tuple[str, str, str]:
    """The three 32-byte source hashes in the header, in model, vocab, phrases order."""
    data = path.read_bytes()
    return tuple(data[24 + 32 * index:56 + 32 * index].hex() for index in range(3))  # type: ignore[return-value]


def classify(query: np.ndarray, reference: dict[str, np.ndarray], gates: Gates,
             exclude: tuple[str, int] | None = None) -> tuple[str | None, float, float]:
    """MiniLMIntentScorer.score. Returns (classified intent or None, best score, best-minus-second margin)."""
    best_intent: str | None = None
    best = -1.0
    second = -1.0
    for name, vectors in reference.items():
        sims = vectors @ query
        if exclude is not None and exclude[0] == name:
            sims = np.delete(sims, exclude[1])
        score = float(sims.max()) if sims.size else -1.0
        if score > best:
            second, best, best_intent = best, score, name
        elif score > second:
            second = score
    if best_intent is None or best < gates.confidence or best - second < gates.margin:
        return None, best, best - second
    return best_intent, best, best - second
