# UX Patterns — Jandal AI

> **Purpose:** This is the canonical reference for UI/UX patterns used across all features.
> Before implementing any new screen, list, or interactive element, read the relevant section
> here first. Consistent patterns across features are a deliberate design choice — do not
> invent a parallel approach without a documented reason.
>
> This document describes the canonical UX contract: usually how things are built, and in
> explicitly-marked cases how an approved target pattern should be built before implementation has
> fully landed. For current implementation status see [GitHub issues](https://github.com/NickMonrad/kernel-ai-assistant/issues). For technical
> architecture see [`SPECIFICATION.md`](./SPECIFICATION.md). For model availability and acquisition
> patterns, see [`model-availability-ux-patterns.md`](./model-availability-ux-patterns.md).

---

## 1. Navigation

### 1.1 Top-level structure

Primary bottom navigation uses three launch destinations:

| Destination | Purpose |
|---|---|
| **Chats** | Conversation history and assistant chat |
| **Actions** | Direct command execution and action result history |
| **Tools** | Discover and open app capabilities |
| **Drawer** | Compact quick-access shortcuts for common destinations |
| **Settings** | Configuration, accessible from Tools and the drawer |

This three-destination launch model is the deliberate design decision from
[#751](https://github.com/NickMonrad/kernel-ai-assistant/issues/751).

The current app shell may still reflect the earlier two-tab implementation while #751 is in
progress. Treat this section as the approved target UX pattern for the navigation refactor, not as
a claim that every navigation change is already implemented.

- **Bottom navigation bar** — permanent launch tabs: **Chats**, **Actions**, **Tools**.
- **Tools** is the primary discovery surface for capabilities that are otherwise hard to find from
  Chats or Actions.
- **Navigation drawer** provides compact quick-access shortcuts for common destinations.
  Drawer ordering: favourite shortcuts first, recently used shortcuts next, default shortcuts
  when favourites/recents are empty or sparse, Settings pinned separately at the bottom with a
  divider.
- **Tools** is the full catalogue, search, learning, descriptions, and favourites-management
  surface — the primary discovery surface for all app capabilities.
- **Drawer** content is intentionally limited to high-use shortcuts. Favourites and recently-used
  tools provide personalised quick access.
- **Settings** is configuration, not the primary feature-discovery surface.
- All navigation is managed by `KernelNavHost` in `:app`. Do not create parallel navigation graphs.
- This document defines the target UX model. It does not require adding `ROUTE_TOOLS`, changing
  `KernelNavHost`, or migrating to Navigation 3 in this documentation slice.

### 1.2 Tools hub

The Tools hub is the launch-discoverability surface for existing app capabilities. It should link
to existing destinations rather than duplicating their implementation.

Preferred destinations include:

- Lists
- Notes
- Clock
- Convert
- Important dates
- People & Contacts
- Meal plans
- Settings
- Voice
- Model Management
- App Permissions

Use the existing Settings-style grouped row pattern rather than a dense icon grid.

Recommended structure:

```text
Tools

Productivity
  Lists
  Notes
  Meal plans

Time & planning
  Clock
  Important dates

People
  People & Contacts

Utilities
  Convert

App setup
  Settings
  Voice
  Models
  Permissions

Learn (persistent direct navigation row at the top, opens dedicated Learn screen)
  "Learn what Jandal can do" / "Example prompts to get started"
  Not an accordion: no collapsed "Getting started" state, no persisted expansion state
```

Each row uses the existing app visual language:

```text
Icon | Title
       Short description
       Optional status/count
```

Example row copy:

- **Lists** — Shopping, tasks, and reusable lists
- **Clock** — Alarms, timers, stopwatch, and world clock
- **People & Contacts** — Contact aliases and people Jandal can recognise
- **Convert** — Units, currency, and quick calculations
- **Voice & assistant** — Speech, wake word, default assistant and lock-screen actions
- **Models** — Downloads, availability, and inference preferences

Any Tools row or summary related to models / Model Management must follow
[`model-availability-ux-patterns.md`](./model-availability-ux-patterns.md). The Tools screen must
not invent new model state labels, badges, provider access flows, download actions, licensing
actions, or model-selection language. Model Management remains the authoritative interface for
model administration.

### 1.2a Settings cog on primary tabs

Settings is globally reachable from the top app bar of all three primary tabs (Chats, Actions, Tools)
via a dedicated Settings cog icon (Icons.Default.Settings) with content description "Settings".

The cog appears in the top app bar's `actions` slot, preserving the hamburger/drawer affordance
on the left (navigationIcon slot). The Tools Settings row and the drawer Settings entry remain
functional alongside the cog.

Opening Settings from the cog behaves as a child destination from the current tab:

```text
Chats → Settings → Back → Chats
Actions → Settings → Back → Actions
Tools → Settings → Back → Tools
```

Use `launchSingleTop = true` to prevent duplicate Settings destinations on repeated cog taps.
A stable test tag `top_bar_settings_button` is available for all three tabs.

### 1.2b Tools search

The Tools hub includes a local, deterministic search field for filtering tool destinations and
Learn example prompts. No model inference or server/semantic search is used.

- Empty query preserves the full grouped Tools layout.
- Non-empty query filters tool destinations (by title, subtitle, category, and keywords) and
  example prompts (by label, prompt text, and section title).
- Search results are displayed under clear "Tools" and "Example prompts" section headers.
- A clear button appears when search text is entered.
- A "No results found" state appears when no matches exist.
- Example prompts selected from search results open Actions as a draft/prefill only — they
  do not auto-execute. The user must tap Send to execute.
- Search uses case-insensitive substring matching.

without rewriting the screen. Future-friendly entry metadata should include:

- title
- subtitle
- group
- keywords
- destination route
- optional example prompt

Future search should be able to produce matches such as:

| Query | Suggested matches |
|---|---|
| `timer` | Clock, `set a timer for 5 minutes` |
| `shopping` | Lists, `add milk to shopping list` |
| `voice` | Voice & assistant settings, spoken responses |
| `model` | Model Management, model availability |
| `contacts` | People & Contacts |
| `convert cups` | Convert |

### 1.3 Tool examples and demo prompts

Example prompts live on a dedicated **Learn screen** (`ToolsLearnScreen`, route `tools/learn`).
The Tools hub contains a persistent, direct navigation row at the top of the screen
(tag `tools_row_learn`) that opens the Learn screen. It is not an accordion: there is no
collapsed `Getting started` state and no persisted expansion state. Learn example prompts are
visibly interactive/tappable rows with a trailing navigation affordance. Examples are never
rendered inline in the Tools hub.

The Learn screen uses grouped sections with a collapsed default showing two examples per
group and a **View more** button to expand that group to show additional prompts.

When the user taps an example prompt, the app navigates to the Actions screen using a safe
draft route (`actions?openSheet=true&draftQuery=<encoded prompt>`) which opens the Quick
Action bottom sheet with the prompt text prefilled. The user must tap **Send** to execute;
the prompt is never auto-executed on tap.

The `draftQuery` route parameter is separate from `initialQuery`/`widgetQuery`:

| Parameter | Route | Behaviour |
|---|---|---|
| `widgetQuery` | `actions?widgetQuery=...` | Auto-executes the query (widget/ADB path) |
| `draftQuery` | `actions?openSheet=true&draftQuery=...` | Opens sheet prefilled, does not execute |

Some examples, such as `Create a calendar event for soccer training`, are intentionally
incomplete to demonstrate that Jandal can ask follow-up slot-filling questions (e.g.
"What day is soccer training for?") before completing the action.

Example prompts may:

- show example text;
- explain what a capability does;
- navigate to Actions with prompt text prefilled;
- open a preview or confirmation sheet.

Example prompts must not:

- auto-execute side-effect actions;
- create alarms, timers, or reminders without confirmation;
- send messages;
- save memories;
- mutate lists or notes;
- change settings.

Any action that creates, deletes, sends, saves, schedules, or changes settings must require
explicit user confirmation in the destination flow.


### 1.4 Navigation from widget / external entry points

Widget activities (`VoiceCommandActivity`, `WidgetTextInputActivity`) fire an explicit intent to
`MainActivity` with extras, which `KernelNavHost` picks up via `LaunchedEffect(initialQuickActionQuery)`
and navigates to `"actions?widgetQuery=<text>&widgetVoice=<bool>"`.

A `savedStateHandle` boolean (e.g. `widgetQueryConsumed`) **must** guard any auto-execute logic
triggered by nav args — prevents re-execution on recompose and process-death restore.

### 1.5 Back-stack hygiene

Overlay activities launched from the widget (`VoiceCommandActivity`, `WidgetTextInputActivity`) declare:
- `android:taskAffinity=""` — isolated task, never merges with `MainActivity`'s back stack
- `android:excludeFromRecents="true"`
- `android:noHistory="true"` — not retained in the back stack

### 1.6 Navigation implementation reference

Implementation work for this pattern should review
[`android/nav3-recipes`](https://github.com/android/nav3-recipes) as navigation and UX-pattern
guidance only. Relevant areas to review include common top-level navigation UI, multiple back
stacks, responsive navigation surfaces, list-detail / two-pane layouts, deep links, correct Up
behaviour, and modularised navigation.

Do not treat this pattern as a requirement to migrate to Navigation 3. Any future Navigation 3
migration should be proposed and tracked separately after the launch navigation UX is proven.

### 1.7 Navigation feature test expectations

Any PR under [#751](https://github.com/NickMonrad/kernel-ai-assistant/issues/751) that changes
top-level navigation, drawer behaviour, Tools hub destinations, or demo/example prompt behaviour
must include an explicit test plan.

Document and validate:

- **Documentation/design slices** — Markdown renders correctly, links resolve, UX patterns do not
  contradict themselves, and the PR body clearly states whether the slice is design-only or
  implementation.
- **Compose/UI tests** — use where practical for primary tab visibility, visible Tools groups/rows,
  click navigation to linked destinations, and confirmation that Chats and Actions remain usable.
- **UI Automator / instrumentation** — use where practical for drawer open/close, system back,
  app-shell navigation across top-level destinations, blank-screen regressions, and duplicate or
  stranded back-stack states.
- **ADB/manual on-device smoke** — require PR evidence for implementation slices when device-level
  behaviour cannot be trusted from unit tests alone.

Future implementation PRs should add stable semantics identifiers for new navigation surfaces so
Compose UI tests and UI Automator flows can target them reliably. Prefer stable, descriptive names
grouped by screen/component rather than names derived only from display copy. Example tags:

```text
bottom_nav_chats
bottom_nav_actions
bottom_nav_tools
tools_screen
tools_group_productivity
tools_group_time_planning
tools_group_people
tools_group_utilities
tools_group_app_setup
tools_row_lists
tools_row_notes
tools_row_clock
tools_row_convert
tools_row_important_dates
tools_row_people_contacts
tools_row_meal_plans
tools_row_settings
tools_row_voice
tools_row_models
```

Tool hub and example test tags (v2 IA):

```text
tools_row_learn
tools_learn_screen
tools_learn_helper_copy
tools_learn_group_lists
tools_learn_view_more_lists
tools_learn_lists_add_milk
tools_learn_group_meal_planning
tools_learn_view_more_meal_planning
tools_learn_meal_plan_dinners_week
tools_learn_group_weather
tools_learn_view_more_weather
tools_learn_weather_current
tools_learn_group_utilities_conversions
tools_learn_view_more_utilities_conversions
tools_learn_convert_cups_ml
quick_action_input
quick_action_submit_button
quick_action_example_hint
```

Keep navigation-shell tests separate from the `llm_tools` harness:

| Area | Test approach |
|---|---|
| LLM tool-call generation after LLM fallthrough | `llm_tools` harness |
| Runtime tool markers, chip visibility, skill result, persistence | `llm_tools` harness |
| Navigation shell, Tools hub, drawer, system back | Compose UI / UI Automator / on-device smoke |
| Historical result visibility | #1113 |
| Detailed testing docs and report interpretation | #1118 |

Implementation PRs should include a short PR-body evidence section that clearly states the slice is
an implementation follow-up to this design/test-pattern alignment work, then covers:

- automated coverage added or updated;
- device coverage used for smoke checks;
- minimum navigation smoke scenarios such as `Launch app → Chats visible`, `Actions → visible`,
  `Tools → visible`, `Tools → Lists → Back`, `Tools → Clock → Back`, `Tools → Settings → Back`,
  `Tools → Actions → Tools → Chats`, and `Drawer opens from primary destinations`;
- automated screenshot capture via `ToolsHubScreenshotTest` saved to device external files and pulled via `adb pull`;
- confirmation that no blank screen was observed;
- any skipped checks, device limitations, or follow-up notes.


### 1.8 Favourite and recently used shortcuts

[#1233](https://github.com/NickMonrad/kernel-ai-assistant/issues/1233) introduces shortcut-level
favourites and recently used tracking for the navigation drawer.

#### 1.8a Shortcut Registry

A `ShortcutRegistry` object in `com.kernel.ai.navigation` defines all eligible shortcuts with
stable IDs, labels, icons, and navigation routes. The registry serves as the single source of
truth for drawer defaults, favourite eligibility, and recently-used tracking.

Each shortcut has:

- `id` — stable identifier used for persistence and lookup
- `label` — human-readable display name
- `icon` — Material icon displayed in the drawer
- `route` — navigation route or deep-link
- `parentToolId` — for sub-feature shortcuts (e.g. `clock.stopwatch` parent = `clock`)
- `canFavourite` — whether the shortcut is eligible for favouriting
- `canRecordRecent` — whether opens are tracked as recently used
- `isSettings` — whether this is the Settings entry (pinned separately)

Top-level shortcuts: Lists, Notes, Meal plans, Clock, Important dates, People & Contacts, Convert.
Sub-feature shortcuts: Clock Stopwatch, Clock Timer, Clock Alarms.
Settings is pinned at the bottom with a divider, not favourite-able, and not recent-able.
Unknown or removed shortcut IDs are ignored gracefully.

#### 1.8b Favourite persistence

Favourite shortcut IDs are persisted locally in a Room table (`favourite_shortcuts`) in the
`kernel_db` database. No telemetry, analytics, cloud sync, prompt recording, or action payload
recording is performed. Favouriting does not navigate or execute actions.

- `FavouriteShortcutEntity` — Room entity with id, sortOrder, addedAt
- `FavouriteShortcutDao` — Room DAO with observeAll, insert, delete
- `FavouriteShortcutRepository` — wraps the DAO, provides toggle/add/remove

The Tools hub displays a star (filled/outline) on eligible rows. Tapping the star adds or
removes the shortcut from favourites without navigating. Stable test tags follow the pattern
`tools_row_{id}_favourite`.

#### 1.8c Recently used tracking

Recently used shortcut IDs are persisted locally in a Room table (`recent_shortcuts`) in the
`kernel_db` database. Recording occurs when a user explicitly opens a shortcut from:

- Tools hub row tap
- Tools search result selection
- Navigation drawer item click

Recording does NOT occur for:

- Merely viewing the Tools hub or searching
- Learn example prompt taps (no stable shortcut ID)

Behaviour:

- Opens are deduplicated by ID (repeated opens update the timestamp).
- List is capped at 5 entries, newest first.
- Settings is excluded from recents.
- No prompt text, personal data, or action payloads are recorded.

#### 1.8d Drawer ordering

1. Favourite shortcuts first, in sort order.
2. Recently used shortcuts next, newest first, deduplicated against favourites.
3. Default shortcuts fill remaining space when favourites/recents are sparse.
4. Settings pinned at the bottom with a horizontal divider.

Duplicates across sections are avoided.

#### 1.8e Tools hub favourite affordance

The Tools hub shows a star toggle (filled when favourited, outline when not) on eligible
top-level tool rows. The star is a trailing icon button with test tag pattern
`tools_row_{id}_favourite`. Tapping the star toggles the favourite without triggering
navigation or executing any action.

#### 1.8f Future considerations

- Deep-linking to specific sub-feature tabs (e.g. opening Stopwatch directly instead of the
  Clock landing screen) is partially supported for clock sub-features via query parameters
  (`settings/side_panel?tab=stopwatch`). Full support for all sub-features may be added in
  a follow-up.
- Sub-feature favourite affordances in the Tools hub are not yet surfaced in the main tools
  list grid.

#### 1.8g Clock action pattern

- All Clock tabs use one consistent bottom-right voice FAB.
- Tab-specific primary actions stay inside tab content or empty states:
  - Timers: preset and custom timer actions live in the Timers card.
  - Alarms: `New alarm` lives in the alarms content header or empty state.
  - World Clock: `Add city` lives in the world clock content header or empty state.
  - Stopwatch: `Start stopwatch` lives in the stopwatch card.
- Avoid stacked FABs or duplicate primary actions unless there is a documented reason.
---

## 2. List / Collection Screens

This is the single most important pattern section. Every screen that manages a list of user items
(conversations, lists, important dates, meal plans, memories, etc.) **must** implement this pattern
unless there is an explicit documented reason not to.

### 2.1 Data layer requirements

Every list-managed entity needs these three fields:

| Field | Type | Purpose |
|-------|------|---------|
| `archivedAt` | `Long?` | Epoch ms when archived; `null` = active |
| `pinned` | `Boolean` | Sticky ordering above unpinned rows |
| `sortOrder` | `Int` | Manual drag-to-reorder position |

**Canonical DAO sort order:**
```sql
ORDER BY pinned DESC, sort_order ASC, updated_at DESC
```

This means: pinned items float to the top, then manual order, then recency as the tiebreaker.

**Repository methods to expose:** `archive()`, `restore()`, `pin()`, `unpin()`, `reorder()`,
bulk variants of archive and delete, and a `observeActive()` / `observeArchived()` query pair.

**Cleanup on bulk delete:** When deleting items that have associated `sqlite-vec` embedding entries,
delete the vector entries first to avoid orphaned RAG vectors.

### 2.2 Gesture model

| Gesture / Element | Behaviour |
|---|---|
| **Swipe left** | Archive. Green background + archive icon. Snap-back if cancelled; confirmation dialog before commit. |
| **Swipe right** | Delete. Confirmation dialog required. |
| **Long-press** | Enter multi-select mode. Replace `TopAppBar` with a selection-mode bar showing Archive/Restore + Delete icon buttons and a count badge. |
| **Trailing ⋮ icon** per row | Context menu: Rename, Pin or Unpin, Archive/Restore, Delete. |
| **Pin button** (trailing `IconButton`) | Shown only on pinned rows (filled pushpin, tappable to unpin); the archived view has no pin. |
| **Drag handle** | Drag-to-reorder. Use `sh.calvin.reorderable:2.4.3`. Persist new `sortOrder` on drop. |
| **Overflow menu** (top-right of screen) | "Show Archived" / "Show Active" toggle. |

> **Library:** `sh.calvin.reorderable:2.4.3` — already in the version catalog. Do not introduce
> an alternative reordering library.
>
> **Exception — hierarchical lists (`ListItemsScreen`):** drag-to-reorder with parent/sub-item placement uses the in-house `HierarchyDragController` (`feature/settings`), not `sh.calvin.reorderable`. The reorderable library cannot express group moves or per-frame hover over child gaps. Flat lists stay on the library.
>
> Drop anchors split by purpose: the insertion line sits on its own gap's centre and is hidden while that gap is off-screen; the drop chip anchors to that gap, else to the parent row's bottom edge, else to the finger. A chip-only anchor never draws a line.
>
> Rows stay still during a drag: only the insertion line and the drop chip move. A group drag collapses its children at lift, so the rows below it move up once. A hover switch to a new target applies at once; only a return to the target just left waits 100 ms, so a brisk drag highlights the target under the finger on the frame it stops. Within 64 dp of the bottom edge the list autoscrolls. Within 64 dp of the top edge it autoscrolls only once the finger has left that band or moved up 8 dp from its lift point, so a row lifted at the top of a scrolled list does not scroll on its own. At the start of the list, a 48 dp "Move to top of list" zone sits above the first row for the whole drag, as a drag-only list item keyed `DROP_TOP_ZONE_KEY`. The zone is decided once, on the first drag frame, from the layout that already holds the lift's group collapse: it is shown only when the list can scroll then. A list that cannot scroll, including a group whose collapse leaves one, has no zone, so its rows do not move at lift (H6, M17). A hover there drops "Top of list" (`TopLevelInsertion` before the first row). The first row's own gap is not a top zone target. At the end, the end zone drops at the bottom. A drop at the top scrolls the moved row into view once it settles. Two hints replace the chip when the target cannot be used: "Scrolling…" while the list moves under the finger, and "Can't drop here" for a refused target, which releases as no change.

### 2.3 Pinned section rendering

Pinned items render in a visually distinct sticky section above unpinned items. This is achieved
by partitioning the list at the DAO/ViewModel layer (not via lazy list headers), so the reorderable
library operates cleanly within each section.

### 2.4 Search

When search is required on a list screen:
- Search bar at the top of the list (not in the TopAppBar — keeps the TopAppBar stable).
- Filter via `LIKE '%query%'` on the display name/title column.
- Apply a `NULL` guard on the title column to prevent crashes for items not yet named.
- Escape wildcard characters (`%`, `_`) in the user's query to prevent accidental SQL injection via the LIKE pattern.

### 2.5 Archive behaviour

When a user navigates into an archived item's detail screen:
- Show an **"Archived · Read-only"** banner at the top.
- **Hide the input bar entirely** — no text entry, no send button, no action buttons.
- Skip any expensive initialisation that only makes sense for active items (e.g. do not init Gemma-4 for archived conversations).
- Apply `.navigationBarsPadding()` to the content column; use `contentWindowInsets = WindowInsets(0)` on the `Scaffold`.

### 2.5a Lost provider access on a synced Nextcloud list (#1548)

When a bound Nextcloud list can no longer be written — the share became read-only, or the owner
removed it — the list must say so and offer exactly one resolution path:

- Banner at the top of the list detail uses the error container, and the row indicator carries the
  durable state label (`Unsynced changes`, `Unavailable`); no state is colour-only.
- **Unsynced changes** (local work stranded by the access change) offers **Keep as local copy** and
  **Discard local changes**. Neither is applied automatically, and the work is never pushed.
- **Unavailable / read-only without stranded work** offers **Save as local copy**, which keeps the
  original list bound and owner-following and puts the editable copy in a new local list.
- Content-edit affordances (add, edit, check, reorder, multi-select) are disabled while the list is
  blocked; device-local fields (pin, archive, favourite, reminder) stay available.
- Overflow menus offer the same resolution entries so they are reachable without opening the list.

### 2.6 Retention / cleanup

List items with an archiving lifecycle should have a configurable retention period:
- Store retention preference in `ChatPreferences` DataStore (or a feature-specific DataStore).
- Default: 7 days. Options: 1 / 3 / 7 / 14 / 30 days / Never (−1).
- Implement cleanup as a `@HiltWorker` `CoroutineWorker` scheduled daily with a `battery-not-low` constraint.
- The worker deletes archived items past the retention cutoff, cleaning `sqlite-vec` entries before the bulk `DELETE`.
- Expose the retention setting under **Settings → [Feature] Preferences**.

---

## 3. Tabs within a Screen

When a screen needs two logical views over the same data (e.g. Recent / Favourites, Active / Archived):

- Use Material 3 `TabRow` + `HorizontalPager` (or equivalent Compose-native tab pattern).
- Tab labels are short nouns: "Recent", "Favourites", "Active", "Archived" — not verb phrases.
- The active tab is persisted in the ViewModel (`rememberSaveable` for transient state, DataStore for persistent preference).
- Do not put a tab row inside a `LazyColumn` header — keep it as a sibling above the list.

---

## 4. Settings Integration

Every feature that has user-configurable behaviour gets a dedicated settings screen or section:

- **Screen naming:** Settings → [Feature Name] Preferences (e.g. "Chat Preferences", "Voice Preferences").
- **Navigation:** Accessible from the main Settings screen. Never buried more than one level deep.
- **Persistence:** DataStore is the standard for user preferences. Room is for structured data. Do not use SharedPreferences for new settings.
- **Defaults must be explicit** — every DataStore key must declare a default in the preferences class, not rely on DataStore's implicit null/zero default.

---

## 5. Chat UI Patterns

### 5.1 Input bar

- The input bar lives at the bottom of the chat screen, docked above the navigation bar.
- The input bar stores its draft as a saveable `TextFieldValue` (including selection) and syncs edits to `ChatViewModel.onInputChanged()`. Only explicit ViewModel replacement events (send-clear, smart replies, external drafts, voice transcripts) replace the local field; ordinary state echoes must not overwrite in-progress typing.
- `showControlRow` (PTT / voice controls row visibility) is driven by `draftText.isBlank()`.
- Attachment picker state lives in `InputBar` scope, not `ChatContent`.

### 5.2 Stop / cancel buttons

Two distinct stop actions exist — keep them visually distinct:

| Action | Icon | Colour |
|--------|------|--------|
| Cancel LLM inference (generation) | `Stop` | `errorContainer` background |
| Stop voice / TTS playback | `Close` | Standard icon button |

Never merge these into a single button.

### 5.3 Tool call chips

Tool calls appear as collapsible `AssistChip` elements in the chat stream (`ToolCallChip`):
- Collapsed by default; tap to expand and show request JSON + result.
- Provide a copy-to-clipboard icon button: copies `[Tool: name]\nRequest: <json>\nResult: <result>`.
- Use `LocalClipboardManager` (Compose API) — no system service boilerplate.
- Success and error states have distinct icons.

### 5.4 Per-message speaker button

Every assistant message bubble shows a `VolumeUp` icon button that plays/stops TTS for that
message independently of the global voice mode. The button is always visible on assistant bubbles,
not just when voice mode is active.

Quick Action cards show the same `VolumeUp` play/stop button at the top-right of the card header, before copy and delete. Starting a card stops any other Actions voice output. The icon is the only playback control on cards, so no "Speaking response" banner appears for card speech.

In Chat, a reply that shows a rich card (weather, calendar) hides its text bubble, so the card carries the `VolumeUp` button (calendar: in the card header, 48dp touch target). In Actions the card header's own button is used and the rich card shows none.

### 5.4a Agenda cards (calendar readout, #1942)

- One row per event: a time column, then the title, then an optional detail line (calendars · location). When duplicate copies of one event were merged (#1974), the detail lists every calendar it is in, e.g. `Work, Family · Room 2`. The time column is as wide as the widest time on the card plus 12dp, so titles align and never touch the time at large font scales.
- Multi-day windows group rows under a day header; a single day has no header.
- The first 3 rows (compact Actions card) or 5 rows (elsewhere) are shown, then a `Show more (N)` / `Show less` text button. A day with no visible rows is hidden with its header.
- Speech is shorter than the card: one sentence per event (time and title), no calendar or location, and a short pause after the "You have N events" sentence.
- Colours: the card container is `surfaceContainerHighest` with a 1dp `outlineVariant` border (Jandal `#F0EDE6` light, `#262626` dark; system colours via the same roles). The border keeps it visible against the page in Chat light (about 1.03:1) and the `ActionHistoryCard` parent in Actions dark (about 1.08:1). Time and title are `onSurface`; the detail line is `onSurfaceVariant`. Do not use `tertiaryContainer`: Jandal does not set it, so it falls back to the Material default (pink light, maroon dark) and reads as an error (#1974).
- The list preview card (`ListPreview`, Actions lists) uses the same neutral container and text roles for the same reason.

### 5.5 Streaming / loading states

- Show a "Thinking…" / progress indicator while the model is initialising or generating.
- The thinking mode indicator (chain-of-thought) is distinct from the generating spinner.
- Cancelled generation: clear the spinner and reset model conversation state immediately — do not leave UI in a perpetual loading state.

### 5.6 Pinned status surface

When a feature has an active background session (e.g. meal planner generating), surface it in the
`InputBar` as a pinned status chip — not as a modal or a toast. The chip shows a brief activity
label (e.g. "Generating meal plan", "Generating recipe 2 of 5"). Two tones: `WORKING` and `DONE`.

### 5.7 Archived conversation screen

- `isArchived = true` → show "Archived · Read-only" banner; hide input bar entirely.
- Do not initialise the inference engine for archived conversations.

### Chats first-run welcome, download banner, and Getting started

- The first-run welcome waits for the setup wizard. Before the first-run decision is recorded, Chats shows only its loading state, so the welcome never flashes under the wizard (#1855).
- A wizard left unfinished (Back on its first step) shows a "Setup isn't finished" card with **Finish setting up**, not a blank list. The FAB column is hidden on that card and on the welcome.
- A download queued for Wi-Fi is reported as downloading, so it shows **Waiting for Wi-Fi** with a **Use mobile data** action on the welcome card. The Chats banner reads "Waiting for Wi-Fi to download <model>" and shows no progress bar.
- The Chats banner covers only the conversation model. Tapping it opens Getting started, not Models.
- Getting started is reachable from the Chats menu, the download banner, and Settings → About. Its **Start chatting** clears the Getting started entry from the back stack.
- The welcome shows an optional **Introduce yourself to Jandal** card above **Start chatting** while the profile is empty and the card is not dismissed (#2530). **Introduce yourself** opens an intro chat, enabled only once the conversation model is ready. The reply is appended to the profile, and **Not now** hides the card for good. The User Profile screen offers the same intro again, under the same readiness gate.
- Scrollable Chats and Actions content clears the three-FAB stack with the shared `FabStackClearance`, so the two lists do not drift apart.

---

## 6. Touch Targets and Spacing

- **Minimum touch target:** 48dp for all `IconButton` elements in `TopAppBar` (Material 3 guideline).
- **Chat bubble vertical padding:** 6dp between bubbles.
- **Input bar top padding:** 8dp.
- **Inline element spacers:** 4dp.

---

## 7. Confirmation Dialogs

Destructive actions require a confirmation dialog before committing:
- Swipe-to-delete → confirm dialog.
- Swipe-to-archive → confirm dialog (with snap-back on dismiss).
- Bulk delete (multi-select) → confirm dialog showing count.
- Do not auto-delete or auto-archive without user confirmation.

Dialog copy follows Material 3 conventions: title is a noun phrase ("Delete conversation?"), body
gives consequence, buttons are "Cancel" (dismiss) and the destructive action verb ("Delete", "Archive").

---

### 7.1 Settings-action result dialog

When a skill fails in a way the user can fix in Settings (for example, a contact is missing from
People & Contacts), the result carries `SkillResult.Failure.actions` (`SettingsAction` list). The
Quick Actions (`ActionsScreen`) shows a `PermissionOverlayDialog` titled with the failure message, body
"Choose what to do next.", one action per settings destination, and a **Not now** action.
Chat (`ChatScreen`) shows the same dialog for the same failure, and the text reply carries the `error` guidance.

- The `error` text always names the in-app next step (for example "Add them in Tools, People and Contacts."), so voice and model replies keep the guidance without the dialog.
- The dialog is dismissible from **Not now**, the scrim, and back. Test tags: `settings_action_dialog`, `settings_action_not_now`, `settings_action_<index>`.
- Choosing an action deep-links into the destination. Prefill payloads (for example a contact alias) are consumed once so rotation does not reopen them.
- Spoken confirmation ("yes" to "Call now?") is not part of this pattern yet; the dialog's buttons are the only confirmation path.

## 8. Multi-select Mode

Multi-select is entered via long-press on any list item:

1. Long-press → enters multi-select mode.
2. `TopAppBar` transitions to a selection-mode bar: back arrow (to exit), item count, and action icons (Archive, Delete, etc.).
3. Checkboxes appear on each row; the long-pressed item is pre-selected.
4. Tapping any row outside the checkbox area toggles selection.
5. Pressing the back arrow (or system back) exits multi-select without performing any action.
6. "Select all" is optional but should be included for lists that commonly need bulk operations.

---

## 9. Contextual Menus (⋮)

Each row in a list screen exposes a trailing `⋮` `IconButton` that opens a `DropdownMenu`:
- **Archive/Restore** — toggles archive state.
- **Rename** — inline rename dialog or sheet.
- **Delete** — with confirmation.

The order is always: non-destructive actions first, destructive action last. Do not reorder.

---

## 10. Empty States

Every list screen must handle the empty state explicitly:
- Show a centred illustration or icon + short message when the list is empty.
- The message is action-oriented: "No conversations yet. Start a new chat." not "Nothing here."
- Do not show empty state while loading — show a loading indicator instead.
- Separate empty states for Active and Archived views.

---

## 11. Drawer — Compact Quick-Access Launcher

The drawer provides compact quick-access shortcuts for common destinations across the app.
It is intentionally scoped as a dense launcher, not a full catalogue. Its role is distinct from
the Tools hub:

```text
Tools tab = full catalogue, search, learning, descriptions
Drawer    = compact quick-access shortcuts (evolving to favourites/recent tools)
Settings  = configuration, reachable from both Tools and the drawer
```

### Current shortcut set

The drawer shows the following destinations for launch:

- Lists
- Notes
- Clock
- Convert
- Important dates
- People & Contacts
- Meal plans
- Settings

Every drawer destination is also reachable through Tools. No launch-critical capability is
drawer-only. Settings is reachable from the primary-tab Settings cog and the drawer.

### Access

- **Hamburger menu icon** on the top app bar of all three primary tabs (Chats, Actions, Tools).
- **Swipe gesture** on primary tab screens.

### Future evolution

- [#1213](https://github.com/NickMonrad/kernel-ai-assistant/issues/1213) will improve Tools hub
  density so it works better as the full catalogue surface.
- [#1233](https://github.com/NickMonrad/kernel-ai-assistant/issues/1233) will add favourite and
  recently-used shortcut support to the drawer, evolving it into a personalised quick launcher.

### Compatibility with Tools

- Do not make the drawer a second full Tools catalogue.
- **Tools** is the full catalogue, search, learning, and descriptions surface.
- **Drawer** is the compact quick-access surface.
- Do not remove the drawer without a replacement for its quick-access role.
- Do not assume every future destination belongs in bottom navigation; evaluate whether it
  belongs in Tools, the drawer, or a nested flow under an existing destination.

---

## 12. Compose Patterns and Conventions

### State hoisting
- UI state is hoisted into the ViewModel as `StateFlow<UiState>` (sealed class with `Loading`, `Ready`, `Error` variants).
- Compose screens collect state with `collectAsStateWithLifecycle()`.
- Local transient state (e.g. dialog open, scroll position) uses `remember`/`rememberSaveable` in the composable.

### Theme
- **Dark default** (AMOLED-friendly). Light mode available.
- **Material 3 Dynamic Color** — use `MaterialTheme.colorScheme.*` tokens; never hardcode colour values.
- `errorContainer` / `onErrorContainer` for destructive / error-state UI elements.

### Reorderable lists
- Library: `sh.calvin.reorderable:2.4.3`.
- Exception: hierarchical lists use `HierarchyDragController` (see the note under §2.2).
- Always persist the new order to the database on drop — do not rely on in-memory state surviving process death.

### Scaffold / insets
- Use `Scaffold` with `contentWindowInsets = WindowInsets(0)` when managing insets manually (e.g. archived screens).
- Apply `.navigationBarsPadding()` to the content column, not to the Scaffold directly, when custom bottom padding is needed.

---

## 13. Pattern Checklist for New Feature Screens

Before raising a PR for any new feature that adds a list/collection screen, verify:

- [ ] Data layer: `archivedAt`, `pinned`, `sortOrder` fields present (or document why not)
- [ ] DAO sort order: `pinned DESC, sort_order ASC, updated_at DESC`
- [ ] Swipe-left = archive, swipe-right = delete, both with confirmation dialogs
- [ ] Long-press enters multi-select mode
- [ ] Per-row ⋮ context menu: Archive/Restore, Rename, Delete
- [ ] Drag-to-reorder via `sh.calvin.reorderable:2.4.3`
- [ ] Pin button (filled/outline toggle)
- [ ] Overflow menu: Show Archived / Show Active toggle
- [ ] Archived detail screen: banner + hidden input + no model init
- [ ] Settings screen for feature preferences (DataStore, explicit defaults)
- [ ] Retention/cleanup WorkManager job if items are archivable
- [ ] Empty state handled for both Active and Archived views
- [ ] Search (if applicable): LIKE with NULL guard and escaped wildcards
- [ ] Confirmation dialogs for all destructive actions
- [ ] Touch targets ≥ 48dp

---

## 14. Model Availability (Cross-Reference)

Model discovery, acquisition, selection, and lifecycle management follow a separate, dedicated
pattern document: **[`model-availability-ux-patterns.md`](./model-availability-ux-patterns.md)**.

The Models screen groups chat brain, memory search, and quick-command models into role sections, with a
"Still needed" card and read-only voice status rows. See the "Models Screen Role Sections (#1857)"
section of the model availability patterns.

The model availability patterns govern:

- All model cards, model lists, and model selection screens
- Download, validation, and repair flows
- Provider sign-in, license acceptance, and gated-access workflows
- Voice Preferences model display (delegates download/auth/licensing to Model Management)
- Assistant Settings model configuration
- Agent Configuration model selection
- The four top-level states: **Ready**, **Preparing**, **Action Required**, **Unavailable**

When building any screen that surfaces models — whether in Settings, Voice Preferences, Assistant Settings,
Agent Configuration, or a dedicated Model Management screen — read
[`model-availability-ux-patterns.md`](./model-availability-ux-patterns.md) first.
Do not invent parallel model states or action labels.

## Lock-screen opt-in row (#2673)

- Where: Voice settings, above speech recognition. One switch row, 48dp minimum height.
- Turning on shows a one-time explanation dialog (Turn on / Cancel). If the phone locks while it is open, the dialog is replaced by "Unlock your phone to turn this on." and nothing is switched on.
- Turning off is immediate. The opt-in is switched on only while the phone is unlocked.
