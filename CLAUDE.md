# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

An Android app (Kotlin, Jetpack Compose, Material 3) that mirrors phone contacts to a
user-chosen folder as one vCard-4.0 file per contact, for bidirectional replication to other
devices via **Syncthing**. `minSdk = compileSdk = targetSdk = 36` (Android 16 only).

## Build & test

There is **no system JDK, Android SDK, or Gradle** on this machine — they were installed under
`~/androidbuild` (outside the repo) and `local.properties` points `sdk.dir` there. Every Gradle
invocation needs these env vars:

```bash
export JAVA_HOME=~/androidbuild/jdk/jdk-17.0.19+10
export ANDROID_HOME=~/androidbuild/sdk
export PATH="$JAVA_HOME/bin:$PATH"
GRADLE=~/androidbuild/gradle-8.13/bin/gradle   # use this, not ./gradlew (wrapper jar is absent)

"$GRADLE" :app:assembleDebug --no-daemon                 # build APK → app/build/outputs/apk/debug/app-debug.apk
"$GRADLE" :app:testDebugUnitTest --no-daemon             # JVM unit tests
"$GRADLE" :app:compileDebugKotlin --no-daemon            # fast compile-only check
# single test class / method:
"$GRADLE" :app:testDebugUnitTest --tests "org.jw.contactsfilesync.data.vcard.VCardCodecTest" --no-daemon
"$GRADLE" :app:testDebugUnitTest --tests "*.VCardCodecTest.roundTripPreservesCoreFields" --no-daemon
```

Only **pure-JVM logic is unit-tested** (`app/src/test`): `VCardCodecTest` (vCard round-trip +
content hashing) and `SyncSignatureTest` (the early-out signature). Anything touching
ContactsContract / SAF / WorkManager is verified on a device, not in JVM tests — keep such logic
out of `VCardCodec` and the `signature()` helper so they stay testable.

`adb` is at `~/androidbuild/sdk/platform-tools/adb`; `aapt2` (for inspecting the APK) at
`~/androidbuild/sdk/build-tools/36.0.0/aapt2`. No device is normally connected. If the build
cannot resolve Kotlin errors from the tail of output, grep for `^e: `.

If the toolchain is ever missing, it must be re-provisioned: Temurin JDK 17, Android
cmdline-tools → `sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0"`,
and Gradle 8.13.

## Architecture

The pivot type is `data/model/ContactRecord` — a device-independent contact. `ContactsRepository`
(ContactsContract) ⇄ `ContactRecord` ⇄ `VCardCodec` (vCard text). Identity is always the UID,
never the name.

**`SyncEngine.sync()` is the whole system** and runs as five ordered phases in one mutex-guarded
cycle (`sync/SyncEngine.kt`). It begins with a **battery early-out**: it computes an
order-independent `signature(summaries, files)` from the one cheap contacts scan + one folder
listing it needs anyway, and if it equals the `lastSyncSignature` stored at the end of the last
completed cycle, it records "No changes" and returns before doing any further scans/reads. The
signature is re-stored (from post-cycle state) at the end of a full cycle. Phases:

- **M — merge consolidation:** if one Android aggregate carries several of our UID markers (two
  contacts were linked), keep the lexicographically smallest UID (deterministic across devices),
  delete the redundant marker + file, let Phase A re-export the survivor with combined data.
- **A — phone → folder:** for each **DEVICE-account** contact whose `CONTACT_LAST_UPDATED_TIMESTAMP`
  changed, encode and write `<uid>.vcf`. Contacts in other accounts (Google, Signal annotations, …)
  are skipped; a once-synced contact that has since left DEVICE is "frozen" (not re-exported, not
  re-imported over, never deleted).
- **B — folder → phone:** for each file whose mtime/size changed and was not claimed by a
  phone-side change this cycle (Phase A claims a uid only when the phone timestamp moved or it
  rewrote the file — phone wins), decode and upsert **into the DEVICE account**.
- **C — deletions:** propagate missing-on-one-side removals, gated by safety guards (below).
- **D — conflicts:** record `*.sync-conflict-*.vcf` for the UI; never auto-import them.

Three invariants make this work — do not break them:

1. **Filenames are stable `<uid>.vcf`, never hash-based.** This is intentional: only stable paths
   let two devices' simultaneous edits collide so Syncthing produces `*.sync-conflict-*` files.
   Change detection therefore uses directory metadata (mtime+size) and the phone timestamp, not
   the filename. See `data/files/FolderRepository`.
2. **`ContactMapping` (Room) is the arbiter of "what changed since last sync"**, not the phone or
   folder. `lastContentHash` (SHA-256 of the normalized vCard) breaks the export↔import feedback
   loop: a change the app itself just wrote hashes identically and is skipped.
3. **Deletions hard-delete the mapping row** (there is no live tombstone). This is what lets a
   restored `.vcf` re-import. The `deletedTombstone` column exists but is never set true.

**Sync scope is the device-local "DEVICE" account only** — hardcoded, no per-account UI.
`ContactsRepository.deviceAccount()` detects it as the local account (null type or
`com.android.contacts`) holding the most contacts. DEVICE is both the only account exported *and*
the account new imports are created in, so contacts converge to DEVICE on every device. Imports
deliberately do **not** go to a custom app-owned account: an account type not registered with
AccountManager can be purged by ContactsProvider's account cleanup, whereas DEVICE is permanent.
Messaging apps like Signal only *annotate* existing DEVICE contacts (custom-mimetype action rows
we ignore); they own no real data, so there's nothing to sync from them.

**UID durability:** the UID is stored both in the vCard and as a hidden ContactsContract data row
(`ContactsRepository.UID_MIME`) placed on the *safest* raw contact of an aggregate
(`pickMarkerRawContactId`: our account > device-local > Google > generic > messaging apps last),
so it survives and so import-writes don't fight another app's sync adapter (Signal, WhatsApp, …).

**Labels** (ContactsContract groups) sync as vCard `CATEGORIES`, matched across devices by exact
title (duplicates → lowest group id). Only the DEVICE account's non-system, non-deleted groups
count; imports create missing groups there. Adding/removing a member bumps the contact timestamp,
but renaming/deleting a label does **not** (and a deleted local group lingers as a `deleted=1`
tombstone), so `ContactsRepository.labelFingerprint()` is folded into the early-out signature and,
when it differs from `lastLabelFingerprint`, Phase A re-reads every DEVICE contact (the content
hash still skips unchanged ones). Empty labels are not synced.

**Deletion safety:** `SyncEngine` refuses to propagate deletions when a whole side reads empty or
more than ~half of tracked items would be wiped (min 5) — the usual cause is a transient glitch
(folder unmounted, contacts query returned nothing), not a real mass delete. It logs a "Safety
stop" to History instead.

**Scheduling:** `SyncScheduler` uses WorkManager — periodic (hourly default; interval options incl.
15-min floor and manual-only) + an expedited one-shot for "Sync now". `SyncWorker` runs the engine
as **ordinary background work — deliberately no foreground service** (the data-sync FGS path was
the source of on-device crashes and buys nothing for a short local sync). The periodic request
carries a `setRequiresBatteryNotLow(true)` constraint (scheduled syncs pause on low battery);
"Sync now" is unconstrained. `BootReceiver` reschedules after reboot/update.

**DI is a hand-rolled `AppContainer`, not Hilt** — everything is constructor-injected; workers and
screens reach it via `(applicationContext as ContactsFileSyncApp).container`.

**UI** (`ui/`): Compose + Material 3, screens wired in `ui/App.kt`; no ViewModels — screens read
repo/DAO Flows via `collectAsStateWithLifecycle` and call repositories/`SyncScheduler` directly.

## Gotchas

- `VCardCodec` must stay pure-JVM (no Android imports) so it unit-tests without a device;
  ContactsContract type ints are hardcoded there as documented stable constants.
- vCard output uses `prodId(false)` and dates are stored as text so the content hash is
  deterministic and Android's exact date strings round-trip.
- ez-vcard adds property types via the property's `getTypes()` list; there is no `.version()` on
  the text writer (set `vcard.version` instead).
- The home "Contacts synced" figure is recomputed every sync (`SettingsRepository.syncedCount`) as
  the count of DEVICE contacts that have a file — **not** a raw `contact_mapping` row count.
  Each sync also prunes mapping rows whose contact *and* file are both gone. (Displaying the raw
  row count previously caused a doubling bug after delete/re-import cycles.)
- **App hibernation ("Manage app if unused")** is checked in the UI, not the engine
  (`ui/UnusedAppRestrictions.kt`): after ~3 months unopened (background syncs don't count) Android
  stops the app (no WorkManager runs) and auto-revokes contacts access; the SAF folder grant
  survives (verified on an emulator). A hibernated app can't warn anyone, so onboarding and Home nag
  until `isAutoRevokeWhitelisted` is true, and Home offers to re-grant contacts if revoked.
  Emulator test: `cmd app_hibernation set-state`, then `device_config put permissions
  auto_revoke_unused_threshold_millis2 1000` + `cmd jobscheduler run -u 0 -f
  com.android.permissioncontroller 2`.
- "Delete contacts by account" (Settings → Danger zone) uses `ContactsRepository.listAccounts()` /
  `deleteAccount()`; it deletes an account's contacts *and* their files (propagates everywhere),
  so it is gated behind a confirmation and requires an accessible folder.
