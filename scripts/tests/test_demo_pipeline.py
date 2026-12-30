"""Unit tests for the #1736 demo capture runner and edit pipeline (no device, no ffmpeg)."""

from __future__ import annotations

import io
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
import unittest.mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import demo_capture as cap  # noqa: E402
import demo_edit as edit  # noqa: E402

UI_XML = """<?xml version='1.0' encoding='UTF-8'?>
<hierarchy rotation="0">
  <node text="" class="android.widget.FrameLayout" content-desc="" bounds="[0,0][1080,2316]">
    <node text="Actions" class="android.widget.TextView" content-desc="" bounds="[400,2200][680,2300]" />
    <node text="" class="android.widget.EditText" content-desc="" bounds="[40,2000][900,2100]" />
    <node text="" class="android.view.View" content-desc="Send" bounds="[920,2000][1040,2100]" />
    <node text="Actions history" class="android.widget.TextView" content-desc="" bounds="[0,100][500,200]" />
  </node>
</hierarchy>"""


class ShotListTest(unittest.TestCase):
    def test_shots_json_is_consistent(self):
        data = cap.load_shots()
        ids = {s["id"] for s in data["shots"]}
        self.assertEqual(data["intro_order"], ["S00", "S01", "S02", "S03", "S04", "S05", "S06", "S07A", "S07B"])
        kinds = {"launch", "restart", "tap", "type", "wait", "wait_gone", "sleep", "key", "shell", "host", "open_url",
                 "home_page", "tap_xy", "voice", "wait_speech"}
        for shot in data["shots"]:
            self.assertTrue(shot["caption"], shot["id"])
            for step in shot["steps"] + shot.get("teardown", []) + shot.get("setup", []):
                self.assertIn(step["do"], kinds, shot["id"])
            if shot.get("model"):
                self.assertTrue(any(s.get("compress") for s in shot["steps"]),
                                f"{shot['id']} model wait must be marked for compression")
        self.assertTrue(set(data["intro_order"]) <= ids)
        # Variants keep the intro's order and length, swapping single shots (decision 17).
        for name, order in data.get("intro_variants", {}).items():
            self.assertTrue(set(order) <= ids, name)
            self.assertEqual(len(order), len(data["intro_order"]), name)
        self.assertIn("S05K", data["intro_variants"]["kiwi"])
        # S03 must not leave its timer and alarm behind (review of #1737).
        s03 = next(s for s in data["shots"] if s["id"] == "S03")
        self.assertEqual([st["text"] for st in s03["teardown"] if st["do"] == "type"],
                         ["Cancel the timer", "Cancel my 7am alarm"])

    def test_intro_order_and_captions_match_review(self):
        by_id = {s["id"]: s for s in cap.load_shots()["shots"]}
        self.assertEqual(by_id["S01"]["caption"], 'Optional "Hey Jandal" wake word')
        self.assertNotIn("hands-free", by_id["S01"]["caption"].lower())
        self.assertEqual(by_id["S02"]["caption"], "Lists that understand Kiwi")
        self.assertEqual(by_id["S03"]["caption"], "Timers and alarms, instantly")
        # Spoken in Lokhor's cloned voice (input only), recognised by the Android native engine.
        spoken = {sid: [(st["fixture"], st["says"]) for st in by_id[sid]["steps"] if st["do"] == "voice"]
                  for sid in ("S02", "S04", "S06")}
        self.assertEqual(spoken["S02"], [("demo_s02_bananas", "Stick bananas on the grocery list")])
        self.assertEqual([f for f, _ in spoken["S04"]],
                         ["demo_s04_remember_coffee", "demo_s04_ask_coffee", "demo_s04_ask_birthday"])
        self.assertEqual(spoken["S06"], [("demo_s06_weather", "What's the weather like in Wellington?")])
        # S01 uses the cloned voice too, never the private natural_wake recording.
        s01 = next(st for st in by_id["S01"]["steps"] if st["do"] == "host")
        self.assertEqual(s01["args"], ["--sequence", "demo_s01_wake,demo_s01_time"])
        for sid in ("S01", "S02", "S04", "S06"):
            self.assertTrue(by_id[sid].get("needs_source_device"), sid)
            # Voice plays at real speed so the mixed-in audio stays in sync.
            self.assertFalse(any(st.get("compress") for st in by_id[sid]["steps"]
                                 if st["do"] in ("voice", "host")), sid)
        # S07B shows the item on the user's own server, in the S23U browser (Nick, 7 Nov 2026).
        self.assertNotIn("device", by_id["S07B"])
        self.assertIn({"do": "open_url", "env": "DEMO_NC_SERVER", "path_env": "DEMO_NC_TASKS_PATH"},
                      [{k: st.get(k) for k in ("do", "env", "path_env")} for st in by_id["S07B"]["steps"]])
        # Opening the list directly keeps the Tasks sidebar (other accounts' lists) off camera.
        self.assertNotIn("tap", [st["do"] for st in by_id["S07B"]["steps"]])

    def test_airplane_badge_only_on_offline_block(self):
        data = cap.load_shots()
        by_id = {s["id"]: s for s in data["shots"]}
        offline = [sid for sid in data["intro_order"] if by_id[sid].get("offline")]
        self.assertEqual(offline, ["S00", "S01", "S02", "S03", "S04", "S05"])
        for sid in ("S06", "S07A", "S07B"):
            self.assertFalse(by_id[sid].get("offline"), f"{sid} needs the network; never under the badge")

    def test_nextcloud_shots_require_blur(self):
        by_id = {s["id"]: s for s in cap.load_shots()["shots"]}
        for sid in ("S07A", "S07B"):
            self.assertEqual(by_id[sid]["redact_env"], ["DEMO_NC_SERVER", "DEMO_NC_USER"])
        with unittest.mock.patch.dict("os.environ", {"DEMO_NC_SERVER": "", "DEMO_NC_USER": "u"}):
            with self.assertRaises(cap.CaptureError):
                cap.redact_values(by_id["S07A"])
        with unittest.mock.patch.dict("os.environ", {"DEMO_NC_SERVER": "cloud.example", "DEMO_NC_USER": "u"}):
            self.assertEqual(cap.redact_values(by_id["S07A"]), ["cloud.example", "u"])

    def test_second_device_shots_cannot_be_offline(self):
        bad = {"shots": [{"id": "X", "device": "second", "offline": True, "steps": []}]}
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "shots.json"
            path.write_text(json.dumps(bad))
            with self.assertRaises(cap.CaptureError):
                cap.load_shots(path)

    def test_title_card_slogan_and_icon(self):
        data = json.loads(edit.SHOTS_FILE.read_text())
        self.assertEqual(data["title_card"]["lines"], ["Can you handle the Jandal?"])
        svg = edit.icon_svg()
        self.assertIsNotNone(svg)
        self.assertIn('viewBox="0 0 108 108"', svg)  # whole jandal, not the 72-unit safe zone
        self.assertIn("#4F7942", svg)  # the launcher background green

    @unittest.skipUnless(edit.pillow_available(), "Pillow not installed")
    def test_style_b_caption_layer(self):
        from PIL import Image
        with tempfile.TemporaryDirectory() as tmp:
            font = edit.find_font(None)
            out = edit.caption_layer("Remembers what matters — stored on your device", font, Path(tmp) / "c.png")
            im = Image.open(out)
            self.assertEqual((im.mode, im.size), ("RGBA", (edit.W, edit.H)))
            self.assertEqual(im.getpixel((5, 5))[3], 0)  # transparent outside the pill
            row = edit.H - 215
            pixels = [im.getpixel((x, row)) for x in range(0, edit.W, 4)]
            self.assertTrue(any(p[:3] == edit.GREEN and p[3] == 255 for p in pixels))  # accent bar
            self.assertTrue(any(p[3] >= 200 and p[:3] != (255, 255, 255) for p in pixels))  # glass fill
            badge = edit.corner_layer("Airplane mode", "✈", font, Path(tmp) / "b.png", right=True)
            self.assertGreater(Image.open(badge).getpixel((edit.W - 60, 96))[3], 0)  # top-right pill

    def test_caption_fades_in_and_out(self):
        args = edit.styled_overlay_args(Path("j.mp4"), Path("c.png"), None, {}, seconds=8.0)
        graph = args[args.index("-filter_complex") + 1]
        self.assertIn("fade=in:st=0:d=0.25:alpha=1", graph)
        self.assertIn("fade=out:st=7.750:d=0.25:alpha=1", graph)
        self.assertNotIn("fade=out", edit.styled_overlay_args(Path("j.mp4"), Path("c.png"), None, {})[-3])

    def test_end_card_variants(self):
        data = json.loads(edit.SHOTS_FILE.read_text())
        beta = edit.select_end_card(data, "beta")
        launch = edit.select_end_card(data, "launch")
        self.assertTrue(any("Join the beta" in line for line in beta["lines"]))
        self.assertFalse(any("Google Play" in line for line in beta["lines"]))
        self.assertTrue(any("Free on Google Play" in line for line in launch["lines"]))
        with self.assertRaises(edit.EditError):
            edit.select_end_card(data, "draft")

    def test_select_shots(self):
        data = cap.load_shots()
        self.assertEqual([s["id"] for s in cap.select_shots(data, "S03,S01")], ["S03", "S01"])
        with self.assertRaises(cap.CaptureError):
            cap.select_shots(data, "S99")


class UiHelpersTest(unittest.TestCase):
    def test_escape_input_text(self):
        self.assertEqual(cap.escape_input_text("What's my coffee?"), "What\\'s%smy%scoffee\\?")
        self.assertEqual(cap.escape_input_text("10 minutes"), "10%sminutes")

    def test_find_node_exact_before_substring(self):
        self.assertEqual(cap.find_node(UI_XML, text="Actions"), (540, 2250))
        self.assertEqual(cap.find_node(UI_XML, desc="Send"), (980, 2050))
        self.assertEqual(cap.find_node(UI_XML, cls="android.widget.EditText"), (470, 2050))
        self.assertEqual(cap.find_node(UI_XML, text="history"), (250, 150))
        self.assertIsNone(cap.find_node(UI_XML, desc="Cancel response"))
        self.assertIsNone(cap.find_node("not xml", text="x"))

    def test_nodes_containing(self):
        xml = UI_XML.replace('text="Actions history"', 'text="Signed in as Demo-User on cloud.example"')
        self.assertEqual(cap.nodes_containing(xml, ["demo-user", "cloud.example"]), [(0, 100, 500, 200)])
        self.assertEqual(cap.nodes_containing(xml, [""]), [])
        hidden = xml.replace('bounds="[0,100][500,200]"', 'bounds="[0,0][0,0]"')
        self.assertEqual(cap.nodes_containing(hidden, ["demo-user"]), [])  # zero-size node
        self.assertEqual(cap.nodes_containing("not xml", ["x"]), [])

    def test_airplane_commands(self):
        self.assertEqual(cap.airplane_commands(True),
                         ["cmd connectivity airplane-mode enable", "cmd wifi set-wifi-enabled disabled"])
        self.assertEqual(cap.airplane_commands(False),
                         ["cmd connectivity airplane-mode disable", "cmd wifi set-wifi-enabled enabled"])

    def test_validated_network_is_the_active_default_only(self):
        # Shapes from the S21 (Android 15): an IMS-only mobile network carries EVER_VALIDATED
        # and IS_VALIDATED, but only the active default network counts.
        mobile = ("  NetworkAgentInfo{network{111}  ni{MOBILE[LTE] CONNECTED extra: IMS} "
                  "Score(Policies : EVER_EVALUATED&EVER_VALIDATED&IS_VALIDATED ; KeepConnected : 0)")
        wifi = ("  NetworkAgentInfo{network{112}  ni{WIFI CONNECTED extra: } "
                "Score(Policies : TRANSPORT_PRIMARY&EVER_VALIDATED&IS_VALIDATED ; KeepConnected : 0)")
        self.assertTrue(cap.has_validated_network(f"Active default network: 112\n{mobile}\n{wifi}"))
        self.assertFalse(cap.has_validated_network(f"Active default network: none\n{mobile}\n{wifi}"))
        self.assertFalse(cap.has_validated_network(
            f"Active default network: 112\n{mobile}\n{wifi.replace('&IS_VALIDATED', '')}"))
        # network{11} must not match network{112}
        self.assertFalse(cap.has_validated_network(f"Active default network: 11\n{wifi}"))

    def test_lead_in_from_anchor(self):
        # S23U measurement: app appeared at 1.573 s in the clip, am start -W returned at 0.122 s.
        self.assertAlmostEqual(cap.lead_in_from_anchor([1.573, 4.268], 0.122), 1.451)
        self.assertIsNone(cap.lead_in_from_anchor([], 0.1))
        self.assertIsNone(cap.lead_in_from_anchor([9.0], 0.1))  # implausible: no launch frame
        log = "[Parsed_showinfo_1 @ 0x0] n:0 pts:1 pts_time:1.573 duration:1\n... pts_time:4.268 ..."
        self.assertEqual(cap.scene_changes(log), [1.573, 4.268])

    def test_first_big_change_ignores_small_changes(self):
        base = bytes([20] * 100)
        clock_tick = bytes([20] * 98 + [200, 200])        # a couple of pixels change
        app = bytes([20] * 40 + [120] * 60)               # most of the frame changes
        self.assertEqual(cap.first_big_change([base, clock_tick, clock_tick, app, app], 15), [0.2])
        self.assertEqual(cap.first_big_change([base, clock_tick], 15), [])
        self.assertEqual(cap.first_big_change([], 15), [])

    def test_count_matches_and_root_size(self):
        self.assertEqual(cap.count_matches(UI_XML, "actions"), 2)
        self.assertEqual(cap.count_matches("not xml", "x"), 0)
        self.assertEqual(cap.root_size(UI_XML), (1080, 2316))

    def test_shade_open(self):
        self.assertFalse(cap.shade_open(f'<node package="{cap.DEFAULT_PACKAGE}" /><node package="{cap.DEFAULT_PACKAGE}" />'))
        self.assertTrue(cap.shade_open('<node package="com.android.systemui" /><node package="com.android.systemui" />'
                                       f'<node package="{cap.DEFAULT_PACKAGE}" />'))
        self.assertFalse(cap.shade_open(UI_XML))

    def test_redact_needles(self):
        self.assertEqual(cap.redact_needles(["https://cloud.example/", "Demo"]),
                         ["https://cloud.example/", "cloud.example/", "cloud.example", "example", "Demo"])
        needles = cap.redact_needles(["https://nextcloud.someone-home.duckdns.org", "demo-user"])
        self.assertIn("someone-home", needles)  # survives "nextcloud.someone-home.duck…"
        self.assertNotIn("nextcloud", needles)  # would blur "Sync with Nextcloud"
        self.assertNotIn("duckdns", needles)

    def test_load_env_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "demo.env"
            f.write_text("# test account\nDEMO_NC_SERVER=https://cloud.example\nexport DEMO_NC_USER='demo'\n"
                         "DEMO_WAKE_CMD=\"python3 scripts/demo_wake.py --source X\"\n\nnot a line\n")
            env = {"DEMO_NC_USER": "already-set"}
            self.assertEqual(cap.load_env_file(f, env), ["DEMO_NC_SERVER", "DEMO_WAKE_CMD"])
            self.assertEqual(env, {"DEMO_NC_USER": "already-set", "DEMO_NC_SERVER": "https://cloud.example",
                                   "DEMO_WAKE_CMD": "python3 scripts/demo_wake.py --source X"})
            self.assertEqual(cap.load_env_file(Path(tmp) / "missing.env", {}), [])

    def test_unlock_pin_is_read_privately(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "device.env"
            f.write_text("S23U_PIN=1234\n")
            env = {"DEMO_UNLOCK_PIN_FILE": str(f)}
            self.assertEqual(cap.unlock_pin(env), "1234")
            self.assertNotIn("S23U_PIN", env)  # never copied into the environment
            self.assertIsNone(cap.unlock_pin({}))
            f.write_text("S23U_PIN=not-a-pin\n")
            self.assertIsNone(cap.unlock_pin(env))

    def test_unlock_failure_does_not_leak_the_pin(self):
        dev = cap.Device("SERIAL", "pkg", adb="adb")

        def fake_run(*args, timeout=30, guard=True):
            self.assertFalse(guard)  # unlock is exempt from the focus guard
            if args[:3] == ("shell", "input", "text"):
                raise cap.CaptureError(f"adb failed ({' '.join(args)}): boom")
            return ""

        dev.run = fake_run
        with self.assertRaises(cap.CaptureError) as ctx:
            with unittest.mock.patch.object(cap.time, "sleep"):
                dev.unlock("98765")
        self.assertNotIn("98765", str(ctx.exception))
        self.assertIsNone(ctx.exception.__cause__)

    def test_intro_typing_is_sped_up_with_a_marker(self):
        data = cap.load_shots()
        by_id = {s["id"]: s for s in data["shots"]}
        for sid in data["intro_order"]:
            for st in by_id[sid]["steps"]:
                if st["do"] == "type":
                    self.assertTrue(st.get("compress") and st.get("compress_to", 9) <= 1.0, sid)

    def test_s00_navigates_off_camera(self):
        s00 = next(s for s in cap.load_shots()["shots"] if s["id"] == "S00")
        self.assertEqual([st["do"] for st in s00["setup"]], ["home_page"])
        self.assertNotIn("home_page", [st["do"] for st in s00["steps"]])

    def test_home_page_without_swipe_count_fails_closed(self):
        calls = []
        dev = cap.Device("SERIAL", "pkg", adb="adb")
        dev.run = lambda *args, timeout=30: calls.append(args) or ""
        runner = cap.ShotRunner(dev, 0.0, cap.StepLog())
        with unittest.mock.patch.dict(cap.os.environ, {}, clear=False):
            cap.os.environ.pop("DEMO_HOME_SWIPES", None)
            with self.assertRaises(cap.CaptureError):
                runner.run_step({"do": "home_page", "swipes_env": "DEMO_HOME_SWIPES"})
        self.assertEqual(calls, [])  # nothing done on the device

    def test_every_shot_starts_with_the_sync_anchor(self):
        for shot in cap.load_shots()["shots"]:
            first_active = next(st["do"] for st in shot["steps"] if st["do"] != "sleep")
            self.assertIn(first_active, ("launch", "restart"), shot["id"])


class PlanTest(unittest.TestCase):
    def take(self, compress):
        return {
            "lead_in_s": 2.0,
            "duration_s": 60.0,
            "events": [
                {"do": "launch", "start": 0.0, "end": 1.5},
                {"do": "tap", "start": 1.5, "end": 3.0},
                {"do": "type", "start": 3.0, "end": 6.0},
            ],
            "compress": compress,
        }

    def test_cuts_navigation_and_keeps_real_time(self):
        segs = edit.plan_segments(self.take([]))
        self.assertEqual(len(segs), 1)
        self.assertAlmostEqual(segs[0].src_start, 4.4)  # lead 2.0 + first input 3.0 - pre-roll 0.6
        self.assertAlmostEqual(segs[0].src_end, 62.0)
        self.assertEqual(segs[0].speed, 1.0)
        self.assertEqual(edit.marker_windows(segs), [])

    def test_compressed_wait_gets_marker_for_whole_span(self):
        segs = edit.plan_segments(self.take([{"start": 6.0, "end": 50.0}]), max_wait=2.5)
        self.assertEqual([s.speed for s in segs], [1.0, 17.6, 1.0])
        self.assertAlmostEqual(segs[1].out_len, 2.5)
        (start, end, factor), = edit.marker_windows(segs)
        self.assertAlmostEqual(start, 3.6)
        self.assertAlmostEqual(end, 6.1)
        self.assertEqual(factor, 18)

    def test_start_here_overrides_first_input(self):
        take = self.take([])
        take["events"][1]["start_here"] = True
        self.assertAlmostEqual(edit.plan_segments(take)[0].src_start, 2.9)  # 2.0 + 1.5 - 0.6

    def test_blur_boxes_and_graph(self):
        self.assertEqual(edit.blur_boxes([[101, 201, 300, 251]]), [(88, 188, 224, 76)])
        self.assertEqual(edit.blur_graph([]), "[0:v]null[pre]")
        graph = edit.blur_graph(edit.blur_boxes([[0, 0, 100, 50], [200, 300, 400, 360]]))
        self.assertTrue(graph.startswith("[0:v]split=3[base][c0][c1]"))
        self.assertIn("[base][b0]overlay=0:0[o0]", graph)
        self.assertTrue(graph.endswith("[o0][b1]overlay=188:288[pre]"))

    def test_span_compress_to_overrides_max_wait(self):
        segs = edit.plan_segments(self.take([{"start": 3.0, "end": 6.0, "max_s": 0.8}]), max_wait=2.5)
        self.assertEqual([s.speed for s in segs], [1.0, 3.75, 1.0])
        self.assertAlmostEqual(segs[1].out_len, 0.8)
        self.assertEqual(len(edit.marker_windows(segs)), 1)

    def test_s03_typing_is_compressed_and_marked(self):
        by_id = {s["id"]: s for s in cap.load_shots()["shots"]}
        typed = [s for s in by_id["S03"]["steps"] if s["do"] == "type"]
        self.assertEqual(len(typed), 2)  # timer and alarm both stay in the shot
        self.assertTrue(all(s.get("compress") and s.get("compress_to") for s in typed))

    def test_missing_lead_in_is_refused(self):
        take = self.take([])
        take["lead_in_s"] = None
        with self.assertRaises(edit.EditError):
            edit.plan_segments(take)

    def test_scale_redact(self):
        take = {"id": "S07A", "redact": [[100, 200, 300, 260]], "screen_size": [1440, 3088], "clip_size": [1080, 2316]}
        self.assertEqual(edit.scale_redact(take), [[75, 150, 225, 195]])
        take["clip_size"] = [2316, 1080]  # rotated
        with self.assertRaises(edit.EditError):
            edit.scale_redact(take)
        take["clip_size"] = None
        with self.assertRaises(edit.EditError):
            edit.scale_redact(take)
        self.assertEqual(edit.scale_redact({"id": "S06", "redact": []}), [])

    def test_quick_action_results_are_checked(self):
        by_id = {s["id"]: s for s in cap.load_shots()["shots"]}
        for sid, text in (("S02", "shopping list"), ("S03", "Timer set for"), ("S03", "Alarm set for"),
                          ("S06", "°"), ("S07A", "shopping list")):
            self.assertIn({"text": text, "new": True}, [{k: st.get(k) for k in ("text", "new")}
                                                         for st in by_id[sid]["steps"] if st["do"] == "wait"], sid)

    def test_adjacent_compressed_spans_each_get_a_marker(self):
        segs = edit.plan_segments(self.take([{"start": 3.0, "end": 4.0, "max_s": 0.3},
                                             {"start": 4.0, "end": 6.0, "max_s": 0.8}]))
        self.assertEqual([s.speed for s in segs], [1.0, 3.333, 2.5, 1.0])
        self.assertEqual(len(edit.marker_windows(segs)), 2)

    def test_tail_pad_fills_a_clip_that_ends_early(self):
        seg = edit.Segment(10.0, 16.0, 1.0)
        self.assertEqual(edit.tail_pad(seg, 14.5), 1.5)
        self.assertEqual(edit.tail_pad(seg, 17.0), 0.0)
        self.assertEqual(edit.tail_pad(seg, None), 0.0)
        self.assertEqual(edit.tail_pad(edit.Segment(10.0, 16.0, 2.0), 14.0), 1.0)
        self.assertIn("tpad=stop_mode=clone:stop_duration=1.5", edit.segment_filter(1.0, 1.5))
        self.assertNotIn("tpad", edit.segment_filter(1.0))

    def test_short_wait_is_not_sped_up_but_never_slowed(self):
        segs = edit.plan_segments(self.take([{"start": 6.0, "end": 7.0}]), max_wait=2.5)
        self.assertTrue(all(s.speed == 1.0 for s in segs))

    def test_pick_take(self):
        manifest = {"takes": [
            {"id": "S04", "take": 1, "status": "ok", "recorded_at": "a"},
            {"id": "S04", "take": 2, "status": "failed", "recorded_at": "b"},
            {"id": "S04", "take": 3, "status": "ok", "recorded_at": "c"},
        ]}
        self.assertEqual(edit.pick_take(manifest, "S04", {})["take"], 3)
        self.assertEqual(edit.pick_take(manifest, "S04", {"S04": 1})["take"], 1)
        with self.assertRaises(edit.EditError):
            edit.pick_take(manifest, "S04", {"S04": 2})
        with self.assertRaises(edit.EditError):
            edit.pick_take(manifest, "S05", {})

    def test_fit_text(self):
        self.assertEqual(edit.fit_text("Speaks Kiwi", 54), ("Speaks Kiwi", 54))
        text, size = edit.fit_text("Chat with a local AI. No cloud AI.", 54)
        self.assertEqual(text, "Chat with a local AI.\nNo cloud AI.")
        for caption in (s["caption"] for s in json.loads(edit.SHOTS_FILE.read_text())["shots"]):
            wrapped, size = edit.fit_text(caption, 54)
            longest = max(len(line) for line in wrapped.split("\n"))
            self.assertLessEqual(longest * 0.62 * size, 0.9 * edit.W + 1, caption)


def screen(*texts: str) -> str:
    nodes = "".join(f'<node text="{t}" class="android.widget.TextView" content-desc="" bounds="[0,{i * 100}][1080,{i * 100 + 90}]" />'
                    for i, t in enumerate(texts))
    return f'<hierarchy rotation="0"><node text="" class="x" content-desc="" bounds="[0,0][1080,2316]">{nodes}</node></hierarchy>'


class FakeDevice:
    """Plays back a list of screens; the last one repeats."""

    def __init__(self, screens):
        self.screens, self.taps, self.package = list(screens), [], cap.DEFAULT_PACKAGE

    def dump_ui(self):
        return self.screens.pop(0) if len(self.screens) > 1 else self.screens[0]

    def tap_xy(self, x, y):
        self.taps.append((x, y))

    def run(self, *args, **kw):
        return ""

    def shell(self, cmd, **kw):
        return getattr(self, "shell_reply", "mInputShown=false")


class RunnerTest(unittest.TestCase):
    def test_wait_new_ignores_an_earlier_take(self):
        old = screen("Timer set for 10 minutes.")
        dev = FakeDevice([old, old, screen("Timer set for 10 minutes.", "Timer set for 10 minutes.")])
        runner = cap.ShotRunner(dev, 0.0, cap.StepLog(), poll=0)
        runner.baseline_xml = old
        runner.wait_new("Timer set for", timeout=5)
        with self.assertRaises(cap.CaptureError):
            runner.baseline_xml = screen("Timer set for", "Timer set for")
            runner.wait_new("Timer set for", timeout=0)

    def test_mangled_typing_is_retyped_before_send(self):
        field = '<node text="{}" class="android.widget.EditText" content-desc="" bounds="[0,1000][900,1100]" />'
        send = '<node text="" class="android.view.View" content-desc="Send" bounds="[900,1000][1080,1100]" />'
        wrap = '<hierarchy><node text="" class="x" content-desc="" bounds="[0,0][1080,2316]">{}</node></hierarchy>'
        empty = wrap.format(field.format("") + send)
        bad = wrap.format(field.format("Give me tree ideas for a rainy Sundayh") + send)
        good = wrap.format(field.format("Give me three ideas for a rainy Sunday") + send)
        dev = FakeDevice([empty, bad, good])
        dev.cmds = []
        dev.run = lambda *a, **k: dev.cmds.append(a) or ""
        runner = cap.ShotRunner(dev, 0.0, cap.StepLog(), poll=0)
        with unittest.mock.patch("time.sleep"):
            runner.type_and_send("Give me three ideas for a rainy Sunday")
        self.assertEqual(dev.taps[-1], (990, 1050))  # Send tapped only after the read-back matched
        self.assertIn(("shell", "input", "text", "Give%sme%sthree%sideas%sfor%sa%srainy%sSunday"), dev.cmds)
        dev = FakeDevice([empty, bad, bad])
        dev.run = lambda *a, **k: ""
        runner = cap.ShotRunner(dev, 0.0, cap.StepLog(), poll=0)
        with unittest.mock.patch("time.sleep"), self.assertRaises(cap.CaptureError):
            runner.type_and_send("Give me three ideas for a rainy Sunday")
        self.assertNotIn((990, 1050), dev.taps)  # never sent

    def test_open_url_uses_the_env_address_only(self):
        dev = FakeDevice([screen("x")])
        dev.cmds = []
        dev.run = lambda *a, **k: dev.cmds.append(a) or ""
        runner = cap.ShotRunner(dev, 0.0, cap.StepLog(), poll=0)
        step = {"do": "open_url", "env": "DEMO_NC_SERVER", "path": "/apps/tasks/"}
        with unittest.mock.patch("time.sleep"), \
                unittest.mock.patch.dict("os.environ", {"DEMO_NC_SERVER": "https://cloud.example/"}):
            runner.run_step(step)
        self.assertIn(("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                       "-d", "https://cloud.example/apps/tasks/"), dev.cmds)
        with unittest.mock.patch("time.sleep"), unittest.mock.patch.dict(
                "os.environ", {"DEMO_NC_SERVER": "https://cloud.example", "DEMO_NC_TASKS_PATH": "/apps/tasks/calendars/x"}):
            runner.run_step(dict(step, path_env="DEMO_NC_TASKS_PATH"))
        self.assertIn(("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                       "-d", "https://cloud.example/apps/tasks/calendars/x"), dev.cmds)
        for bad in ("", "http://cloud.example"):
            with unittest.mock.patch.dict("os.environ", {"DEMO_NC_SERVER": bad}), self.assertRaises(cap.CaptureError):
                runner.run_step(step)

    def test_optional_redact_values(self):
        shot = {"id": "S07B", "redact_env": ["DEMO_NC_SERVER"], "redact_env_optional": ["DEMO_NC_DISPLAY_NAME"]}
        with unittest.mock.patch.dict("os.environ", {"DEMO_NC_SERVER": "https://c.example"}, clear=False):
            os_env = __import__("os").environ
            os_env.pop("DEMO_NC_DISPLAY_NAME", None)
            self.assertEqual(cap.redact_values(shot), ["https://c.example"])
            with unittest.mock.patch.dict("os.environ", {"DEMO_NC_DISPLAY_NAME": "Jandal Test"}):
                self.assertEqual(cap.redact_values(shot), ["https://c.example", "Jandal Test"])

    def test_keyboard_is_hidden_after_send_only_when_shown(self):
        field = '<node text="{}" class="android.widget.EditText" content-desc="" bounds="[0,1000][900,1100]" />'
        send = '<node text="" class="android.view.View" content-desc="Send" bounds="[900,1000][1080,1100]" />'
        wrap = '<hierarchy><node text="" class="x" content-desc="" bounds="[0,0][1080,2316]">{}</node></hierarchy>'
        for shown, expect_back in (("mInputShown=true", True), ("mInputShown=false", False)):
            dev = FakeDevice([wrap.format(field.format("") + send), wrap.format(field.format("hi") + send)])
            dev.cmds, dev.shell_reply = [], shown
            dev.run = lambda *a, **k: dev.cmds.append(a) or ""
            runner = cap.ShotRunner(dev, 0.0, cap.StepLog(), poll=0)
            with unittest.mock.patch("time.sleep"):
                runner.type_and_send("hi")
            self.assertEqual(("shell", "input", "keyevent", "KEYCODE_BACK") in dev.cmds, expect_back, shown)

    def test_redaction_scans_every_screen_read_in_wait_loops(self):
        # The username shows only on an intermediate screen, between steps.
        dev = FakeDevice([screen("Loading"), screen("Signed in as demo-user"), screen("cheese")])
        log = cap.StepLog()
        runner = cap.ShotRunner(dev, 0.0, log, poll=0, redact=["demo-user"])
        with unittest.mock.patch("time.sleep"):
            runner.run_step({"do": "wait", "text": "cheese", "timeout": 5})
        self.assertEqual(log.redact, [[0, 0, 1080, 90]])


class VoiceStepTest(unittest.TestCase):
    def test_audio_events_use_the_runner_clock(self):
        out = ('not json\n{"fixture": "natural_wake", "t": 0.0, "mono": 1000.5, "seconds": 1.2}\n'
               '{"fixture": "qwen_command", "t": 3.4, "mono": 1003.9, "seconds": 2.0}\n{"other": 1}\n')
        self.assertEqual(cap.audio_events(out, 990.0), [
            {"fixture": "natural_wake", "t": 10.5, "seconds": 1.2},
            {"fixture": "qwen_command", "t": 13.9, "seconds": 2.0}])

    def test_voice_taps_the_mic_then_plays_the_fixture(self):
        mic = '<node text="" class="android.view.View" content-desc="Start voice action" bounds="[900,1400][1000,1500]" />'
        ptt = '<node text="PTT" class="android.widget.TextView" content-desc="" bounds="[100,2000][200,2100]" />'
        wrap = '<hierarchy><node text="" class="x" content-desc="" bounds="[0,0][1080,2316]">{}</node></hierarchy>'
        for step, tap in (({"do": "voice", "fixture": "demo_s02_bananas"}, (950, 1450)),
                          ({"do": "voice", "fixture": "demo_s04_ask_coffee", "mic_text": "PTT"}, (150, 2050))):
            dev = FakeDevice([wrap.format(mic + ptt)])
            log = cap.StepLog()
            runner = cap.ShotRunner(dev, 0.0, log, poll=0)
            done = unittest.mock.Mock(returncode=0, stdout=f'{{"fixture": "{step["fixture"]}", "mono": 5.0, "seconds": 2}}\n')
            with unittest.mock.patch("time.sleep"), \
                    unittest.mock.patch("subprocess.run", side_effect=[unittest.mock.Mock(returncode=0, stdout=""), done]) as run, \
                    unittest.mock.patch.dict("os.environ", {"DEMO_WAKE_CMD": "python3 scripts/demo_wake.py --source S"}):
                runner.run_step(step)
            self.assertEqual(dev.taps, [tap])
            first, second = (c.args[0] for c in run.call_args_list)
            self.assertEqual(first[-3:], ["--sequence", step["fixture"], "--prepare-only"])  # before the tap
            self.assertEqual(second[-3:], ["--sequence", step["fixture"], "--no-prepare"])
            self.assertEqual(log.audio, [{"fixture": step["fixture"], "t": 5.0, "seconds": 2}])


class AudioPlanTest(unittest.TestCase):
    def test_compression_skips_speech(self):
        take = {"id": "S", "lead_in_s": 1.0, "duration_s": 30.0, "events": [{"do": "voice", "start": 2.0}],
                "compress": [{"start": 10.0, "end": 25.0}]}
        segs = edit.plan_segments(take, max_wait=2.0, keep_real=[(15.0, 18.0)])
        # 10-15 sped up, 15-18 real time (speech), 18-25 sped up
        self.assertEqual([(round(s.src_start, 2), round(s.src_end, 2), s.speed > 1) for s in segs],
                         [(2.4, 11.0, False), (11.0, 16.0, True), (16.0, 19.0, False), (19.0, 26.0, True), (26.0, 31.0, False)])

    def test_sounds_are_placed_in_output_time_and_hold_the_end(self):
        segs = [edit.Segment(0.0, 10.0, 1.0), edit.Segment(10.0, 20.0, 5.0), edit.Segment(20.0, 22.0, 1.0)]
        self.assertEqual(edit.out_time(segs, 5.0), 5.0)
        self.assertEqual(edit.out_time(segs, 15.0), 11.0)
        self.assertEqual(edit.out_time(segs, 21.0), 13.0)
        a = edit.Sound(Path("a.wav"), 20.5, 3.0, "jandal")
        b = edit.Sound(Path("b.wav"), 21.0, 2.0, "jandal")  # starts before a has finished
        placed = edit.place_sounds([b, a], segs, lead=0.0)
        self.assertEqual([(snd.path.name, at) for snd, at in placed], [("a.wav", 12.5), ("b.wav", 15.55)])
        self.assertAlmostEqual(edit.hold_for_sound(placed, shot_seconds=14.0), 3.95, places=2)

    def test_real_segment_lengths_move_later_sounds(self):
        # Each rendered segment rounds up to whole frames; later sounds must follow the real
        # lengths, or the hold is computed too short and the last reply is cut off.
        segs = [edit.Segment(0.0, 10.0, 1.0), edit.Segment(10.0, 20.0, 5.0), edit.Segment(20.0, 30.0, 1.0)]
        snd = edit.Sound(Path("r.wav"), 25.0, 7.0, "jandal")
        planned = edit.place_sounds([snd], segs, lead=0.0)
        real = edit.place_sounds([snd], segs, lead=0.0, lengths=[10.2, 2.3, 10.1])
        self.assertEqual(planned[0][1], 17.0)
        self.assertEqual(real[0][1], 17.5)
        self.assertAlmostEqual(edit.hold_for_sound(real, 22.6), 2.3, places=2)

    def test_speech_cmd_fills_one_argument_each(self):
        cmd = edit.speech_cmd("py cori_say.py {text} {out}", "It's 6:03 am; rm -rf x", Path("/tmp/o.wav"))
        self.assertEqual(cmd, ["py", "cori_say.py", "It's 6:03 am; rm -rf x", "/tmp/o.wav"])
        with self.assertRaises(edit.EditError):
            edit.speech_cmd("py cori_say.py {text}", "x", Path("/tmp/o.wav"))

    @unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
    def test_loudness_reads_ffmpeg_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            wav = Path(tmp) / "tone.wav"
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=f=440:d=2", "-ar", "48000", str(wav)], check=True)
            self.assertIsNotNone(edit.loudness(wav))


class SpeechLogTest(unittest.TestCase):
    def test_speech_events_from_logcat_epoch(self):
        raw = ("--------- beginning of main\n"
               "1794000005.250   492 26030 D KernelAI_TTS: speaking_started engine=sherpa chars=12 part=1/1 text=It's 6:03 am\n"
               "1794000001.000   492 26030 D KernelAI_TTS: speaking_started engine=sherpa chars=3 part=1/1 text=old\n"
               "1794000009.000   492 26030 D KernelAI_TTS: speaking_started engine=sherpa_stream chars=8 part=1/2 text=abcd\n"
               "1794000009.001   492 26030 D KernelAI_TTS: speaking_started engine=sherpa_stream chars=8 part=2/2 text=efgh\n"
               "1794000012.000   492 26030 D KernelAI_TTS: speaking_started engine=android_tts chars=9 part=1/1 text=short\n")
        events = cap.speech_events(raw, 1794000002.0)
        self.assertEqual(events[0], {"t": 3.25, "engine": "sherpa", "text": "It's 6:03 am"})  # before t0 dropped
        self.assertEqual(events[1], {"t": 7.0, "engine": "sherpa_stream", "text": "abcdefgh"})  # parts joined
        self.assertTrue(events[2]["text_incomplete"])  # chars says 9, text has 5
        self.assertEqual(len(cap.speech_events(raw, 1794000002.0, until=5.0)), 1)

    def test_assistant_playing(self):
        line = "  AudioPlaybackConfiguration piid:9 type:android.media.AudioTrack u/pid:10933/19030 state:{} attr:AudioAttributes: usage=USAGE_ASSISTANT content=CONTENT_TYPE_SPEECH"
        sonification = "  AudioPlaybackConfiguration piid:1 state:started attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION"
        self.assertTrue(cap.assistant_playing(line.format("started")))
        self.assertFalse(cap.assistant_playing(line.format("idle") + "\n" + sonification))


class RedactRequiredTest(unittest.TestCase):
    def test_s07b_must_have_a_blur(self):
        shot = next(s for s in cap.load_shots()["shots"] if s["id"] == "S07B")
        self.assertTrue(shot.get("redact_required"))
        take = {"id": "S07B", "take": 1, "clip": "x.mp4", "lead_in_s": 0.0, "duration_s": 5.0,
                "events": [{"do": "open_url", "start": 0.5}], "compress": [], "redact": [],
                "screen_size": [1080, 2316], "clip_size": [1080, 2316]}
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(edit.EditError):
            edit.render_shot(Path(tmp) / "x.mp4", shot, take, Path(tmp), Path("font.ttf"), 2.0)


class RadioRestoreTest(unittest.TestCase):
    def test_radios_are_put_back(self):
        self.assertEqual(cap.restore_radio_commands(False, True),
                         ["cmd connectivity airplane-mode disable", "cmd wifi set-wifi-enabled enabled"])
        self.assertEqual(cap.restore_radio_commands(True, True),  # Wi-Fi on in airplane mode
                         ["cmd connectivity airplane-mode enable", "cmd wifi set-wifi-enabled enabled"])
        self.assertTrue(cap.wifi_enabled("Wifi is enabled\nWifi is connected to x"))
        self.assertFalse(cap.wifi_enabled("Wifi is disabled"))

    def test_mobile_data_commands_count_as_radio_changes(self):
        for cmd in ("cmd phone data enable", "cmd phone data disable", "settings put global mobile_data 0",
                    "cmd connectivity airplane-mode enable", "svc data disable", "cmd wifi set-wifi-enabled disabled"):
            self.assertTrue(cap.changes_radios(cmd), cmd)
        for cmd in ("settings get global mobile_data", "cmd phone data status", "dumpsys telephony"):
            self.assertFalse(cap.changes_radios(cmd), cmd)


class WakeScriptTest(unittest.TestCase):
    def test_broadcast_uses_the_debug_receiver_and_approved_volume(self):
        import demo_wake
        args = demo_wake.broadcast_args("demo-s01-1-wake", "natural_wake", 9)
        self.assertEqual(args[:7], ["shell", "am", "broadcast", "-n", demo_wake.RECEIVER, "-a", demo_wake.ACTION])
        self.assertIn("natural_wake", args)
        self.assertEqual(args[args.index("volume_index") + 1], "9")
        self.assertTrue(demo_wake.RECEIVER.startswith(f"{demo_wake.PACKAGE}/"))

    def test_broadcast_outcome(self):
        import demo_wake
        # Shape seen on the S21 when the app was in the background.
        self.assertEqual(demo_wake.broadcast_outcome(
            'Broadcasting: Intent { ... }\nBroadcast completed: result=1, data="audio_focus_denied"\n'),
            (1, "audio_focus_denied"))
        self.assertEqual(demo_wake.broadcast_outcome("Broadcast completed: result=0\n"), (0, ""))
        self.assertEqual(demo_wake.broadcast_outcome("garbage")[0], None)


class PlayShotListTest(unittest.TestCase):
    def setUp(self):
        self.data = cap.load_shots()
        self.shots = {s["id"]: s for s in cap.select_shots(self.data, "play")}

    def test_approved_wording_and_slots(self):
        play = self.data["play"]
        self.assertEqual(play["title_card"]["lines"], ["The AI assistant that stays on your phone."])
        self.assertEqual({k: s["caption"] for k, s in self.shots.items()},
                         {"P02": "Lists, Kiwi style", "P03": "Reminders, sorted", "P04": "Remembers what matters",
                          "P05": "A good yarn, on your phone"})
        self.assertEqual(self.shots["P02"]["small_line"], "Hey Jandal is optional")
        self.assertEqual(play["end_card"]["title"], "Runs on your phone. Private by default.")
        self.assertEqual(play["end_card"]["lines"], ["Free on Google Play."])
        self.assertEqual([self.shots[i]["slot_s"] for i in play["order"]], [7, 5, 6, 6])
        self.assertEqual(play["title_card"]["seconds"] + 24 + play["end_card"]["seconds"], play["seconds"])

    def test_only_the_list_shot_is_spoken(self):
        for sid, shot in self.shots.items():
            spoken = any(st["do"] in ("host", "voice") for st in shot["steps"])
            self.assertEqual(spoken, sid == "P02", sid)

    def test_play_set_never_goes_near_the_radios(self):
        for shot in self.shots.values():
            self.assertTrue(cap.radios_untouched(shot))
            self.assertFalse(shot.get("offline"))
        with tempfile.TemporaryDirectory() as tmp:
            bad = {"shots": [{**self.shots["P03"], "offline": True}]}
            path = Path(tmp) / "shots.json"
            path.write_text(json.dumps(bad))
            with self.assertRaises(cap.CaptureError):
                cap.load_shots(path)


class DeviceGuardTest(unittest.TestCase):
    def test_radio_commands_are_refused_when_locked(self):
        dev = cap.Device("192.0.2.1:5555", "app", adb="adb", radio_locked=True)
        commands = cap.airplane_commands(True) + cap.airplane_commands(False) + cap.restore_radio_commands(True, False)
        with unittest.mock.patch("subprocess.run") as run:
            for cmd in [*commands, "svc wifi disable", "settings put global airplane_mode_on 1"]:
                with self.assertRaises(cap.CaptureError, msg=cmd):
                    dev.shell(cmd)
            run.assert_not_called()
            run.return_value = unittest.mock.Mock(returncode=0, stdout="0")
            self.assertEqual(dev.shell("settings get global airplane_mode_on"), "0")  # reading is fine

    def test_input_is_refused_unless_the_app_is_in_front(self):
        dev = cap.Device("s", "ai.jandal.assistant.debug", adb="adb", app_only=True)
        sent = []

        def fake(focus):
            def run(cmd, **kw):
                sent.append(cmd)
                return unittest.mock.Mock(returncode=0, stdout=focus if "mCurrentFocus" in cmd[-1] else "")
            return run
        with unittest.mock.patch("subprocess.run", side_effect=fake("mCurrentFocus=Window{1 u0 com.android.vending/x}")):
            with self.assertRaises(cap.CaptureError):
                dev.tap_xy(1, 2)
            with self.assertRaises(cap.CaptureError):
                dev.run("shell", "input", "text", "hi")
        self.assertFalse([c for c in sent if "input" in c])
        with unittest.mock.patch("subprocess.run", side_effect=fake(
                "mCurrentFocus=Window{1 u0 ai.jandal.assistant.debug/com.kernel.ai.MainActivity}")):
            dev.tap_xy(1, 2)
        self.assertEqual(sent[-1][-3:], ["tap", "1", "2"])
        # scrcpy adds a second display, listed first with no focus.
        app = "mCurrentFocus=Window{1 u0 ai.jandal.assistant.debug/com.kernel.ai.MainActivity}"
        with unittest.mock.patch("subprocess.run", side_effect=fake(f"  mCurrentFocus=null\n  {app}")):
            dev.tap_xy(3, 4)
        self.assertEqual(sent[-1][-3:], ["tap", "3", "4"])
        for bad in ("  mCurrentFocus=null", f"  {app}\n  mCurrentFocus=Window{{2 u0 NotificationShade}}"):
            with unittest.mock.patch("subprocess.run", side_effect=fake(bad)), self.assertRaises(cap.CaptureError):
                dev.tap_xy(5, 6)

    def test_every_key_but_home_and_wake_needs_the_app_in_front(self):
        self.assertFalse(cap.needs_app_focus(("shell", "input", "keyevent", "KEYCODE_HOME")))
        self.assertFalse(cap.needs_app_focus(("shell", "input", "keyevent", "KEYCODE_WAKEUP")))
        self.assertFalse(cap.needs_app_focus(("shell", "dumpsys", "window")))
        for args in (("shell", "input", "keyevent", "KEYCODE_BACK"), ("shell", "input", "keyevent", "KEYCODE_ENTER"),
                     ("shell", "input", "keyevent", "KEYCODE_MOVE_END"),
                     ("shell", "input", "keyevent", "KEYCODE_DEL", "KEYCODE_DEL"),
                     ("shell", "input", "keyevent", "KEYCODE_HOME", "KEYCODE_BACK"),
                     ("shell", "input", "keyevent"), ("shell", "input", "tap", "1", "2")):
            self.assertTrue(cap.needs_app_focus(args), args)
        dev = cap.Device("s", "ai.jandal.assistant.debug", adb="adb", app_only=True)
        other = "mCurrentFocus=Window{1 u0 com.android.launcher/x}"
        with unittest.mock.patch("subprocess.run", side_effect=lambda cmd, **kw: unittest.mock.Mock(
                returncode=0, stdout=other if "mCurrentFocus" in cmd[-1] else "")) as run:
            with self.assertRaises(cap.CaptureError):
                dev.run("shell", "input", "keyevent", "KEYCODE_BACK")
            with self.assertRaises(cap.CaptureError):
                dev.run("shell", "input", "keyevent", "KEYCODE_DEL")  # the keys type_and_send sends
            sent = [c for c in run.call_args_list if "keyevent" in c.args[0]]
            self.assertFalse(sent)
            dev.run("shell", "input", "keyevent", "KEYCODE_HOME")
            dev.run("shell", "input", "keyevent", "KEYCODE_WAKEUP")
            self.assertEqual(sum("keyevent" in c.args[0] for c in run.call_args_list), 2)

    def test_unlock_skips_the_focus_guard(self):
        dev = cap.Device("s", "ai.jandal.assistant.debug", adb="adb", app_only=True)
        lock = "mCurrentFocus=Window{1 u0 com.android.systemui/x}"
        sent = []

        def fake(cmd, **kw):
            sent.append(cmd)
            return unittest.mock.Mock(returncode=0, stdout=lock if "mCurrentFocus" in cmd[-1] else "")
        with unittest.mock.patch("subprocess.run", side_effect=fake), unittest.mock.patch("time.sleep"):
            dev.unlock("1234")  # the lock screen is in front, not the app
        self.assertTrue(any(c[-1] == "1234" for c in sent))  # the PIN was typed
        self.assertFalse(any("mCurrentFocus" in c[-1] for c in sent))  # and no focus check ran

    def test_play_take_is_not_ok_if_another_app_came_up(self):
        dev = cap.Device("s", "ai.jandal.assistant.debug", adb="adb", app_only=True, radio_locked=True)
        shot = {"id": "PX", "network": "untouched", "steps": []}
        other = "mCurrentFocus=Window{1 u0 com.android.vending/x}"
        app = "mCurrentFocus=Window{1 u0 ai.jandal.assistant.debug/com.kernel.ai.MainActivity}"
        for focus, in_front in ((other, False), (app, True)):
            def fake(cmd, focus=focus, **kw):
                return unittest.mock.Mock(returncode=0, stdout=focus if "mCurrentFocus" in cmd[-1] else "")
            with tempfile.TemporaryDirectory() as tmp, \
                    unittest.mock.patch("subprocess.run", side_effect=fake), \
                    unittest.mock.patch("subprocess.Popen") as popen, unittest.mock.patch("time.sleep"):
                popen.return_value.poll.return_value = None
                result = cap.record_shot(dev, shot, Path(tmp), 1, "scrcpy", {})
            # With no steps there is no launch frame to sync to, so only the focus result is checked.
            refused = "not in front" in (result["error"] or "")
            self.assertEqual(refused, not in_front, focus)
            if not in_front:
                self.assertEqual(result["status"], "failed")

    def test_scrcpy_can_leave_stay_awake_alone(self):
        self.assertIn("--stay-awake", cap.scrcpy_cmd("s", Path("x.mp4")))
        self.assertNotIn("--stay-awake", cap.scrcpy_cmd("s", Path("x.mp4"), stay_awake=False))


class FakeRestoreDevice:
    """Records shell commands; the commands in ``fail`` raise CaptureError the first ``times`` tries."""

    def __init__(self, serial, fail=None, radio_locked=False):
        self.serial, self.radio_locked = serial, radio_locked
        self.calls, self.fail = [], dict(fail or {})

    def zen_mode(self):
        return "0"

    def set_dnd(self, mode):
        self.shell(f"cmd notification set_dnd {mode}")

    def shell(self, cmd, **kw):
        self.calls.append(cmd)
        if self.fail.get(cmd, 0) > 0:
            self.fail[cmd] -= 1
            raise cap.CaptureError(f"adb failed ({cmd})")
        return "0" if "airplane_mode_on" in cmd else ("Wifi is enabled" if "wifi status" in cmd else "")


class RestoreTest(unittest.TestCase):
    def setUp(self):
        self.err = io.StringIO()

    def test_a_failed_restore_does_not_stop_the_others(self):
        dev = FakeRestoreDevice("S1", fail={"cmd notification set_dnd off": 99})
        restores = [cap.Restore(dev, "cmd notification set_dnd off"), cap.Restore(dev, "setprop log.tag.X ''"),
                    cap.Restore(dev, "cmd wifi set-wifi-enabled enabled")]
        failed = cap.run_restores(restores, attempts=3, pause=0, err=self.err)
        self.assertEqual([r.command for r in failed], ["cmd notification set_dnd off"])
        self.assertEqual(dev.calls.count("cmd notification set_dnd off"), 3)  # retried, then given up
        self.assertIn("setprop log.tag.X ''", dev.calls)
        self.assertIn("cmd wifi set-wifi-enabled enabled", dev.calls)
        self.assertIn("run by hand: adb -s S1 shell ", self.err.getvalue())
        self.assertIn("set_dnd off", self.err.getvalue())

    def test_a_restore_that_fails_once_is_retried_and_succeeds(self):
        dev = FakeRestoreDevice("S1", fail={"setprop log.tag.X ''": 1})
        failed = cap.run_restores([cap.Restore(dev, "setprop log.tag.X ''")], attempts=3, pause=0, err=self.err)
        self.assertEqual(failed, [])
        self.assertEqual(dev.calls.count("setprop log.tag.X ''"), 2)
        self.assertEqual(self.err.getvalue(), "")

    def test_a_setup_failure_still_restores(self):
        dev = FakeRestoreDevice("S1")

        def refused(mode):
            raise cap.CaptureError("set_dnd refused")  # the setup fails after its undo is registered
        dev.set_dnd = refused
        restores = []
        try:  # the same shape as main(): setup and record inside one try, restores in finally
            cap.prepare_devices([dev], restores)
        except cap.CaptureError:
            pass
        finally:
            cap.run_restores(restores, pause=0, err=self.err)
        self.assertIn("cmd notification set_dnd off", dev.calls)  # the previous setting comes back
        self.assertIn(f"setprop log.tag.{cap.TTS_TAG} ''", dev.calls)
        self.assertIn("cmd connectivity airplane-mode disable", dev.calls)  # radios were read and registered

    def test_radio_locked_device_gets_no_radio_restore(self):
        dev = FakeRestoreDevice("S1", radio_locked=True)
        restores = []
        cap.prepare_devices([dev], restores)
        self.assertFalse([r for r in restores if "airplane" in r.command or "wifi" in r.command])


class PlaySpokenInputTest(unittest.TestCase):
    def setUp(self):
        data = cap.load_shots()
        self.shots = {s["id"]: s for s in cap.select_shots(data, "play")}

    def test_a_speaking_play_shot_with_an_empty_audio_list_is_refused(self):
        take = {"take": 8, "id": "P02", "audio": []}
        with tempfile.TemporaryDirectory() as tmp:
            sounds = edit.shot_sounds(take, None, None, Path(tmp))
        self.assertEqual(sounds, [])
        with self.assertRaisesRegex(edit.EditError, "P02: take 8 speaks but its manifest has no spoken input"):
            edit.require_spoken_input(self.shots["P02"], take, sounds)

    def test_speaking_shot_with_spoken_input_passes(self):
        sound = edit.Sound(Path("demo_s02.wav"), 1.0, 2.0, "input")
        edit.require_spoken_input(self.shots["P02"], {"take": 8}, [sound])
        jandal = edit.Sound(Path("cori.wav"), 3.0, 2.0, "jandal")  # Jandal's reply is not the input
        with self.assertRaises(edit.EditError):
            edit.require_spoken_input(self.shots["P02"], {"take": 8}, [jandal])

    def test_silent_shot_without_speech_passes(self):
        edit.require_spoken_input(self.shots["P03"], {"take": 1}, [])  # typed input only

    def test_voiceover_is_refused_for_the_play_layout(self):
        with unittest.mock.patch("sys.stderr"), self.assertRaises(SystemExit) as caught:
            edit.main(["--layout", "play", "--clips", "/nonexistent", "--out", "/nonexistent/x.mp4",
                       "--voiceover", "/nonexistent/vo.wav"])
        self.assertEqual(caught.exception.code, 2)


class PlayPlanTest(unittest.TestCase):
    TAKE = {"id": "P03", "lead_in_s": 1.0, "duration_s": 20.0,
            "events": [{"do": "type", "start": 2.0, "end": 8.0}],
            "compress": [{"start": 2.0, "end": 8.0, "max_s": 1.5}, {"start": 8.0, "end": 17.0, "max_s": 1.5}]}

    def test_only_marked_spans_get_faster(self):
        segments = edit.fit_to_slot(self.TAKE, 5.0)
        self.assertAlmostEqual(sum(s.out_len for s in segments), 5.0, delta=0.05)
        real = sum(s.out_len for s in segments if s.speed == 1.0)
        self.assertAlmostEqual(real, 3.15, delta=0.01)  # the 3 s hold and the short pre-roll are untouched
        self.assertEqual(len(edit.marker_windows(segments)), 2)

    def test_short_take_is_left_alone_and_a_long_one_is_refused(self):
        self.assertLess(sum(s.out_len for s in edit.fit_to_slot(self.TAKE, 9.0)), 9.0)
        with self.assertRaises(edit.EditError):
            edit.fit_to_slot(self.TAKE, 3.2)

    def test_speech_is_never_sped_up(self):
        segments = edit.fit_to_slot(self.TAKE, 6.0, keep_real=[(9.0, 11.0)])
        self.assertTrue(any(s.speed == 1.0 and s.src_start <= 10.0 and s.src_end >= 12.0 for s in segments))

    def test_voiced_span_drops_edge_silence_only(self):
        log = ("silence_start: 0\nsilence_end: 0.5 | x\nsilence_start: 1.0\nsilence_end: 1.2 | x\n"
               "silence_start: 2.5\nsilence_end: 2.82 | x")
        begin, finish = edit.voiced_span(log, 2.82)
        self.assertAlmostEqual(begin, 0.44)
        self.assertAlmostEqual(finish, 2.6)
        self.assertEqual(edit.voiced_span("", 2.0), (0.0, 2.0))
        self.assertEqual(edit.voiced_span("silence_start: 1.0\nsilence_end: 1.2", 2.0), (0.0, 2.0))

    def test_phone_geometry_stays_in_frame(self):
        w, h = edit.phone_scale([1080, 2316])
        self.assertEqual(w, edit.PHONE_W)
        self.assertEqual(h % 2, 0)
        self.assertLessEqual(edit.PHONE_X + w + edit.BEZEL, edit.PW)
        self.assertGreater(edit.PHONE_X - edit.BEZEL, edit.COLUMN_X + edit.COLUMN_W)
        bar = round(h * edit.STATUS_BAR)
        self.assertGreater(bar * 2316 / h, 105)  # the S23U status bar, with its notification icons
        self.assertIn(f"crop={w}:{edit.PH - edit.PHONE_Y}:0:{bar},", edit.play_segment_filter([1080, 2316], 0.0)(1.0))

    def test_play_cut_is_checked_and_only_for_its_take(self):
        shot = {"id": "P02", "slot_s": 3, "play_cut": {"take": 8, "segments": [[1, 2, 1], [2, 12, 10]]}}
        take = {"take": 8, "lead_in_s": 0.5}
        self.assertEqual(edit.play_cut(shot, take, [(0.5, 1.5)]),
                         [edit.Segment(1.0, 2.0, 1.0), edit.Segment(2.0, 12.0, 10.0)])
        self.assertIsNone(edit.play_cut(shot, {**take, "take": 9}))
        self.assertIsNone(edit.play_cut({"id": "P03", "slot_s": 3}, take))
        with self.assertRaisesRegex(edit.EditError, "speeds up speech"):
            edit.play_cut(shot, take, [(1.0, 2.0)])
        for bad, why in (([[1, 2, 1], [3, 4, 1]], "without gaps"), ([[1, 9, 1]], "the slot is")):
            with self.assertRaisesRegex(edit.EditError, why):
                edit.play_cut({**shot, "play_cut": {"take": 8, "segments": bad}}, take)

    def test_intro_still_requires_an_end_card(self):
        with unittest.mock.patch("sys.stderr"), self.assertRaises(SystemExit):
            edit.main(["--clips", "/nonexistent", "--out", "/nonexistent/x.mp4"])


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("rsvg-convert") and edit.pillow_available(),
                     "needs ffmpeg, rsvg-convert and Pillow")
class PlayRenderTest(unittest.TestCase):
    def test_renders_exactly_thirty_seconds_landscape(self):
        from PIL import Image
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            art = tmp / "art"
            art.mkdir()
            Image.new("RGB", (160, 90), (70, 110, 60)).save(art / edit.PLAY_BACKGROUND)
            data = cap.load_shots()
            for name in {s["art"] for s in cap.select_shots(data, "play")} | {data["play"]["end_card"]["art"]}:
                Image.new("RGBA", (50, 50), (0, 0, 0, 0)).save(art / name)
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=c=blue:s=270x580:r=30:d=9",
                            "-pix_fmt", "yuv420p", str(tmp / "clip.mp4")], check=True)
            take = {"take": 1, "clip": "clip.mp4", "status": "ok", "recorded_at": "x", "lead_in_s": 0.5,
                    "duration_s": 8.0, "clip_size": [270, 580], "events": [{"do": "type", "start": 1, "end": 5}],
                    "compress": [{"start": 1, "end": 5, "max_s": 1.0}]}
            (tmp / "manifest.json").write_text(json.dumps(
                {"takes": [{**take, "id": sid} for sid in data["play"]["order"]]}))
            out = tmp / "play.mp4"
            with unittest.mock.patch("builtins.print"):
                self.assertEqual(edit.main(["--layout", "play", "--clips", str(tmp), "--out", str(out), "--art-dir",
                                            str(art), "--silent", "--poster", str(tmp / "poster.png")]), 0)
            info = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries",
                                   "stream=width,height,nb_frames", "-of", "csv=p=0", str(out)],
                                  capture_output=True, text=True, check=True).stdout.strip()
            self.assertEqual(info, "1920,1080,900")
            self.assertLessEqual(edit.clip_duration(out), 30.0)
            with Image.open(tmp / "poster.png") as poster:
                self.assertEqual(poster.size, (1280, 720))
            self.assertEqual(len(json.loads(out.with_suffix(".edl.json").read_text())["shots"]), 4)

            def pixel(t, x, y):
                raw = subprocess.run(["ffmpeg", "-v", "error", "-ss", str(t), "-i", str(out), "-frames:v", "1", "-vf",
                                      f"crop=2:2:{x}:{y},scale=1:1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                                     capture_output=True, check=True).stdout
                return raw[:3]
            self.assertGreater(pixel(5, edit.PHONE_X + 300, 500)[2], 200)  # the recording fills the phone window
            self.assertLess(pixel(5, 1000, 300)[2], 100)                   # and not the background beside it

            # A raised phone shows its last rows until the cut point, then slides back down.
            clip = tmp / "split.mp4"
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=c=blue:s=270x580:r=30:d=9", "-vf",
                            "drawbox=y=520:h=60:c=red:t=fill", "-pix_fmt", "yuv420p", str(clip)], check=True)
            shot = {**next(s for s in data["shots"] if s["id"] == "P03"), "slot_s": 3,
                    "play_cut": {"take": 1, "raised_until": 2, "segments": [[1, 4, 1]]}}
            out, _ = edit.render_play_shot(clip, shot, take, art, tmp, edit.find_font(None), 2.0, [])
            self.assertGreater(pixel(0.5, edit.PHONE_X + 300, 1000)[0], 200)
            self.assertGreater(pixel(2.5, edit.PHONE_X + 300, 1000)[2], 200)
            early = edit.Sound(tmp / "x.wav", 0.4, 0.5, "input")  # starts before the cut does
            with self.assertRaisesRegex(edit.EditError, "leaves out 1 spoken"):
                edit.render_play_shot(clip, shot, take, art, tmp, edit.find_font(None), 2.0, [early])


@unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
class FfmpegSmokeTest(unittest.TestCase):
    def test_blur_graph_and_segment_filter_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, out = Path(tmp) / "src.mp4", Path(tmp) / "out.mp4"
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=1080x2316:r=30:d=1",
                            "-pix_fmt", "yuv420p", str(src)], check=True)
            boxes = edit.blur_boxes([[40, 2000, 900, 2100], [1000, 2250, 1080, 2316], [10, 10, 26, 26]])
            graph = f"{edit.blur_graph(boxes)};[pre]{edit.segment_filter(2.0)}[v]"
            res = subprocess.run(["ffmpeg", "-v", "error", "-i", str(src), "-filter_complex", graph, "-map", "[v]",
                                  "-frames:v", "5", str(out)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)


    def test_sparse_clip_keeps_its_timing_when_cut(self):
        # scrcpy only writes a frame when the screen changes. A segment starting during a
        # static stretch must show the frame on screen then, not the next change (#1736: S01's
        # answer appeared ~3 s before Cori spoke it).
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            for name, colour in (("red", "red"), ("blue", "blue")):
                subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"color=c={colour}:s=64x64:d=0.04",
                                "-frames:v", "1", str(tmp / f"{name}.png")], check=True)
            listing = tmp / "frames.txt"
            listing.write_text("file 'red.png'\nduration 3\nfile 'blue.png'\nduration 1\nfile 'blue.png'\n")
            sparse = tmp / "sparse.mp4"
            subprocess.run(["ffmpeg", "-v", "error", "-f", "concat", "-i", str(listing), "-fps_mode", "vfr",
                            "-pix_fmt", "yuv420p", str(sparse)], check=True)
            steady = edit.constant_rate(sparse, tmp / "steady.mp4")
            seg = tmp / "seg.mp4"
            edit.cut_segment(steady, 1.0, 2.0, "[0:v]null[pre]", "[pre]setpts=PTS-STARTPTS[v]", seg)
            frame = subprocess.run(["ffmpeg", "-v", "error", "-i", str(seg), "-frames:v", "1", "-vf", "scale=1:1",
                                    "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True, check=True).stdout
            r, g, b = frame[:3]
            self.assertGreater(r, 200, f"expected the red frame, got {(r, g, b)}")
            self.assertLess(b, 60)
            self.assertAlmostEqual(edit.clip_duration(seg), 1.0, delta=0.1)


if __name__ == "__main__":
    unittest.main()
