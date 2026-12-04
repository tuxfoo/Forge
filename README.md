# Forge

Heart-rate-based calorie tracking for group fitness classes (HIIT, circuits, spin, dance, yoga, pilates, ...) on a Pebble, with optional sync to Health Connect.

On the watch you pick a class, press start, and press stop when it ends. No rounds or reps to set up.

- `watch/`: Pebble watch app plus a background worker (C, SDK 4.x; built for Pebble Time 2 / emery and other platforms).
- `android/`: companion app (Kotlin + Compose). It talks to the watch through PebbleKit2, so it works with Gravel, Cobble and the Core app. It needs no Google Play services.
- `tools/`: desktop test harness (a fake phone for the Pebble emulator).

## Screenshots

Emulator screenshots with made-up data.

| Watch: class list | Watch: during a class |
|---|---|
| <img src="docs/screenshots/watch-classes.png" width="200" alt="Forge class list on the watch"> | <img src="docs/screenshots/watch-workout.png" width="200" alt="Forge workout screen with the large clock, elapsed time, heart rate and calories"> |

| Finished class | Past 7 days | History |
|---|---|---|
| <img src="docs/screenshots/phone-home.png" width="200" alt="A finished class compared with your usual HIIT class, with its intensity rating and Write to Health Connect"> | <img src="docs/screenshots/phone-week.png" width="200" alt="This week on the home screen: totals and each class from the past 7 days"> | <img src="docs/screenshots/phone-history.png" width="200" alt="History grouped by month with totals, filtered by class"> |

| Class details | Classes |
|---|---|
| <img src="docs/screenshots/phone-class-detail.png" width="200" alt="Compared to usual, the intensity rating and the heart-rate chart of a class"> | <img src="docs/screenshots/phone-classes.png" width="200" alt="The list of classes shown on the watch"> |

## Download

Get the latest **phone app** (`.apk`) and **watch app** (`.pbw`) from **[Releases](https://github.com/tuxfoo/Forge/releases)**.

- **Phone:** install the `.apk`. Forge isn't on Google Play.
- **Watch:** open the `.pbw` on your phone with your Pebble app (Gravel, Cobble or the Core app) to install it on the watch.

## Using it

**Watch**
1. Open Forge and pick a class.
2. During the class:
   - **SELECT** pauses or resumes.
   - **BACK** opens *Finish & save / Discard*.
   - The screen shows elapsed time, live HR, calories and the clock.
3. **Settings** (bottom of the class list) → *Workout screen*: press SELECT to switch between **Large clock** (the default: a big time of day at the top) and **Compact**, which is the same screen with a smaller clock.
4. **Waiting to sync:** while any finished class hasn't reached the phone yet, a row such as *2 waiting to sync* sits at the top of the class list. Open it to see those classes and use **Send now** to retry straight away instead of waiting for the next automatic retry. The row disappears once the phone has everything.
5. The watch holds heart rate for 2 unsent classes. If both are still waiting and you start another, it warns you first that starting would erase the heart rate of the oldest one (*Cancel* / *Start anyway*). Its times still reach the phone.
6. You can leave the Forge app mid-class: heart rate keeps recording in the background, and reopening Forge carries on.

**Phone**
- **Classes:** edit the list the watch shows. Add your gym's class names (e.g. "BodyPump") and pick a type for each.
- **Finished classes** (home screen): each new class from the watch, with an optional 1–10 intensity rating and *Write to Health Connect* / *Keep in Forge only*.
- **Compared to usual:** when a class was clearly different from your recent ones, Forge says so, e.g. *"You burned 116 kcal more than usual for 50 minutes of HIIT"* or *"Your heart rate averaged 16 bpm higher than usual for HIIT"*. Typical classes get no message. See [Compared to usual](#compared-to-usual).
- **Settings:** set sex and birth year (Health Connect doesn't store either) and fallback weight and height.
- **History:** the home screen shows every class from the past 7 days with that week's totals; *See all history* lists every class by month, with each month's classes, calories and active time, and chips to show one class (e.g. only Spin). Each class has its HR chart and calories. From a workout you can rate the intensity, *Write to Health Connect*, *Remove from Health Connect*, *Recalculate*, or delete it (which also removes it from Health Connect).
- **Editing a class** (pencil icon, on a Finished classes card or in History): change the name, type, date, start and end, e.g. if you forgot to stop it on the watch or picked the wrong class. Pauses inside the new times are kept, and time added outside the watch's recording counts as active. The watch's heart-rate log is never cut: heart rate outside the new times is just left out of the calories and Health Connect, so *Restore watch times* undoes the edit. Calories are recalculated, and a class already in Health Connect is updated there.

## Heart rate: recorded on the watch, uploaded complete

```
Background worker (runs for the whole class, app open or not)
  └─ HR every 5 s -> log in watch storage (1 byte per slot, 6 h per class, 2 classes buffered)

Watch app
  ├─ START / PAUSE / RESUME          -> persistent queue, retried until the phone acks
  ├─ every 30 s: newest part of log  -> phone (live calories only, best effort)
  └─ FINISH: worker flushes, gaps filled from the firmware's per-minute HR history,
             full log + FINISH queued -> phone; the log is deleted only once FINISH is acked
```

- Gravel only acks a message after Forge's phone app has accepted it, and Forge's app accepts only after saving to disk. If the phone isn't reachable, the watch keeps everything and retries with backoff (2 s up to 60 s). It uploads the next time Forge is open on the watch with the phone in range.
- Pebble data logging isn't used: Gravel (0.4.2) acks third-party data-log batches and then discards them.

## Health Connect

- **Reading is automatic.** On first launch Forge asks once for read access to weight, height, body fat, resting HR, BMR and VO2max. After that it reads them whenever it opens and before calculating a class. Reading only improves the calorie estimate.
- **Writing is always your choice.** Nothing is written in the background. Each new class from the watch appears under **Finished classes** on the home screen, where you can rate the intensity and tap **Write to Health Connect** or **Keep in Forge only**. You can also write any class later from History. The first write asks for write permission.
- **One save per class:** the exercise session (with pause segments), a heart-rate record built from the watch log, and active calories (plus total calories if enabled in Settings). Forge always writes its own HR with the session, because apps like Everfit only show HR that comes from the same app as the activity.
- Once a class has been written, re-rating or recalculating it **updates that same entry**. Records use `forge_*` client record ids, so this never creates duplicates.
- **Deleting a class in Forge also deletes what Forge wrote for it in Health Connect.** *Remove from Health Connect* in History removes it there but keeps it in Forge.

## Calories

The app integrates second by second over active (unpaused) time:

- **HR clearly elevated:** Keytel et al. 2005 HR equations (the VO2max variant if VO2max is known). The class type and intensity rating don't change this part; the heart rate already measures the effort.
- **HR low or missing:** MET values from the 2024 Adult Compendium of Physical Activities (codes are listed in `model/Models.kt`), scaled to your own resting metabolism.
  - Each type has light, moderate and vigorous values. For example yoga is hatha 2.3, vinyasa 2.7 and power 4.0; a spin class is 9.0.
  - Your optional 1–10 intensity rating (1 = very easy, 10 = all-out; Borg CR10) picks the level, using the ACSM bands: 2 or less = light, 4 = moderate, 7 or more = vigorous, linear in between.
  - Each class type has a usual intensity, highlighted on the rating picker. Unrated classes use it: HIIT 8, Spin 7, Strength / Circuit 6, Dance 6, Calisthenics 5, Other 5, Pilates 4, Yoga 3, Stretching 2.
- Between the two there's a 20 bpm linear blend. It starts at resting HR + 30, clamped to 80–105 bpm, or 90 bpm if resting HR is unknown.
- **Resting energy:** BMR from Health Connect, else Katch-McArdle (if body fat is known), else Mifflin-St Jeor. **Active = total − resting.**

**Intensity rating:** a class is saved at Finish without waiting for a rating. Rate it later in History; unrated classes show "Intensity: N/10 (usual)". Rating recalculates the calories. If the class is already in Health Connect, its entry is updated, including Health Connect's own perceived-exertion field.

**Accuracy:** these are standard published methods, not a lab measurement. HR equations were built from steady cardio and tend to overestimate strength work (muscle tension raises HR more than oxygen use), and MET values are population averages.

### Compared to usual

- **Baseline:** your last 10 classes with the same name (e.g. "BodyPump"), using the median so one odd class doesn't skew it. With fewer than 3 earlier ones, all classes of that type (e.g. Strength / Circuit) are used instead. With fewer than 3 of those, nothing is said.
- **Calories are compared per active minute**, so stopping a class early isn't "fewer calories than usual" just for being shorter. When the class was more than 10% shorter or longer than usual, the message names its length.
- **Typical** (no message): calories within ±10% and average heart rate within ±4 bpm of usual.
- Classes with under 80% heart-rate coverage (e.g. a strap problem) or under 10 minutes active are left out of the baseline and aren't compared.

## Building

```sh
# Watch app (pebble-tool: pip install pebble-tool; `pebble sdk install` needs uv + Node.js)
cd watch && pebble build            # -> watch/build/watch.pbw

# Android app (JDK 17+, Android SDK platform 37)
cd android && ./gradlew assembleDebug testDebugUnitTest
# -> android/app/build/outputs/apk/debug/app-debug.apk  (package dev.tuxfoo.forge.debug)
```

GitHub Actions builds both on every push (`.github/workflows/build.yml`). Pushing a tag starting with `v` (e.g. `v1.0.0`) publishes them as a release.

## Testing on the desktop

The watch side runs in the Pebble emulator (`emery` = Pebble Time 2). `tools/fake_phone.py` plays the phone, speaking the same protocol as the Android app.

```sh
export PATH=~/.local/share/pebble-tool-venv/bin:~/.local/share/node/bin:$PATH
PY=~/.local/share/pebble-tool-venv/bin/python
cd watch && pebble install --emulator emery && cd ..

$PY tools/fake_phone.py listen          # act as the phone; finished classes land in tools/out/<id>.json
pebble emu-heart-rate --emulator emery 140              # set HR (Time 2 / emery only)
pebble emu-button --emulator emery click select         # or use the emulator window

tools/scenario_background.sh            # scripted: leave the app mid-class, check HR kept recording
$PY tools/fake_phone.py offline-test    # scripted: phone unreachable for the class, upload later
$PY tools/fake_phone.py pending-test    # scripted: 2 classes offline, waiting list, full-storage warning, Send now
$PY tools/fake_phone.py pending-test --start-anyway   # same, but start the third class anyway
```

`offline-test` and `pending-test` stop the emulator's built-in JS runtime, because that runtime acks every message and would hide a "no phone" situation. Run any `pebble` emulator command afterwards to bring it back.

**What the desktop can't cover:** the Android app talking to the watch. That needs Gravel and a real Bluetooth watch. The phone's logic is covered by unit tests. Its UI and Health Connect writes can be tried in an Android emulator (Android 14+ images include Health Connect), which also keeps test data out of your real Health Connect.

## Status

- **Tested in the emulator:** watch UI (both layouts), background recording while the app is closed, full-log upload at finish, offline queueing with later upload, the waiting-to-sync list with Send now, and the full-storage warning.
- **Unit tested:** calories, pauses, editing times, HR slot decoding, wire format, saved-data format, moving HR logs out of older history files, and the compared-to-usual rules.
- **Tested in the Android emulator:** a year of made-up classes (340) upgraded from v1.0.0: history moved to the new format with a backup, History screen with month totals and class filters, compared-to-usual messages, rating and writing to Health Connect using the separate HR logs.
- **Partly tested on hardware:** Gravel ↔ Android app messaging works (START reaches the phone, *Open on watch* works).
- **Not yet tested on hardware:** a full class end to end after the data-loss fixes, Health Connect on a real device, and the background worker's battery cost on the Pebble Time 2.

## License

Forge (watch app, Android app and tools) is free software, licensed under the GNU General Public License v3.0 or later (`GPL-3.0-or-later`). See [LICENSE](LICENSE).
