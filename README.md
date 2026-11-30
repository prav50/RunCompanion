# Run Companion: MVP, heart rate (Phase 2), GPS (Phase 6), free run, FIT auto-save and library backup

A personal Android app for the Galaxy S24 that guides interval workouts with voice, beep and
vibration cues, so the phone can stay locked in a pouch. Built from the *Running Companion App —
Specification*.

## New in version 0.4: the 28 Nov changes and GPS (Phase 6)

**Changes from the test runs (28 Nov)**

- **Shorter cues**: segment name, length, then position, e.g. "Run, 4 minutes, 1 of 3". No
  "Repeat" or "Starting", and the workout name isn't read out. The start is just the first
  segment, e.g. "Walk, 5 minutes."
- **New countdown before each change**: no spoken "5 seconds". Instead, four short beeps at 5-4-3-2
  seconds left, then a slightly longer beep (about half a second) at 1, then the new segment's cue.
- **Three cue switches: Voice, Beeps and Vibration**, each on or off on its own. They're in
  Settings → Cues and on the Preview screen, and the choice is remembered. With all three off,
  Preview warns that the run will give no cues.
- **No automatic end**: when the last segment finishes you hear "Run complete" (two long buzzes),
  but the clock and recording carry on as one extra lap ("After workout") until you press **Stop**.
  The run and its FIT file are saved only then. *End* is now called *Stop*, here and on the
  lock screen.
- **Free run** at the top of the workout list: press Start and just run, with no segments. It records
  time, heart rate and distance until Stop, and shows in History as "Free run".

**GPS (Phase 6)**

- **Distance, pace and route**, recorded every second from the phone's GPS (no Google services
  needed). The workout screen shows distance and current pace (smoothed over 30 s); the summary
  shows distance, average pace, each segment's distance and pace, and the route's shape. The FIT
  file carries position, distance and speed, so Strava and Garmin Connect show the route on a map.
- **GPS switch** in Settings → GPS and on Preview. Preview starts the GPS early and shows whether
  it's ready ("GPS ready (±4 m)"). If there's no fix when you start, you hear "Waiting for GPS",
  then "GPS found" when there is.
- **Distance segments**: in the editor, set a segment to *Ends after: Distance (GPS)*, e.g. 400 m.
  The cue says "Run, 400 metres, 2 of 6", and the screen counts down the metres left.
- **Pace targets**: in the editor, *Target ▾ → Pace range*, e.g. 4:30 to 5:00 min/km. After 30 s
  in the segment, if your pace stays outside the range for 20 s you hear "Pace 5 42, too slow"
  (at most every 90 s). You can turn these off in Settings → GPS.
- **Kilometre readout** (off by default; Settings → GPS, or *Km readout* on Preview): at each
  kilometre, e.g. "2 kay. 152. Run, 3 minutes left, 2 of 6." In a free run: "2 kay. 152." Tick what
  it says and put it in order in Settings: distance, heart rate, current segment, pace for the last
  kilometre, average heart rate for the last kilometre, total time. It waits rather than clash with a
  countdown or a segment change, and follows the Voice switch.
- **Periodic status** (if on) now includes distance: "20 minutes, 3.4 kilometres, 28 minutes to go,
  heart rate 152."
- **Test mode** has no real GPS, so it simulates running at 6:00/km. That lets you check distance
  segments and the kilometre readout at 10× or 30×.

**After installing 0.4**, allow **Location** when asked (choose *Precise* and *While using the app*).
If you said no, Settings → GPS has an *Allow location* button.

## What's in this build

- **Workout library** with the six starter workouts (6/2 × 6, 6/1 × 6, 6/1 × 7, 8/1 × 7, 10/1 × 3,
  35 min continuous). You can create, edit, duplicate, delete and reorder workouts, and import or
  export the library as one JSON file (⋯ menu on the Workouts screen).
- **Guided workouts** that keep running with the screen off and the phone locked. They include a
  3-2-1 start, a voice cue and a distinct vibration at every change, countdown beeps before each
  change, and optional halfway and periodic status calls.
- **Controls**: pause, resume, skip and stop, from the app or from the lock-screen notification. The
  active screen has a touch lock: press and hold for 1.5 s to unlock.
- **Crash recovery**: the workout state is saved every few seconds. If Android kills the app, the
  workout carries on where it was.
- **Recording**: start and finish times, one lap per segment, and a sample every second with heart
  rate and GPS position.
- **History and run summaries**, with **FIT export** (save or share) for uploading to Strava by hand.
- **Test cues** screen to try every voice line and vibration pattern before a run.
- **Test mode** (Settings → Developer): plays workouts at 10× or 30× speed. Test runs are marked
  as tests.

## New in version 0.3: heart rate (Phase 2)

- **Polar H10 (or any Bluetooth heart-rate strap).** Choose it once in Settings → Heart rate. The
  app connects at the start of each workout (and on the workout preview, so it's ready), and
  reconnects by itself after a dropout.
- **Live heart rate** in big type on the workout screen, coloured by zone, with the segment's target
  zone if it has one. The preview shows whether the strap is connected before you press Start.
- **Recorded every second**, with average and max heart rate for the run and each segment on the
  summary. The FIT file includes it, so Strava and Garmin Connect show it too.
- **Zones** from your max heart rate (Garmin's 50/60/70/80/90 % split) or your own five numbers,
  e.g. copied from the Fenix 6.
- **Target zones per segment**: in the workout editor, tap ♥ on a segment and choose a zone. The
  segment cue then ends with "Zone 2", and if you stay outside the zone you hear e.g. "Heart rate
  168, above zone 3. Ease off." It waits a minute into each segment, needs 20 s out of zone, and
  repeats at most every 90 s. You can turn these warnings off in Settings.
- **Spoken alerts** when the strap drops out for 10 s ("Heart rate strap disconnected") and when it
  comes back. Periodic status calls (if on) include heart rate.
- **Strap battery** shows in Settings and on the strap screen.
- **Version number** at the bottom of Settings.

## Set up the heart-rate strap (one-off, 2 minutes)

1. Put the strap on, with the electrodes wet, so it wakes up.
2. In the app: ⋯ → Settings → Heart rate → **Set up strap…**. Allow **Nearby devices** when asked.
3. Tap your strap (e.g. *Polar H10 1A2B3C4D*) in the list. Within a few seconds the screen shows
   "♥ 72 bpm".
4. Back in Settings, enter your **max heart rate**, or choose **My own zones** and type the lowest
   bpm of zones 1 to 5 from the Fenix 6 (Garmin Connect → Settings → User settings → Heart rate
   zones), e.g. `120, 135, 150, 165, 178`.

The strap doesn't need pairing in the phone's Bluetooth settings. It can only hold a couple of
connections at once, so if it won't connect, check nothing else (an old app, a gym machine) is
connected to it.

## New in version 0.2

- **A FIT file is saved after every run** (test runs excepted), in *Downloads › Run Companion* on
  the phone, or another folder you choose in Settings → FIT files. Upload it to Strava or Garmin
  Connect by hand (below). The run summary shows the file's name.
- **Automatic library backup.** Settings → Library backup → *Choose backup file…* (pick a Google
  Drive folder). After every change to the library the whole library is saved there as
  `run-companion-workouts.json`, in the same format as the export. Settings shows when it last
  saved, and the Workouts screen warns if a save fails. On a fresh install the app offers to restore
  from that file.
- Your existing workouts and run history are kept when you install this update.

## Uploading runs to Strava or Garmin Connect

Automatic upload to Strava needs a paid Strava subscription (Strava's API rules from June 2026), so
runs go up by hand. It takes under a minute.

**Strava**
1. Get the FIT file onto the computer: in the run summary tap **Share FIT file…** and send it to
   Google Drive, email or Quick Share. Or copy it from *Downloads › Run Companion* on the phone.
2. On strava.com, click **＋** (top right) → **Upload activity** → **File**, and choose the FIT file.
3. Check the title (the app's file name includes the workout name) and save.

Strava's upload page is meant for a computer. On the phone it may only work in the browser with
*Desktop site* turned on.

**Garmin Connect** (if your Garmin account is linked to Strava, the run then goes on to Strava too)
1. Get the FIT file onto the computer, as above.
2. On connect.garmin.com, click **＋** or the cloud icon (top right) → **Import Data**, then drop
   the FIT file in and click **Import Data**.
3. If Garmin is linked to Strava, the run appears on Strava a few minutes later. Don't also upload
   it to Strava directly, or you'll get a duplicate.

## Connect Strava (only if you subscribe to Strava)

The app's automatic Strava upload is built in but switched off, because Strava's API now needs a
paid subscription. If you ever subscribe, this turns it on:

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

## Phase 2 test checklist (spec §11)

- [ ] Wear the strap, open a workout preview: it says "♥ … bpm".
- [ ] Give one run segment a target zone in the editor. In test mode at 10×, check the segment cue
      ends with "Zone …" and that you hear an above/below warning when out of zone.
- [ ] Mid-run, unclip the strap: after about 10 s you hear "Heart rate strap disconnected". Clip it
      back on: "Heart rate strap connected", and the readout comes back.
- [ ] After the run, the summary shows average and max heart rate, and each segment shows its own.
- [ ] Upload the FIT file: Strava or Garmin Connect shows the heart-rate graph.

## Version 0.4 test checklist (28 Nov changes and GPS)

At home, in test mode (Settings → Developer → 10×):
- [ ] Run "10/1 × 3": every cue is brief ("Run, 10 minutes, 1 of 3"), each change has five beeps
      (the last one longer) and no spoken "5 seconds".
- [ ] At the end you hear "Run complete" but the screen says RUN COMPLETE and keeps counting. Press
      Stop: the summary has an extra "After workout" lap and the run shows as completed.
- [ ] On Preview, turn Voice off: only beeps and buzzes. Turn all three off: Preview warns you.
- [ ] Start a **Free run**, let it go a minute (shows distance at 10×), press Stop: History shows
      "Free run".
- [ ] Make a workout with a 400 m segment and a pace target: the screen counts down metres, and the
      segment ends on its own.

Outside, test mode off:
- [ ] Open Preview and wait for "GPS ready". Do a free run or a workout with the phone locked in the
      pouch: distance and pace look right when you check afterwards.
- [ ] Turn on the kilometre readout and check you hear it at each kilometre.
- [ ] Spec check: distance within about 2% of a watch on the same route (no Fenix now, so a known
      route or a parkrun course will do).
- [ ] Upload the FIT file to Strava: the route shows on the map, with distance and pace.

## FIT file check

- [ ] Do a short real run (test mode off). The summary shows the FIT file's name, and the file is in
      *Downloads › Run Companion* (My Files → Downloads).
- [ ] Upload it to Strava or Garmin Connect as above, and check one lap per segment.

## Library backup check

- [ ] Settings → Library backup → *Choose backup file…* → pick a Drive folder → Save.
- [ ] Edit a workout, wait a few seconds, and check *Last saved* has updated.
- [ ] Open the file in Google Drive on the Mac: it's the same format as the export.

## Project layout

```
app/src/main/java/app/runcompanion/
  core/      Pure Kotlin, no Android: model, JSON, workout file format, planner,
             spoken phrases, the workout engine ("brain"), FIT encoder,
             GPS maths (distance, pace, kilometre marks, pace alerts)
  data/      Room database (workouts, runs, laps, samples), repository, settings,
             automatic library backup
  sync/      Strava: sign-in, token refresh, FIT upload (WorkManager job that
             waits for a connection and retries)
  service/   Foreground workout service, voice/beep/vibration player,
             lock-screen notification, crash-recovery store, heart-rate strap, GPS
  ui/        Compose screens: library, editor, preview, active workout,
             summary, history, settings, test cues
app/src/test/  Unit tests for the core (engine timing, pause/skip/stop, free run,
               distance segments, crash recovery, file format, phrases, GPS
               distance and pace, kilometre readout, FIT file with GPS)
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
- **The route on the summary is a line, not a map**, so it works offline and needs no map
  library or API key. Strava and Garmin Connect show it on a proper map.
- **Distance segments have no countdown beeps**, since the time left depends on your speed. The
  screen counts down the metres instead.
- **GPS filtering**: readings less accurate than 20 m are ignored, as are jumps faster than 36 km/h.
  Distance only moves on once you've gone 4 m, so GPS wander while standing still doesn't add up.
  Ground covered while paused isn't counted.
- **If Android restarts the app mid-run from the background**, it may not allow GPS again until you
  open the app. The run carries on, and distance resumes once GPS is back.
- **Kilometre readout order** is set with ↑/↓ buttons rather than dragging.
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
- `endsBy` is `time` (the default) or `distance`.
- `value` is "m:ss" or "h:mm:ss" for time, or metres for distance (e.g. `400`, or `"1.5 km"`).
- `target` is optional: `{ "hrZone": 3 }` or `{ "pace": "4:30-5:00" }` (min:sec per km).
- `cue` is optional custom text, spoken instead of the default cue.
