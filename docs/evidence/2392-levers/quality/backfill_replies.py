"""Backfill reply extraction for saved turn records (#2392).

For every record with a prompt: recompute the reply from its UI nodes (ui_nodes, or the saved
<id>.ui.xml when the record has none) with scripts/run_turns.reply_from_nodes, and classify it with
reply_kind. A reply that is reasoning leaked as content is stored as reply=None; the original text is
kept in reply_v1. Changed replies keep the previous text in reply_v1. Nothing else is rewritten.

Usage: python3 backfill_replies.py <config-dir> [<config-dir> ...]
"""
import glob
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402

TEXT_RE = re.compile(r'text="([^"]*)"')


def nodes_from_xml(path):
    with open(path, encoding="utf-8") as fh:
        return [t for t in TEXT_RE.findall(fh.read()) if t]


def main(dirs):
    for cfg in dirs:
        changed = leaks = answers = skipped = 0
        for path in sorted(glob.glob(os.path.join(cfg, "**", "*.json"), recursive=True)):
            with open(path, encoding="utf-8") as fh:
                d = json.load(fh)
            if not isinstance(d, dict) or "prompt" not in d:
                skipped += 1
                continue
            nodes = d.get("ui_nodes")
            if nodes is None:
                xml = path[:-len(".json")] + ".ui.xml"
                if not os.path.exists(xml):
                    skipped += 1
                    continue
                nodes = nodes_from_xml(xml)
            text, source = r.reply_from_nodes(nodes, d["prompt"])
            kind = r.reply_kind(text)
            if kind == "reasoning_leak":
                leaks += 1
                new_reply = None
            else:
                answers += kind == "answer"
                new_reply = text
            if new_reply != d.get("reply"):
                changed += 1
                d["reply_v1"] = d.get("reply")
                d["reply"] = new_reply
                d["reply_source"] = source
            d["reply_kind"] = kind
            with open(path, "w", encoding="utf-8") as fh:
                json.dump(d, fh, ensure_ascii=False, indent=1)
                fh.write("\n")
        print(f"{cfg}: answers={answers} reasoning_leak={leaks} changed={changed} skipped={skipped}")


if __name__ == "__main__":
    main(sys.argv[1:])
