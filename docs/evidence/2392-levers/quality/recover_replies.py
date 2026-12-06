#!/usr/bin/env python3
"""Recover empty replies from UI dumps (#2392).

usage: recover_replies.py <label>

run_turns.reply_from_nodes returns '' when the prompt text in the UI is cut off with '…' and the
reply text sits in a node that does not match the prompt (long prompts with pasted paragraphs).
This fills reply only where generation stopped COMPLETE and reply is empty. The recovered text is
the long UI text nodes that are not the user's bubble (the bubble starts with the first 30 chars of
the prompt). Each recovered turn gets "reply_recovered": true so the raw record shows it.
"""
import html
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def recover(ui_xml_path, prompt):
    x = open(ui_xml_path, encoding="utf-8").read()
    nodes = [html.unescape(m) for m in re.findall(r'text="([^"]*)"', x)]
    head = prompt[:30]
    keep = [n for n in nodes if len(n) > 30 and not n.startswith(head) and not n.endswith("…")]
    return " ".join(keep).strip()


def main():
    label = sys.argv[1]
    base = os.path.join(HERE, label)
    path = os.path.join(base, "results.json")
    data = json.load(open(path))
    fixed = []
    for entry in data["results"]:
        for turn in entry["turns"]:
            if turn.get("reply") or not turn.get("generation_stopped", True) or "error" in turn:
                continue
            ui = os.path.join(base, f"{entry['id']}-t{turn['turn']}.ui.xml")
            if not os.path.exists(ui):
                continue
            text = recover(ui, turn["prompt"])
            if text:
                turn["reply"] = text
                turn["reply_recovered"] = True
                fixed.append(f"{entry['id']}-t{turn['turn']}")
    with open(path, "w") as f:
        json.dump(data, f, indent=2, ensure_ascii=False)
    print("recovered:", fixed)


if __name__ == "__main__":
    main()
