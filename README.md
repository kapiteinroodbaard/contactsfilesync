# Contacts File Sync

An Android app that mirrors your phone contacts to a folder as one vCard file per contact,
so you can replicate that folder to other devices with [Syncthing](https://syncthing.net/)
and keep contacts in sync **both ways**.

- **One file per contact** — `<uid>.vcf` (vCard 4.0), photos embedded inline.
- **Bidirectional** — phone edits are written to files; file changes arriving via Syncthing
  are written back to the phone. Deletions propagate.
- **Efficient** — it never opens a file it doesn't have to. Change detection uses only the
  folder's directory metadata (modification time + size) and the phone's
  `CONTACT_LAST_UPDATED_TIMESTAMP`; files/contacts are read only when that cheap signal
  changed.
- **Background** — runs on a schedule (hourly by default, configurable) via WorkManager
  ordinary background work; restarts after reboot.
- **Safe by design** — deletions are the only irreversible action, so the engine refuses to
  propagate them when a whole side reads as empty or a suspiciously large fraction would be
  wiped (a transient glitch, not a real mass delete). It logs a "Safety stop" instead.
- **Handles merges & restores** — linking two contacts into one converges to a single file
  with the combined data; restoring a previously-deleted `.vcf` re-imports it.
- **Modern UI** — Jetpack Compose + Material 3 (Material You dynamic color).
- **Android 16+ only** (`minSdk = 36`).

## How identity and filenames work

Every contact gets a stable UUID, stored as the vCard `UID` and as a hidden data row on the
phone contact (so the link survives reinstalls). **The filename is always `<uid>.vcf` and
never changes** — even when the contact's content changes.

Why not put a content hash in the filename? Because you asked for Syncthing to own conflict
resolution: when two devices edit the same contact, both must write to the **same path** so
Syncthing detects the collision and produces `<uid>.sync-conflict-*.vcf`. A hash-in-name
scheme would make each edit a different path, so Syncthing would never see a conflict.

Because identity is the UID (never the name), contacts with identical or similar names are
handled correctly.

Detected `*.sync-conflict-*.vcf` files are surfaced in the app's **Conflicts** screen for you
to resolve ("keep phone version" / "use this file"); they're never imported silently.

## Building

This is a standard Gradle Android project. Easiest path:

1. Open the folder in **Android Studio** (a recent version supporting the Android 16 / API 36
   SDK). Let it sync — it will download the SDK, Gradle, and dependencies.
2. Run on an **Android 16 (API 36)** device or emulator.

From the command line (requires JDK 17 + Android SDK):

```bash
./gradlew assembleDebug          # build the APK
./gradlew testDebugUnitTest      # run JVM unit tests (vCard round-trip, hashing)
./gradlew installDebug           # install on a connected API 36 device/emulator
```

> **Note:** the binary `gradle/wrapper/gradle-wrapper.jar` is **not** included (it can't be
> generated as text). Android Studio recreates it automatically on first sync. To create it
> from a shell instead, run `gradle wrapper --gradle-version 8.13` once with a system Gradle,
> or copy the jar from any other Gradle 8.13 project.

## First run

The app walks you through onboarding:

1. Grant **Contacts** (read + write).
2. Allow **notifications** (used for occasional status/error alerts).
3. Pick the **sync folder** — choose the folder Syncthing will replicate (Storage Access
   Framework; no broad storage permission needed).
4. Optionally allow the app to **ignore battery optimizations** for reliable background sync.

Then tap **Finish setup** — the first sync runs immediately and hourly thereafter.

## Syncthing setup

1. Install Syncthing on this phone and your other devices.
2. Share the folder you picked in step 3 above between the devices.
3. Install this app on the other Android devices too (or point any vCard-aware tool at the
   files). Each device keeps its own local contacts in sync with the shared folder.

Tip: keep the folder used **only** for these contact files so Syncthing's conflict files stay
easy to spot.

## Settings

- **Sync frequency:** 15 min / 30 min / 1 h (default) / 2 h / 6 h / 12 h / daily / manual only.
  (15 minutes is WorkManager's minimum for periodic work.)
- **Include contact photos** (on by default).
- **Propagate deletions** (on by default) — turn off to never auto-delete a phone contact.
- **Change sync folder.**

## Architecture

```
ui/            Jetpack Compose screens (onboarding, home, settings, conflicts, history)
data/
  db/          Room: ContactMapping (last-synced state), SyncEvent, ConflictEntry
  prefs/       DataStore settings
  contacts/    ContactsContract read/write + UID markers + change detection
  files/       SAF folder I/O (metadata-only listing, atomic writes)
  vcard/       ez-vcard 4.0 encode/decode + stable content hashing
sync/          SyncEngine (the bidirectional algorithm), SyncWorker, SyncScheduler, BootReceiver
```

The `ContactMapping` table — not the phone and not the folder — is the arbiter of "what
changed since last time". A `lastContentHash` per contact breaks the export↔import feedback
loop so a change the app itself just made is not re-processed on the next cycle.

Dependency injection is a small hand-rolled `AppContainer` (not Hilt) — every dependency is
constructor-injected, so the sync logic stays unit-testable without an annotation processor.

## Verifying it works

Unit tests (JVM): `./gradlew testDebugUnitTest` covers vCard round-trip (names, phones with
custom labels, address, photo, birthday), content-hash stability, and that identical names
with different UIDs stay distinct.

Manual, on an API 36 device/emulator:

1. Finish onboarding, pick a folder → each contact appears as `<uid>.vcf`.
2. Edit a contact → same filename, updated content, no duplicate file.
3. Drop a hand-written `<uid>.vcf` into the folder, tap **Sync now** → the contact appears.
4. Delete a file → the contact is removed (and vice-versa) when *Propagate deletions* is on.
5. Create a `<uid>.sync-conflict-...vcf` → it shows in **Conflicts**; the phone contact is
   untouched until you choose.
6. Change the interval in **Settings** → periodic work reschedules.

End-to-end: install on two devices sharing a Syncthing folder and confirm add/edit/delete
propagate both ways, and that simultaneous edits produce a Syncthing conflict file rather
than silent data loss.

## Known limitations (v1)

- No per-account picker yet — all contacts are synced.
- Groups/labels and SIM contacts are not synced.
- When updating a phone-originated contact from a file, the app rewrites the RawContact that
  carries the UID marker (well-behaved for the common single-RawContact case).
- Syncthing conflict files are resolved manually, not auto-merged.
