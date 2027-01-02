# Skills

**Native (Kotlin/JVM):** flashlight, DND, Bluetooth, alarm/timer (`list_alarms`, `list_timers` and `get_timer_remaining` only read Jandal's own clock table, also on a locked phone, where alarm names are left out and a name in the question is ignored), email and SMS (`ACTION_SENDTO` with `mailto:` and `smsto:` composers; no silent send, `SEND_SMS` not declared, #1822), notes (Room), media transport keys (play, pause, skip, fast-forward and rewind, sent through `AudioManager.dispatchMediaKeyEvent`, which goes to the active media session; no notification listener)

**Wasm: deferred (ADR-0018), no runtime.** `core/wasm` is a placeholder and the Chicory dependency is commented out. The planned design is sandboxed, with no direct OS access, JSON via shared linear memory, a 5s wall-clock timeout, a 16MB memory cap and a 1MB output limit. HTTP would go through domain-scoped bridge functions with a URL allowlist, never a generic `fetch()`.

Contract-first: define `SkillSchema` JSON schema before logic. Version bump in manifest on every change. Schema injected via `SkillRegistry.buildFunctionDeclarationsJson()`.