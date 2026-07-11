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
cycle (`sync/SyncEngine.kt`):

- **M — merge consolidation:** if one Android aggregate carries several of our UID markers (two
  contacts were linked), keep the lexicographically smallest UID (deterministic across devices),
  delete the redundant marker + file, let Phase A re-export the survivor with combined data.
- **A — phone → folder:** for each contact whose `CONTACT_LAST_UPDATED_TIMESTAMP` changed, encode
  and write `<uid>.vcf`.
- **B — folder → phone:** for each file whose mtime/size changed and is not owned by a
  still-present phone contact this cycle, decode and upsert.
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

**UID durability:** the UID is stored both in the vCard and as a hidden ContactsContract data row
(`ContactsRepository.UID_MIME`) placed on the *safest* raw contact of an aggregate
(`pickMarkerRawContactId`: our account > device-local > Google > generic > messaging apps last),
so it survives and so import-writes don't fight another app's sync adapter (Signal, WhatsApp, …).

**Deletion safety:** `SyncEngine` refuses to propagate deletions when a whole side reads empty or
more than ~half of tracked items would be wiped (min 5) — the usual cause is a transient glitch
(folder unmounted, contacts query returned nothing), not a real mass delete. It logs a "Safety
stop" to History instead.

**Scheduling:** `SyncScheduler` uses WorkManager — periodic (hourly default; interval options incl.
15-min floor and manual-only) + an expedited one-shot for "Sync now". `SyncWorker` runs the engine
as **ordinary background work — deliberately no foreground service** (the data-sync FGS path was
the source of on-device crashes and buys nothing for a short local sync). `BootReceiver`
reschedules after reboot/update.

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
