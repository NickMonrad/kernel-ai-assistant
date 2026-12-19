# Play Store screenshot plan (#1262)

**Status: plan only.** Captures happen later, on the **release candidate** (not a debug build), once the RC
is built. The existing S21 and S23U captures in [`screenshots/`](screenshots/README.md) are debug-build drafts. Use
them as a reference for framing only, and recapture them.

Listing copy: [`listing.md`](listing.md).

## Rules for every shot

- **Demo data only.** Fictional names, places and events. No real contacts, calendar entries, locations, account names,
  phone numbers or notification content. The repo is public, so this applies to the files too.
- **Say "Jandal".** Captions and any visible text use "Jandal", not "Gemma". The model name only appears in Settings.
- **Phone:** Samsung S23 Ultra (`RFCW11265XH`) is the primary device. Use the S21 only for a second check.
- **Status bar:** crop it out. Samsung One UI ignored demo mode in the last capture, so the status bar cannot be cleaned.
- **Format:** 24-bit RGB PNG or JPEG, 320 to 3840 px per side, with the long side at most twice the short side.
  The crop in the last set (1056 × 2112, 2:1) is a good model.
- **Captions:** one line, overlaid on the top of the image, sentence case, no emoji, under 40 characters.
- **Alt text:** under 140 characters, describing the screen and the fictional data.
- **Never include:** "Hey Jandal" or wake-word screens, Usage Access or any permission prompt, Nextcloud credentials,
  About (debug or export) screens, a camera or gallery picker, or the debug badge.
- **Check the release build.** The app must be the `release` variant from the RC. Confirm the release package name, not the
  `.debug` one (see `AGENTS.md`, debug package is `ai.jandal.assistant.debug`).

## Shot list (8 phone screenshots, in order)

| # | Screen | Demo data to show | Caption overlay | Notes |
|---|---|---|---|---|
| 1 | Chat: a completed answer | Question: "What's a kiwi bird?" Short, plain answer. No thinking text, no error or "generation was cancelled" message. | Chat with Jandal, right on your phone | Capture on the S23U. The S21 debug build leaked thinking text, so check the RC output first. |
| 2 | Quick actions history | "Set a 10 minute timer" and "Set an alarm for 6:30am tomorrow", both confirmed | Timers and alarms, just by asking | Use numerals. The spelled-out "sixty minute" request produced a 6-minute timer on the debug build. |
| 3 | Clock: timers | Presets and one active 10-minute countdown | A built-in clock for timers and alarms | Cancel the timer after capture. |
| 4 | Lists: "Camping trip" | Parent list with a child group: tent, sleeping bags, head torch, marshmallows, sunscreen | Lists for shopping, packing and more | Show one group expanded to show sub-items. |
| 5 | Meal plan | A fictional week of dinners with recipe cards and one favourite; a shopping list created from it | Plan the week's dinners, then shop | Needs LLM generation on the RC. If it is not reliable, drop this shot. |
| 6 | Memory | Three fictional memories, for example "Our dog is called Biscuit" and "I like my coffee as a flat white", each with a delete button | Memory you can see and delete | No real names. Do not show the clear-all control if it is not confirmed on the RC. |
| 7 | Settings: Voice | Voice choice list (the release-visible Piper voices are Cori, Northern English Male and Jenny). Push-to-talk is the chat mic button, not a setting | Talk to Jandal, and hear it reply | Do not show the Hey Jandal toggle or any wake-word or Usage Access rows. Crop to the voice choice. |
| 8 | Model management | E-2B ready, with its size, and E-4B shown with its size and status | The AI model is stored on your phone | Show the sizes. Only show "Update" if the RC shows it. Do not show anything that looks like a download in progress that is failing. |

Feature shots not in the set: weather (needs the network, and the place must be fictional), messages and email
(compose screens show recipients), and the Nextcloud and calendar screens (too personal, and need an account).

Back-up shots, if one above fails review: Tools hub ("Learn" examples and the tool list, from
`01-tools-hub.png`), and the Legal and privacy screen (`12-legal-privacy.png`). Use only if the owner asks for a
privacy-focused shot.

## Feature graphic (1024 × 500)

- **Source:** [`docs/brand/jandal-feature-graphic-1024x500.png`](../brand/jandal-feature-graphic-1024x500.png).
  It is 1024 × 500, 8-bit RGB PNG (no alpha), which meets Play's feature graphic format.
- **Check before use:** the artwork has not been visually reviewed in this plan. Check its wording and colours, and
  confirm it contains no personal data, before it is uploaded.
- **Video:** the YouTube preview (#1736) needs a feature graphic set before it will show. Set one.

## App icon (512 × 512)

- **Source:** [`docs/brand/jandal-icon-512.png`](../brand/jandal-icon-512.png). 512 × 512 32-bit RGBA PNG, under the
  1024 KB limit.
- **Master:** [`docs/brand/jandal-icon.svg`](../brand/jandal-icon.svg). It is copied from
  `app/src/main/res/drawable/ic_launcher_background.xml` and `ic_launcher_foreground.xml`. If the launcher icon
  changes, re-export the PNG from the SVG and update `docs/brand/README.md`.
- **Monochrome mark** (not for Play): [`docs/brand/jandal-mark.svg`](../brand/jandal-mark.svg).

## Open items

- Confirm the release build renders the chat answer without a thinking leak or cancel message (shot 1).
- Confirm the meal plan is reliable on the RC (shot 5), or drop it.
- The site's "8 GB+ RAM recommended" conflicts with the owner's 6 GB wording. This is #2676 work, not this plan.
