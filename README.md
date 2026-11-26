# Run Companion: Phase 1 (MVP) + Phase 5 (Strava sync) + library backup

A personal Android app for the Galaxy S24 that guides time-based interval workouts with voice and
vibration cues, so the phone can stay locked in a pouch. Built from the *Running Companion App —
Specification* (Phase 1).

## What's in this build

- **Workout library** with the six starter workouts (6/2 × 6, 6/1 × 6, 6/1 × 7, 8/1 × 7, 10/1 × 3,
  35 min continuous). You can create, edit, duplicate, delete and reorder workouts, and import or
  export the library as one JSON file (⋯ menu on the Workouts screen).
- **Guided workouts** that keep running with the screen off and the phone locked. They include a
  spoken 3-2-1 start, a voice cue and a distinct vibration at every change, a "5 seconds" warning
  with 3-2-1 beeps, and optional halfway and periodic status calls.
- **Controls**: pause, resume, skip and end, from the app or from the lock-screen notification. The
  active screen has a touch lock: press and hold for 1.5 s to unlock.
- **Crash recovery**: the workout state is saved every few seconds. If Android kills the app, the
  workout carries on where it was.
- **Recording**: start and finish times, one lap per segment, and a sample every second. The
  heart-rate and GPS fields are already there, empty until Phases 2 and 6.
- **History and run summaries**, with **FIT export** (save or share) for uploading to Strava by hand.
- **Test cues** screen to try every voice line and vibration pattern before a run.
- **Test mode** (Settings → Developer): plays workouts at 10× or 30× speed. Test runs are marked
  as tests.

## New in version 0.2

- **Automatic Strava upload (Phase 5).** Connect once in Settings. Every finished run then uploads
  as a FIT file (activity type Run, one lap per segment, workout name as the title, the plan in the
  description). If there's no connection it waits and goes later, retrying by itself. Each run
  shows its status on the summary (waiting / uploaded / failed) and in History. Test runs are never
  uploaded. Runs recorded before you connected get an **Upload to Strava** button instead.
- **Automatic library backup.** Settings → Library backup → *Choose backup file…* (pick a Google
  Drive folder). After every change to the library the whole library is saved there as
  `run-companion-workouts.json`, in the same format as the export. Settings shows when it last
  saved, and the Workouts screen warns if a save fails. On a fresh install the app offers to restore
  from that file.
- Your existing workouts and run history are kept when you install this update.

## Connect Strava (one-off, about 10 minutes)

The app talks to Strava through your own free Strava API app, so the keys stay on your Mac and
your phone.

1. On the Mac, go to <https://www.strava.com/settings/api> and create an app:
   - **Application name:** Run Companion (anything is fine)
   - **Category:** Training
   - **Website:** `http://localhost`
   - **Authorization Callback Domain:** `localhost`
   - Upload any small image as the icon if it asks for one.
2. On that page, copy the **Client ID** and **Client Secret**.
3. In Android Studio, open `local.properties` (in the project's top folder, next to `README.md`)
   and add these two lines at the end, with your values:
   ```
   strava.clientId=12345
   strava.clientSecret=abcdef0123456789abcdef0123456789abcdef01
   ```
   This file stays on the Mac: it's never shared or uploaded. Treat the secret like a password.
4. Press **Run ▶** to reinstall the app on the phone.
5. On the phone: **⋯ → Settings → Strava → Connect with Strava**. Sign in, leave **"Upload your
   activities"** ticked, and tap **Authorize**. You come back to the app, and Settings shows
   "Connected as …".

If Settings still says *Not set up yet*, the keys didn't make it into the build: check the two
lines in `local.properties`, then use *Build → Clean Project* and Run ▶ again.

## Install it on the S24 (one-off set-up, about 15 minutes)

1. **Unzip** this folder into `~/AndroidStudioProjects/RunCompanion`.
2. **Open it in Android Studio**: *File → Open…* and pick the `RunCompanion` folder. Wait for
   "Gradle sync" to finish. The first sync downloads a lot and can take 5–10 minutes.
   - If it asks to install **Android SDK Platform 36**, accept.
   - If it suggests updating the Android Gradle Plugin or Kotlin, accept as well.
3. **Turn on Developer options on the phone**: *Settings → About phone → Software information*,
   then tap **Build number** 7 times.
4. **Turn on USB debugging**: *Settings → Developer options → USB debugging*. Plug the phone into
   the Mac and tap **Allow** on the phone.
5. In Android Studio, pick **Galaxy S24** in the device menu at the top, then press the green
   **Run ▶** button. The app installs and opens.

Updates go the same way: open the project and press Run ▶.

## First run on the phone

1. Allow **notifications** and **physical activity** when asked. The notification shows the
   workout on the lock screen.
2. Tap **Fix** on the battery warning and allow the app to run in the background.
3. Also add it to Never sleeping apps: *Settings → Battery → Background usage limits → Never
   sleeping apps → +* → Run Companion. Without this, One UI may stop it mid-run.
4. Open **⋯ → Test cues**. Check the voice and try each buzz with the phone in the pouch.
5. *Optional:* if the Australian voice sounds wrong, install it in *Settings → General
   management → Text-to-speech*.

## Phase 1 test checklist (spec §11)

- [ ] Turn on test mode at 30× and run "10/1 × 3" end to end. It takes about 75 seconds, and every
      cue should fire.
- [ ] Turn test mode off. Do a 30-minute interval run with the phone locked in the pouch.
- [ ] Every cue is on time and felt through the pouch.
- [ ] The run appears in History, and the summary times are correct.
- [ ] Use **Save FIT file…**, then upload it on strava.com (*＋ → Upload activity → File*).

## Phase 5 test checklist (spec §11)

- [ ] Connect Strava in Settings.
- [ ] Turn test mode on and run a workout: the summary says it will never be uploaded.
- [ ] Turn test mode off. Do a short real run (or start one and end it after a segment) and check it
      appears on Strava with the workout name and one lap per segment.
- [ ] Put the phone in flight mode, record a run, and check the summary says *Waiting to upload*.
      Turn flight mode off: the run should reach Strava within a few minutes.
- [ ] Open an older run (recorded before connecting) and tap **Upload to Strava**. If you'd already
      uploaded it by hand, it shows *Already on Strava* instead of making a duplicate.

## Library backup check

- [ ] Settings → Library backup → *Choose backup file…* → pick a Drive folder → Save.
- [ ] Edit a workout, wait a few seconds, and check *Last saved* has updated.
- [ ] Open the file in Google Drive on the Mac: it's the same format as the export.

## Project layout

```
app/src/main/java/app/runcompanion/
  core/      Pure Kotlin, no Android: model, JSON, workout file format, planner,
             spoken phrases, the workout engine ("brain"), FIT encoder
  data/      Room database (workouts, runs, laps, samples), repository, settings,
             automatic library backup
  sync/      Strava: sign-in, token refresh, FIT upload (WorkManager job that
             waits for a connection and retries)
  service/   Foreground workout service, voice/beep/vibration player,
             lock-screen notification, crash-recovery store
  ui/        Compose screens: library, editor, preview, active workout,
             summary, history, settings, test cues
app/src/test/  Unit tests for the core (engine timing, pause/skip/end,
               crash recovery, file format, phrases, FIT file)
```

The engine emits events (segment started, countdown, lap completed, finished…). Voice, vibration,
the notification, the recorder and the screen all just listen to them, so later phases plug in
without changing the engine.

## Notes and deviations from the spec

- **FIT export uses a small built-in encoder** rather than Garmin's FIT SDK, which keeps the build
  free of an extra dependency. Its output was checked with an independent FIT decoder (CRC valid,
  laps and session correct).
- **Pause events aren't written to the FIT file yet.** Paused time shows as a gap in the records.
  The moving time in the session is correct.
- **At 30× test speed**, a voice line can be cut short by the next change, because a 1-minute walk
  lasts 2 seconds. Use 10× to hear every line in full.

## Workout file format

```json
{ "workouts": [
  { "name": "5K plan — 3 × 10/1", "notes": "optional", "steps": [
    { "type": "warmup", "endsBy": "time", "value": "10:00" },
    { "repeat": 3, "steps": [
      { "type": "run", "endsBy": "time", "value": "10:00" },
      { "type": "recover", "label": "Walk", "endsBy": "time", "value": "1:00" } ] },
    { "type": "cooldown", "endsBy": "time", "value": "5:00" } ] } ] }
```

- `type` is one of warmup, run, recover, cooldown or rest.
- `label` is the spoken name (for example "Walk").
- `value` is "m:ss" or "h:mm:ss".
- `cue` is optional custom text, spoken instead of the default cue.
