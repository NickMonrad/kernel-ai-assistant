# Play Store Release Build Guide

This document describes the release build process for Jandal AI's first Play Store publication.


## Overview

Jandal AI uses **Google Play App Signing**. The flow is:

1. For the first signed release, Nick creates an upload keystore locally; no existing keystore is required.
2. Configure Gradle release signing using local-only `keystore.properties` (see [Signing Setup](#signing-setup)).
3. Build a **signed** release AAB with the upload key.
4. Upload the signed AAB to the Play Console.
5. Google Play App Signing generates and manages the app signing key used to sign APKs delivered to users.
6. Future releases are also signed with the same upload key before upload.

The upload key authenticates your uploads to Play Console; Google's app signing key signs the APKs that reach users.
Because the Play Store manages the final signing key, the upload key is only used to authenticate uploads — not to sign the APKs that reach users.

## Build Commands

```bash
./gradlew clean :app:bundleRelease -PversionCode=N
```

- `versionCode` is a monotonically increasing integer. The AAB is written to `app/build/outputs/bundle/release/app-release.aab`.
- The `versionName` in `build.gradle.kts` is `"0.1.0"` as the prefix. Release builds report `0.1.<versionCode>` (see [GitHub APK for testers](#github-apk-for-testers-without-play)); debug builds report `0.1.0`.
- Release builds use `-PversionCode=N` when an explicit code is required; otherwise they default to `1`.
- Release signing reads `keystore.properties` at the repository root. A detached worktree cannot see an unrelated main-checkout file. To use the owner's existing file without copying it, pass `-PreleaseSigningPropertiesFile=/absolute/path/to/keystore.properties`; this path names the properties file only and does not expose its contents.

### Build output

| Property | Value |
|---|---|
| `applicationId` | `ai.jandal.assistant` |
| `versionCode` | `1` (first release) |
| `versionName` | `0.1.<versionCode>` for release (e.g. `0.1.1`); `0.1.0` for debug |
| `compileSdk` | `36` |
| `targetSdk` | `36` |
| `minSdk` | `35` |
| AAB path | `app/build/outputs/bundle/release/app-release.aab` |
| AAB size | ~129 MB (unsigned release AAB at `7c769f288`, `arm64-v8a` and `x86_64` only) |

## Signing Setup

### Local builds

For this first signed release, Nick creates a new upload keystore on a trusted local host. Do not create or store release keys in the repository or ordinary CI; the only CI copies are the `play-release` and `play-internal` environment secrets described in [Publish from GitHub](#publish-from-github). Keep the keystore outside the checkout and on an encrypted, owner-controlled volume.

Generate the key interactively with the JDK `keytool`; it prompts for passwords, which must not be passed as command-line arguments:

```bash
umask 077
mkdir -p "$HOME/.local/share/jandal"
chmod 700 "$HOME/.local/share/jandal"
keytool -genkeypair -v -storetype JKS \
  -keystore "$HOME/.local/share/jandal/jandal-upload.jks" \
  -alias jandal-upload -keyalg RSA -keysize 2048 -validity 10000
chmod 600 "$HOME/.local/share/jandal/jandal-upload.jks"
```

Use strong passwords and keep them in a password manager, separately from the keystore. Make encrypted backups, including one offline. Test a restored backup by running `keytool -list -v -keystore <path> -alias jandal-upload` (interactive password prompt) and comparing the certificate SHA-256 fingerprint.

Create the project-root `keystore.properties` locally. The file is ignored by `.gitignore`, but contains plaintext at rest; protect it with owner-only permissions:

```properties
storeFile=/absolute/path/outside/checkout/jandal-upload.jks
storePassword=<set-locally>
keyAlias=jandal-upload
keyPassword=<set-locally>
```

Replace placeholders locally; never paste password values into chat, GitHub, or repository files. Then run:

```bash
chmod 600 keystore.properties
```
Gradle uses this file only when present. All four entries and the keystore file are required; incomplete configuration fails without printing credential values. With no file, release builds remain unsigned for CI. The release variant keeps application ID `ai.jandal.assistant`. For a local signing-properties file outside the checkout, pass its path with `-PreleaseSigningPropertiesFile=/absolute/path/to/keystore.properties`; Gradle reads the file directly, and the file remains untracked.

## Migration impact

Existing `com.kernel.ai` installs will not upgrade in place, and app data will not carry over to `ai.jandal.assistant`. The owner may uninstall the old app whenever they choose.
Build from a clean checkout at the approved full source SHA. Nick must approve the monotonically increasing `versionCode`; choose one fixed ISO-8601 UTC `buildTimestamp` and reuse both values exactly for any rebuild. Gradle embeds the timestamp in `BuildConfig`, so fixing it avoids build-time variation in that field.

```bash
git rev-parse HEAD
test -z "$(git status --porcelain)"
read -r -p "Nick-approved versionCode: " RC_VERSION_CODE
read -r -p "Fixed buildTimestamp (ISO-8601 UTC): " RC_BUILD_TIMESTAMP
./gradlew clean :app:assembleRelease \
  -PversionCode="$RC_VERSION_CODE" \
  -PbuildTimestamp="$RC_BUILD_TIMESTAMP"
```

With signing configured, the APK is `app/build/outputs/apk/release/app-release.apk`. Record the full source SHA, build timestamp, `versionName`, `versionCode`, signer certificate SHA-256, and APK SHA-256 with the test record. The embedded `BuildConfig.GIT_SHA` is the first eight characters of the source commit.

For bit-for-bit reproducibility, repeat the clean build with the same full source SHA, toolchain, approved version code, fixed timestamp, and signing key; compare the resulting APK SHA-256 values. If they differ, record that reproducibility was not demonstrated.


Verify package/version, signature, signer, and artifact digest before treating the APK as an RC candidate:

```bash
aapt dump badging app/build/outputs/apk/release/app-release.apk
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
sha256sum app/build/outputs/apk/release/app-release.apk
```

Confirm `package: name='ai.jandal.assistant'` and the approved version values in the `aapt` output. Record the signer certificate digest from `apksigner` and the file digest from `sha256sum`. This creates a locally signed APK only; it does not upload to Play or prove Play-delivered signing/acceptance.

The same local-only signing configuration can sign a release AAB:

```bash
read -r -p "Nick-approved versionCode: " RC_VERSION_CODE
read -r -p "Fixed buildTimestamp (ISO-8601 UTC): " RC_BUILD_TIMESTAMP
./gradlew clean :app:bundleRelease \
  -PversionCode="$RC_VERSION_CODE" \
  -PbuildTimestamp="$RC_BUILD_TIMESTAMP"
```

The AAB is written to `app/build/outputs/bundle/release/app-release.aab`.

### CI builds

Ordinary CI (`ci.yml`) still does not receive or use release signing or Play credentials; only the manual, environment-gated [Play release workflow](#publish-from-github) does. CI's release APK/AAB outputs remain unsigned and are used only for build/packaging checks. CI's explicit `-PversionCode=${{ github.run_number }}` is preserved for unsigned builds; GPP's `AUTO` resolution runs only for a publish task and selects the next Play versionCode when uploading.

## One-command internal Play upload

GPP publishing runs either locally by the owner or from the manual, environment-gated [Play release workflow](#publish-from-github). Credential checks are gated to publish-bundle invocations, so missing Play credentials do not affect builds, tests, lint, or CI. The first app registration/upload must be completed manually in Play Console; subsequent signed releases can use GPP. The app applies the official `com.github.triplet.play` plugin, Gradle Play Publisher 4.1.1, the current stable release compatible with AGP 9.

### One-time owner setup

1. In Google Cloud Console, create a project (or select the owner-controlled project used for Jandal) and enable the **Google Play Android Developer API**.
2. Create a service account in that project, then create and download a JSON key. Store it outside the repository at `$HOME/.local/share/jandal/play-publisher.json` (or supply `-PplayServiceAccountFile=/absolute/path/to/key.json` / `PLAY_SERVICE_ACCOUNT_FILE`).
3. Protect it: `mkdir -p "$HOME/.local/share/jandal" && chmod 700 "$HOME/.local/share/jandal" && chmod 600 "$HOME/.local/share/jandal/play-publisher.json"`. Never commit, print, or copy this key into the checkout.
4. In Play Console → **Users and permissions**, invite the service-account email and grant access only to **Jandal AI**. Enable testing-track release permissions only; do not grant production release or listing-management permissions.
5. Keep the upload keystore and its local signing properties configured as described in [Signing Setup](#signing-setup). A detached worktree can refer to the owner's properties file by path without copying it.
6. No separate bundletool install is needed: `:app:verifyReleaseBundleForPlayUpload` resolves bundletool through Gradle and passes it to the verifier. A `bundletool` on `PATH` or a `BUNDLETOOL_JAR` still takes precedence when present.

### Publish to internal testing

```bash
ANDROID_HOME=~/.local/share/android-sdk \
  ./gradlew :app:publishReleaseBundle \
  -PreleaseSigningPropertiesFile="$HOME/.local/share/jandal/keystore.properties"
```

To publish to the closed test instead, add `-PplayTrack=alpha`. In this repo's main checkout the signing properties file is `keystore.properties` at the checkout root; pass that path when publishing from a worktree.

Update `app/src/main/play/release-notes/en-AU/default.txt` before each upload (Play allows 500 characters).

This uploads the signed release AAB to the **internal** track. `-PplayTrack` accepts only `internal`, `alpha` (closed testing), or `beta`; GPP's production tasks are disabled, and its promote task is enabled only for the **Play promote** workflow (see [Promote a release](#promote-a-release-play-promoteyml)). Moving a build to production is done there, or by hand in Play Console (see [Release steps](#release-steps)). GPP's `AUTO` version resolution chooses one more than the highest Play version for an upload, while explicit `-PversionCode` remains effective for non-publish builds such as CI. Release notes come from `app/src/main/play/release-notes/en-AU/default.txt`. Store listing text and images remain console-managed and are not part of bundle publishing.

The local command above remains the alternative to publishing from GitHub.

### Publish from GitHub

`.github/workflows/play-release.yml` runs the same `:app:publishReleaseBundle` task on a GitHub runner. It is `workflow_dispatch` only, runs only from `dev` (internal track) or `main` (internal or alpha), refuses any other ref or track in the `Require a release ref and track` job, and reads its credentials from environment-scoped secrets. Alpha runs use the `play-release` environment and wait for the owner's approval; internal runs (including `bundle_only`) use `play-internal`, which has a 5-minute wait timer and no reviewer. No secret reaches the job before its environment's protection rules pass. It offers only the `internal` and `alpha` (closed testing) tracks; there is no production option. Moving a built release along the path (internal → production) and controlling the production rollout is a separate workflow, **Play promote** (`.github/workflows/play-promote.yml`), described in [Promote a release](#promote-a-release-play-promoteyml). The release path no longer includes closed testing (`alpha`): the `alpha` upload above is kept for compatibility only and is not part of the release path.

#### One-time setup

The `play-release` environment (repository **Settings › Environments › play-release**) is configured as:

| Setting | Value |
|---|---|
| Required reviewers | `NickMonrad` |
| Prevent self-review | Off. The owner both starts and approves runs; turning it on would leave nobody able to approve. |
| Allow administrators to bypass configured protection rules | Off, so admin rights cannot skip the approval. |
| Deployment branches and tags | **Selected branches and tags**, `main` only |

It holds these five **environment** secrets (not repository secrets):

| Secret | Value | Set with |
|---|---|---|
| `PLAY_UPLOAD_KEYSTORE_BASE64` | `base64 -w0` of the upload keystore | `gh`, piped (below) |
| `PLAY_SERVICE_ACCOUNT_JSON` | Full contents of the service-account JSON key | `gh`, stdin redirect (below) |
| `PLAY_UPLOAD_STORE_PASSWORD` | Keystore password | Web UI |
| `PLAY_UPLOAD_KEY_ALIAS` | Key alias, e.g. `jandal-upload` | Web UI |
| `PLAY_UPLOAD_KEY_PASSWORD` | Key password | Web UI |

Set the two file-based secrets on the owner host by streaming the files straight into `gh`, so the values never appear as a command-line argument, in shell history, on screen, or in a file in the checkout:

```bash
base64 -w0 ~/.local/share/jandal/jandal-upload.jks | gh secret set PLAY_UPLOAD_KEYSTORE_BASE64 --env play-release
gh secret set PLAY_SERVICE_ACCOUNT_JSON --env play-release < ~/.local/share/jandal/play-publisher.json
```

Type the three short secrets in **Settings › Environments › play-release › Environment secrets › Add environment secret**. To rotate a value, repeat the same command or form; nothing else changes. The service account holds testing-track release permissions only (see [One-time owner setup](#one-time-owner-setup)), and the app's first upload must already have been made manually in Play Console, because `AUTO` version resolution reads the existing Play version codes.

#### Internal-track environment (`play-internal`)

Internal-track runs use a second environment, `play-internal`, so internal builds (which reach only the owner's internal testers) don't need a manual approval. Alpha (closed testing) runs still use `play-release` and its required reviewer. The job picks the environment from the track input: `internal` → `play-internal`, `alpha` → `play-release`.

Configure **Settings › Environments › New environment › `play-internal`**:

| Setting | Value |
|---|---|
| Required reviewers | None |
| Wait timer | 5 minutes, so a run started by mistake can be cancelled before it gets the secrets |
| Allow administrators to bypass configured protection rules | Off |
| Deployment branches and tags | **Selected branches and tags**, `dev` and `main` only (exactly these two). The play-release workflow does not run the environment check; `scripts/release/play_environment_check.sh play-internal` does, and it refuses any other list |

Environment secrets can't be shared between environments, so add the same five secrets to `play-internal`, using the same commands as above with `--env play-internal`, and the three short ones in **Settings › Environments › play-internal › Environment secrets**. Until they exist, internal runs stop at **Check required secrets** without uploading anything.

Trade-off: internal runs (including `bundle_only` runs, whose track defaults to `internal`) need no approval. `dev` and `main` require a pull request but no approving review, so anyone with write access can merge a change, start an internal run and, after the 5-minute wait timer, run that code with the upload keystore and Play service-account secrets. That is enough to publish an internal build, create a public GitHub pre-release, build a signed `bundle_only` AAB, or copy the credentials. The service account can release to every testing track, so the `play-release` reviewer protects alpha only while the workflow on `dev` and `main` is unchanged. The workflow has no `pull_request` trigger. It accepts `dev` with the internal track only, and `main` with internal or alpha; every other pair is refused.

Write access is currently limited to the owner's two accounts; review this if a collaborator is added.

#### Release steps

Candidates are built from `dev`; hotfixes from `main` (see [Branches: dev, main and hotfixes](play-store/production-runbook.md#branches-dev-main-and-hotfixes)). Every build goes to **internal testing** first. The owner smoke tests it there, then promotes the same build straight to **production**, with **Play promote** (see [Promote a release](#promote-a-release-play-promoteyml)). Closed testing (`alpha`) is not on the release path; its upload stays for compatibility only.

| Track | Google review | Testers |
|---|---|---|
| Internal testing (`internal`) | Normally none; installable within minutes | Up to 100, by email list in Play Console. The owner's account must be on the list. |
| Open testing (`beta`) | Not on the release path. Kept for compatibility only | Open testing opt-in |
| Production (`production`) | Google review applies; the rollout is staged (start at 0.1, raise, complete or halt) | All users, through the rollout |
| Closed testing (`alpha`) | Not on the release path. Kept for compatibility only | Email lists or the testers' Google Group |

1. Update `app/src/main/play/release-notes/en-AU/default.txt` and merge it to the branch you will build from: `dev` for a candidate, `main` for a hotfix. The run builds the head of the selected branch when it starts, so the notes must be merged first.
2. **Actions › Play release › Run workflow**: set **Use workflow from** to `dev` (candidate) or `main` (hotfix), keep the track on `internal`, tick **github_release**, then **Run workflow**. Any other ref, or `alpha` from `dev`, fails in the `Require a release ref and track` job without requesting approval.
3. Open the run. For **alpha**, `Publish to Play` waits for review; choose **Review deployments**, tick `play-release`, then **Approve and deploy**. The job receives the secrets only after this approval. For **internal**, the job waits for the `play-internal` wait timer instead (cancel the run within it to stop the upload).
4. The job builds and signs the AAB, rejects it if unsigned (`verifyReleaseBundleForPlayUpload`), uploads it to internal testing with the next Play `versionCode`, and removes the credentials. With **github_release** ticked, the same Gradle run also builds the signed release APK (`:app:assembleRelease`, ordered before the upload) and publishes it as a GitHub **pre-release** (see below), which Obtainium and the Latest badge ignore. If the APK build fails, nothing is uploaded to Play.
5. **Smoke test:** the owner updates from the Play internal-testing link and checks the build on a real phone. The GitHub pre-release is public and downloadable, but Obtainium doesn't offer it, so non-Play testers don't get it unless someone points them at it.
6. **Promote to production:** after the smoke test passes, run **Play promote** with `action=promote-production` and the internal build's `version_code`, using the rollout options in the table below (see [Promote a release](#promote-a-release-play-promoteyml)). It moves the same build to production without rebuilding it. The same steps can be done by hand in Play Console under **Internal testing › Promote release › Production**. Once the release is live, move the candidate's commit to `main` (runbook, Branches, section 3). Closed testing (`alpha`) and open testing (`beta`) are not on the release path.
7. **Publish the GitHub APK:** turn the pre-release into the full, Latest release so GitHub and Obtainium testers get it:

   ```bash
   gh release edit v0.1.<versionCode> --prerelease=false --latest
   ```

8. If the smoke test fails, don't promote. Delete the pre-release and its tag (`gh release delete v0.1.<versionCode> --cleanup-tag`), fix it on `dev` (current build) or `main` (hotfix), and start again from step 1; the next upload gets a new `versionCode`.

Choosing `alpha` in the workflow uploads straight to closed testing, skipping the smoke test, and always publishes the GitHub APK as a full, Latest release. Testers who opted into internal testing, including the owner, only receive internal-track builds, so they won't get a build uploaded straight to `alpha`. Keep that for when the owner explicitly wants to skip internal testing. Build 6 (0.1.6) went this way, before this process was written down.

The workflow decodes the keystore and writes the signing properties file and service-account JSON under `$RUNNER_TEMP` (outside the checkout) with `umask 077`, passes only their paths to Gradle, and deletes them in an always-run step. Passwords never appear as `-P` arguments.

#### Promote a release (`play-promote.yml`)

The step-by-step production runbook (staged rollout, halt criteria, hotfixes, release notes and declaration checks) is in [docs/play-store/production-runbook.md](play-store/production-runbook.md). Start with its **First live use** checklist.

**Play promote** moves a release that is already in Play to the next track. It never rebuilds, re-signs or uploads a bundle, so the build tested on internal is the build that reaches production, with the same versionCode. It is `workflow_dispatch` only and refuses any ref other than `main`, like the upload workflow. The promoted versionCode may have been built from a `dev` commit: promotion checks the versionCode and its track in Play, never the source branch, so that is expected. The branch rules for moving the candidate's commit to `main` are in [Branches: dev, main and hotfixes](play-store/production-runbook.md#branches-dev-main-and-hotfixes).

The only allowed path is **internal → production** (owner decision, 21 Dec 2026). Each step is a separate dispatch with its own approval. No step uses closed testing (`alpha`) or open testing (`beta`).

| Step | Action | Dispatch inputs | Play effect | Environment (reviewer) |
|---|---|---|---|---|
| 1a | `promote-production` | `version_code` = the internal build's versionCode, `rollout` = `staged` (default), `user_fraction` empty (defaults to `0.1`) | internal → production, staged rollout (`inProgress`) at 10% | `play-production` (required reviewer) |
| 1b | `promote-production` | `version_code` = the internal build's versionCode, `rollout` = `full` | internal → production at 100% (`completed`). Use this for the **first** production release: Play may refuse a staged rollout there. It is not the default | `play-production` |
| 2 | `rollout-raise` | `version_code` = the production build's versionCode, `user_fraction` = `0.5` | raises the in-progress rollout to 50% | `play-production` |
| 3 | `rollout-complete` | `version_code` = the production build's versionCode | rolls out to 100% (`completed`) | `play-production` |
| 4 | `rollout-halt` | `version_code` = the production build's versionCode | halts the rollout (`halted`); users stop receiving the update | `play-production` |

Owner decision: an update to production starts as a staged rollout at 0.1. After a quiet day, raise it to 0.5 (step 2), then complete it (step 3). Use the full rollout (1b) only for the very first production release.

**Resuming a halted rollout:** a halted release can be resumed with `rollout-raise` (a `user_fraction` at or above the current fraction) or with `rollout-complete`. Both use the halted release's versionCode.

Every dispatch has **dry_run** ticked by default. A dry run validates the request, runs the guard tests and writes the plan to the run summary. It needs no credentials, requests no environment approval and sends nothing to Play. Untick **dry_run** only when the plan matches what you intend.

##### What runs before anything changes

1. **Plan job** (no environment, no secrets): `scripts/release/play_promote_plan.sh` checks the action, step order, versionCode (1 to 2100000000, no leading zero), user fraction (greater than 0 and less than 1) and rollout value. It also cross-checks the environment the promote job will request against its own answer, and stops on a mismatch before any approval is requested.
2. **Approval:** the job waits for the environment's reviewer.
3. **Read-only pre-check** (`scripts/release/play_promote_precheck.sh`): with the access token from the keyless sign-in (below), it opens a Play edit, reads the tracks it needs, then deletes the edit. Nothing is committed. It refuses unless Play's state matches the request:
   - `promote-production`: the versionCode is the highest on internal, and no production rollout is already `inProgress`.
   - `rollout-raise`: production has an `inProgress` or `halted` release with that versionCode, and the new fraction is at least its current fraction.
   - `rollout-complete`: that release is `inProgress` or `halted`.
   - `rollout-halt`: that release is `inProgress`.

   The guard tests (`scripts/release/test_play_promote_plan.sh`) run these checks against fixture JSON, and run the pre-check's HTTP flow against a stub `curl`, with no network. A full `rollout=full` is refused unless production has never had a release.
4. **Gradle** runs `:app:promoteReleaseArtifact` only after the pre-check passes.

Gradle-play-publisher 4.1.1 does **not** check `--version-code`: it overwrites the versionCodes on the source track's releases, and Play accepts any uploaded code. That is why the pre-check exists. Do not rely on Gradle to refuse a wrong code.

Gradle also refuses the task unless `GITHUB_WORKFLOW_REF` names `play-promote.yml@refs/heads/main`, so a local run cannot promote, even with credentials on the machine.

##### Flags used

The promote job runs one Gradle task, `:app:promoteReleaseArtifact`, with these flags (names checked against the plugin's 4.1.1 classes and its `--help` output):

- `--from-track` (`internal` or `production`)
- `--promote-track` (`production` only, the same track for a rollout change)
- `--release-status` (`completed`, `inProgress` or `halted`)
- `--user-fraction` (only with `inProgress`)
- `--version-code`

The plugin has no separate halt flag: halting is `--release-status halted`. The same-track form (`--from-track production --promote-track production`) is how the plugin documents updating a rollout (its `--update` option is the same thing). The Gradle task is gated: `app/build.gradle.kts` enables `promoteReleaseArtifact` only when `-PplayPromote=true` is passed, and every other `promote*` task stays disabled.

##### Release notes

Before the Gradle step, the promote job deletes `app/src/main/play/release-notes`. That stops this checkout's next-build notes from overwriting the notes the existing release already carries, so the promoted release keeps its own notes.

##### Concurrency and cancelling

The promote job shares the `play-release` concurrency group with the upload workflow, so a promotion never overlaps an upload. The group sits on the promote job only, so the check-ref and plan jobs never queue. `cancel-in-progress` is false: a promotion already running is never cut short. GitHub keeps one pending run per concurrency group, so a newer queued run replaces an older queued one. Cancel stale runs that are waiting for approval by hand. An urgent halt can always be done directly in Play Console.

##### Keyless sign-in (Workload Identity Federation)

The promote workflow holds no service-account key. Each run requests a short-lived GitHub OIDC token, and `google-github-actions/auth` (pinned to a commit SHA in the workflow) exchanges it for a Google access token for the promote service account. The action also writes an `external_account` credentials file and sets `GOOGLE_APPLICATION_CREDENTIALS`. Gradle-play-publisher 4.1.1 reads that file through application default credentials (its `useApplicationDefaultCredentials` option, which the promote build turns on only when `PLAY_USE_ADC=true`, set by this workflow). The upload workflow keeps its service-account key and is unchanged.

The two values the workflow needs are **repository variables**, not secrets, because they identify the provider and the account but grant nothing on their own.

Owner setup, in Google Cloud project `jandal-play` (project number `784055224291`):

1. Enable the IAM Credentials API and the Google Play Android Developer API for the project.
2. Create the workload identity pool and the OIDC provider. The provider condition restricts sign-in to this repository, `main`, and the promote workflow:

   ```bash
   gcloud iam workload-identity-pools create github --project=jandal-play --location=global \
     --display-name="GitHub Actions"
   gcloud iam workload-identity-pools providers create-oidc github-actions --project=jandal-play --location=global \
     --workload-identity-pool=github \
     --issuer-uri=https://token.actions.githubusercontent.com \
     --attribute-mapping="google.subject=assertion.sub,attribute.repository=assertion.repository" \
     --attribute-condition="assertion.repository == 'NickMonrad/kernel-ai-assistant' && assertion.ref == 'refs/heads/main' && assertion.workflow_ref.startsWith('NickMonrad/kernel-ai-assistant/.github/workflows/play-promote.yml@refs/heads/main')"
   ```

   The provider resource name is `projects/784055224291/locations/global/workloadIdentityPools/github/providers/github-actions`.
3. Create the promote service account `play-promote@jandal-play.iam.gserviceaccount.com` if it does not exist. Create **no key** for it. Let the provider impersonate it:

   ```bash
   gcloud iam service-accounts add-iam-policy-binding play-promote@jandal-play.iam.gserviceaccount.com \
     --project=jandal-play --role=roles/iam.workloadIdentityUser \
     --member="principalSet://iam.googleapis.com/projects/784055224291/locations/global/workloadIdentityPools/github/attribute.repository/NickMonrad/kernel-ai-assistant"
   ```
4. In **Play Console › Users and permissions**, invite `play-promote@jandal-play.iam.gserviceaccount.com` and grant it access to **Jandal AI** only, with the release permissions the promotions need: read access to the internal track for the pre-check, and release to production for the production actions. Use the exact labels Play Console shows. Do not grant account-wide admin rights.
5. Set the two repository variables (**Settings › Secrets and variables › Actions › Variables**):

   ```bash
   gh variable set PLAY_WIF_PROVIDER --body "projects/784055224291/locations/global/workloadIdentityPools/github/providers/github-actions"
   gh variable set PLAY_PROMOTE_SERVICE_ACCOUNT --body "play-promote@jandal-play.iam.gserviceaccount.com"
   ```

   The **Validate promotion** job fails before any approval is requested if either variable is unset. Dry runs do not need them.

Limits to know about:

- The provider condition checks the repository, `main` and the workflow file. It does not name the GitHub environment. The `play-production` reviewer gate is enforced by GitHub before the promote job starts, not by Google.
- The first live run is the first real test of the auth action's credentials file and of ADC in Gradle-play-publisher. Neither is exercised in CI without credentials. Check the **Authenticate to Google** and **Promote the release** steps on the first run.

**Revoking access:** disable the provider (`gcloud iam workload-identity-pools providers update-oidc github-actions --project=jandal-play --location=global --workload-identity-pool=github --disabled`). Every promote sign-in stops at once. Re-enable with `--no-disabled`. For a permanent stop, also remove the `roles/iam.workloadIdentityUser` binding, and remove the user from Play Console.

##### Promote a release: one-time setup for `play-production`

Create **Settings › Environments › New environment › `play-production`** **before the first non-dry dispatch**. GitHub creates an environment named in a job silently, with no protection rules, if it does not exist. So the **Validate promotion** job checks the approval environment before any approval is requested (`scripts/release/play_environment_check.sh`). It refuses unless the environment reads back as HTTP 200 with a required reviewer, `can_admins_bypass` false, and custom branch policies naming exactly `main` (type `branch`). A missing `play-production` therefore stops the run before anything else happens.

| Setting | Value |
|---|---|
| Required reviewers | `NickMonrad` (the repo owner) |
| Prevent self-review | Off, as for `play-release` |
| Allow administrators to bypass configured protection rules | Off |
| Deployment branches and tags | **Selected branches and tags**, `main` only |
| Environment secrets | **None.** Add nothing here |

The environment holds **no secrets**. Its protection is the required reviewer, and sign-in is the keyless setup above. Do not add the upload keystore or any service-account key here.

##### Promote a release: exact dispatch

Start **Actions › Play promote › Run workflow**, keep **Use workflow from** on `main`, and set the inputs. Example for step 1a, with the default dry run:

```bash
gh workflow run play-promote.yml --ref main \
  -f action=promote-production -f version_code=<internal versionCode> \
  -f rollout=staged -f user_fraction= -f dry_run=true
```

Then rerun with `-f dry_run=false` once the plan is right. The job waits for the `play-production` reviewer. It holds no secret, so the reviewer gate is the only stop before the keyless sign-in runs.

#### Bundle only (manual Console upload)


Play refuses to commit a release while a policy declaration is missing, and some declarations (for example the exact alarm permission) only appear in **App content** once Play has a bundle that needs them. Because the normal run uploads and commits in one edit, a refused commit discards the upload. To get past this, run **Play release** with **bundle_only** ticked and **version_code** set higher than any code in **All app bundles**. The job runs the release attribution gate, builds and verifies the signed AAB (`:app:verifyReleaseAttributionMetadata`, `:app:verifyReleaseBundleForPlayUpload`), sends nothing to Play, removes the credentials and keeps the AAB as a 1-day `release-bundle` artifact. Upload that file on **All app bundles › Upload new version** and complete the declaration. Then release that same bundle from the Console (**Internal testing › Create new release › Add from library**, with the notes from `app/src/main/play/release-notes/en-AU/default.txt`). Don't follow it with a normal workflow run for the same code: GPP picks the next versionCode from track releases only, so a bundle that sits only in the library is invisible to it and Play would reject the duplicate.

#### GitHub APK for testers without Play

Testers who don't use the Play Store get the same build as the Play test track as a single signed APK on [GitHub Releases](https://github.com/NickMonrad/kernel-ai-assistant/releases). The `publish` job runs one Gradle command, `:app:publishReleaseBundle -PgithubTesterApk=true`, for internal runs with **github_release** ticked (the normal process) and for alpha runs. `publishReleaseBundle` depends on `:app:verifyTesterApkForPlayPublish` (in `app/build.gradle.kts`), which depends on `assembleRelease`, `bundleRelease` and GPP's `processReleaseVersionCodes`. So the APK is built and checked after GPP has fixed the versionCode, and before GPP uploads anything. The `github-release` job has `contents: write` and no secrets; it only downloads the staged APK (artifact retention 1 day) and creates the release. The signing job keeps `contents: read`.

- **Version:** release builds (Play bundle and APK) report `versionName` `0.1.<versionCode>`. The prefix comes from `defaultConfig.versionName` in `app/build.gradle.kts`, so a version bump changes both. Debug builds keep `defaultConfig.versionName`. Because Play and GitHub report the same versionName, About, diagnostics and report emails match across channels.
- **Tag and title:** `v0.1.<versionCode>` and `Jandal AI 0.1.<versionCode>`, for example `v0.1.5`. Internal runs create a pre-release that becomes a full release after promotion (see [Release steps](#release-steps)); alpha runs create a full release straight away. The release body names the track (closed testing or internal testing) it was uploaded to. After a build is promoted from internal testing it still says internal testing; edit the release text on GitHub if that matters.
- **Asset:** exactly one, `jandal-ai-0.1.<versionCode>.apk`, signed with the upload certificate. The APK SHA-256 and the signer certificate SHA-256 are in the release body, not as extra assets.
- **Checks before upload** (`scripts/release/verify_tester_apk.sh`, run by `verifyTesterApkForPlayPublish`): `aapt2 dump badging` must show `ai.jandal.assistant`; the versionName must equal `0.1.<versionCode>`; the APK versionCode must equal the single Play-assigned code in `app/build/intermediates/gpp/release/available-version-codes.txt`; the APK must have exactly one distinct `apksigner` signer certificate and the AAB exactly one `keytool` signer; and the APK signer's certificate digest must equal the AAB signer's own certificate (the first certificate of that signer, not the rest of its chain, so an upload key with a certificate chain still passes and an APK signed by a CA in that chain does not). A failure stops the run before `publishReleaseBundle` uploads, so Play gets no build whose APK failed these checks.
- **After upload:** staging and the `github-release` job still run after Play has the build. If either fails, Play has a build with no GitHub APK; see Re-running below.
- **Signer digest:** the `publish` job's `Build tester APK and publish release bundle to Play` step prints the build-tools directory, the APK signer digest, the AAB signer count and signer digest, and how many certificates keytool listed, before the comparison; the `Tester APK ok` line and the release body repeat the signer digest. If the check fails, compare the two printed digests: different digests mean a real signing problem.
- **First alpha runs:** the first two alpha runs failed at this signer check before any upload. CI picks the newest build-tools on the runner, which became 37.0.0, and its `apksigner` changed the line format from `Signer #1 certificate SHA-256 digest:` to `V2 Signer: certificate SHA-256 digest:` (or `V3.0 Signer:`, `V2 Signer #1:` for several signers). The old pattern found no APK digest. The verifier and the release-body step in `play-release.yml` now accept both formats; the second run printed `APK signer SHA-256: <none>` and a single bundle certificate, which ruled out a certificate chain.
- **Re-running:** if only the `github-release` job fails (for example the GitHub API), use **Re-run failed jobs**. It downloads the staged APK again without another Play upload, as long as the artifact is still within its 1-day retention. After that, the artifact is gone and the release cannot be rebuilt from this run; start a new run instead. A new run uploads a new versionCode, so the earlier Play build stays on the track and should be halted in Play Console if it is not wanted.
- A re-run of the same run for the same versionCode fails at `gh release create` because the tag exists. This only happens on a manual re-run of the whole workflow.

##### Install notes for testers

- Download `jandal-ai-0.1.<versionCode>.apk`, allow installs from your browser, and open it.
- Updates: install the newer APK over the top; settings and downloads are kept.
- **Can't mix with Play installs.** Play re-signs with Google's app-signing key, so the GitHub APK has a different signature. Switching between Play and GitHub needs an uninstall first, which deletes the app's data and downloaded models.
- No automatic updates in the app. Watch the repo's releases, or use Obtainium below.
- Feedback: Settings → About → Email support, or a GitHub issue.

#### Obtainium

Obtainium (ImranR98/Obtainium) tracks the GitHub releases directly:

1. Add app, source **GitHub**, URL `https://github.com/NickMonrad/kernel-ai-assistant`.
2. Leave **Include prereleases** off. Promoted and alpha tester builds are full releases, so they are candidates. Internal builds waiting for the smoke test, debug builds and PR builds are pre-releases and are ignored.
3. Optional: set the APK filter regex to `^jandal-ai-.*\.apk$` so only the tester APK is considered.
4. Leave **Verify latest tag** off. By default Obtainium takes the newest full release by date. Turning on **Verify latest tag** would make it use the release marked Latest, which the workflow sets on alpha runs and the promote step sets on internal builds, so either setting works.
5. Obtainium compares the release tag (`v0.1.<versionCode>`, with the `v` stripped) with the installed app's versionName. Both are `0.1.<n>` in standard `x.y.z` form, so version detection stays enabled and each build is distinct.

Obtainium cannot install over a Play-installed copy (different signature), so use one channel per device.

## Security Rules

- Keystore files and passwords are never committed; `keystore.properties` is ignored and contains plaintext at rest.
- Keep the locally generated upload keystore outside the checkout; retain encrypted backups, including one offline, and store passwords separately in a password manager.
- Never pass passwords in command-line arguments or Gradle `-P`/`-D` properties. Gradle reads them only from a signing properties file: the ignored local `keystore.properties` (owner read/write only), or the owner-only temporary file the Play release workflow writes and deletes.
- Play Console credentials and service-account keys remain outside the repository. The promote workflow holds no key: it signs in with Workload Identity Federation (see [Keyless sign-in](#keyless-sign-in-workload-identity-federation)).
- Ordinary CI gets no release signing material and continues producing unsigned release outputs. Only the manual Play release workflow, from `dev` (internal track only) or `main`, receives signing and Play credentials: through `play-release` (required reviewer) for alpha and `play-internal` (5-minute wait timer, no reviewer) for internal. The Play promote workflow stores no key: it signs in with Workload Identity Federation, and runs through `play-production` (required reviewer) for every action, including halt.

## Versioning Convention

`versionCode` is a monotonically increasing integer. Local non-publish builds default to `1` unless `-PversionCode` is supplied. GPP `ResolutionStrategy.AUTO` resolves a publishing bundle to the next available Play versionCode; it does not change CI's explicit run-number versionCode because CI does not execute publish tasks. `versionName` is `<major.minor>.<versionCode>` for release builds (Play and tester APK) and `defaultConfig.versionName` for debug builds; see [GitHub APK for testers](#github-apk-for-testers-without-play).



## Play Console Flow

1. **Create your app** in the Play Console (if not already created).
2. **Upload the signed AAB** to the Internal Testing or Production track.
3. **Play App Signing enrollment** — Google will prompt you to enroll. Follow the on-screen flow to register your upload key.
4. Once enrolled, Google manages the production signing key. Future signed AAB uploads are automatically re-signed with the enrolled app signing key for user delivery.


### Local validation

Use `jarsigner` and `keytool` to verify the AAB signature, signer certificate, and digest. If `bundletool` is installed, validate the bundle structure as well:

```bash
bundletool validate --bundle=app/build/outputs/bundle/release/app-release.aab
jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab
keytool -printcert -jarfile app/build/outputs/bundle/release/app-release.aab
sha256sum app/build/outputs/bundle/release/app-release.aab
```

Compare the AAB signer certificate SHA-256 fingerprint with `keytool -list -v -keystore <path> -alias <alias>` output (interactive password prompt). Record that fingerprint and the AAB SHA-256 with the source SHA, `versionName`, Nick-approved `versionCode`, and fixed `buildTimestamp`. Verify the APK separately with `apksigner verify --verbose --print-certs` and `sha256sum`; compare its signer fingerprint with the local keystore listing. These commands do not sign or upload either artifact.

### AAB upload rejected by Play Console

Verify the AAB is signed (not unsigned) by running:

```bash
# For AABs: verify JAR signature
jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab

# If bundletool is installed: validate the bundle structure
bundletool validate --bundle=app/build/outputs/bundle/release/app-release.aab
```

### Gradle version mismatch

The project requires Gradle 9.1.0 and AGP 9.0.1. If the Gradle wrapper is out of date, run `./gradlew wrapper --gradle-version=9.1.0`.
