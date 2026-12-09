#!/usr/bin/env python3
"""Blind A/B pairs for reviewer judgement (#2392).

usage: blind_pairs.py <labelX> <labelY> [--seed N]
Pairs every turn scored LLM in both runs (same id and turn). For each pair the two replies are
placed as A and B in random order. blind_pairs.json holds ids and replies only. blind_key.json
(kept separate, for the owner) maps each pair to the labels. Prompts are not in the blind file;
look them up by id in prompts.json.
"""
import json
import os
import random
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def scored_turns(label):
    d = json.load(open(os.path.join(HERE, label, "scores.json")))
    out = {}
    for r in d["rows"]:
        if r.get("status") in ("pass", "fail", "args_unverified", "incomplete"):
            out[(r["id"], r["turn"])] = r
    return out


def main():
    x, y = sys.argv[1], sys.argv[2]
    seed = int(sys.argv[sys.argv.index("--seed") + 1]) if "--seed" in sys.argv else 2392
    rng = random.Random(seed)
    tx, ty = scored_turns(x), scored_turns(y)
    keys = sorted(set(tx) & set(ty))
    blind, key = [], {}
    for n, k in enumerate(keys, 1):
        pid = f"p{n:03d}"
        rx, ry = tx[k]["reply"], ty[k]["reply"]
        if rng.random() < 0.5:
            a, b, mapping = rx, ry, {"A": x, "B": y}
        else:
            a, b, mapping = ry, rx, {"A": y, "B": x}
        blind.append({"pair": pid, "id": k[0], "turn": k[1], "reply_A": a, "reply_B": b})
        key[pid] = mapping
    with open(os.path.join(HERE, "blind_pairs.json"), "w") as f:
        json.dump(blind, f, indent=2, ensure_ascii=False)
    with open(os.path.join(HERE, "blind_key.json"), "w") as f:
        json.dump({"seed": seed, "key": key}, f, indent=2)
    print(f"{len(blind)} pairs; key written to blind_key.json")


if __name__ == "__main__":
    main()
