# #2394 device evidence

Device: Samsung S21 (`R5CR605B71K`), debug build versionCode 5461 (`:app:assembleDebug -PversionCode=5461`), list `Zz-2394`.

- `owner-case-before-5461.png`: Orange juice top-level below Pantry (Rice and Pasta are Pantry's sub-items).
- `owner-case-mid-drag-5461.png`: finger held over Pantry's header; the line sits after Pasta and the chip reads "Into Pantry, after Pasta". Rows stay still.
- `owner-case-after-5461.png`: Orange juice is a sub-item of Pantry after Pasta.

Drag driven by `adb shell input motionevent` DOWN/MOVE/UP, focus checked before input.
Not run on device: C1–C5, C7, C8 and the prototype pinning check.
