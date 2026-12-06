# Superseded: replies not captured (driver bug, not app)

run_turns.ui_dump_xml wrote /sdcard/ui-<serial>.xml. For Wi-Fi serial 192.168.31.248:5555 the colon broke the read-back, so every UI dump is 67 bytes and every reply is empty. Tool-call logs in these files are valid, but replies are not. Fixed in run_turns.py (colon-free dump path). Kept for the record; not scored. The full 27-prompt B set was rerun into early/.
