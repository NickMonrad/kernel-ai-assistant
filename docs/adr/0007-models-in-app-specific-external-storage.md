---
status: accepted
date: 2026-04-09
decided-by: owner (#20, commit bf682a5e3)
---

# Downloaded models live in app-specific external storage

Model files go in `getExternalFilesDir("models")`, falling back to `filesDir`. The motivation (#20) was to stop
re-pushing about 6 GB of models over ADB during development. The uninstalls that forced those re-pushes came from
changing debug signing keys. Commit `bf682a5e3` fixed that with a committed debug keystore. The alternative in #20, an
in-app download manager, was deferred then and has since been built. The wake-word, embedding, STT and Inflect
models later followed the same location.

**Correction (29 Nov 2026):** the commit and the spec claimed this storage "survives reinstall". It does not
survive an uninstall: Android deletes an app's external files directory when the app is uninstalled. The #20
uninstall/reinstall check was never ticked. The location does not help across an uninstall. It does let testers
`adb push` models into the folder, and an update (`adb install -r`) keeps either location. The decision stays, because the location works and moving it would mean a data migration. Its
claimed benefit is withdrawn, and the spec and the `KernelModel.kt` comment are corrected.

## Consequences

- After an uninstall, users and testers must download models again.
- If keeping models through an uninstall becomes a requirement, `android:hasFragileUserData` (Android 10+ asks
  the user whether to keep app data) is the documented route. It is not implemented, and #20 proposed it without
  a decision.
- The path is "app-specific external storage", not "shared storage": other apps cannot read it, and it needs no
  storage permission.
- Testers can also `adb push` models straight into `/sdcard/Android/data/<pkg>/files/models`
  (`docs/testing/PR-72-settings-model-info-selection.md`).

## References

#20, #56, PR #57, commit `bf682a5e3`; `KernelModel.kt`; spec §2.2 in [`../SPECIFICATION.md`](../SPECIFICATION.md).
