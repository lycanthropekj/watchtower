You are reviewing **Watchtower**, a small personal Android app (Kotlin, Jetpack Compose). It is not on the Play Store; it is sideloaded onto one phone. Review the code in this folder. Do not rewrite the app.

## What the app is for
The owner rides a two-wheeler in India with two SIMs in a **Samsung Galaxy S24 Ultra** (Snapdragon, One UI on Android 14 or later): **Airtel** and **Jio**. The app answers "which SIM works best right now, and is it 4G or 5G?"
- Airtel 5G is **NSA**: the phone reports an LTE anchor plus an NR leg.
- Jio 5G is mostly **SA**: when the phone is on NR it usually reports no LTE reading.
- The SIM that is not carrying data often reports only LTE.

## How it works
- **`Monitor.kt`**
  - Lists the active SIMs with `SubscriptionManager`.
  - Registers one `TelephonyCallback` per SIM through `TelephonyManager.createForSubscriptionId`: `SignalStrengthsListener` and `DisplayInfoListener`.
  - Parses `CellSignalStrengthLte` and `CellSignalStrengthNr` into RSRP, SINR and RSRQ.
  - Uses reference-counted `start()`/`stop()`, shared by the screen and the ride service.
  - Exposes `sims`, `best` (a steady leader) and `switchTo` (the advisor's verdict) as StateFlows.
  - `readNow()` gives a one-off reading for the background worker.
- **`Model.kt`**
  - `Score`: 0–100 per technology. It is 60% RSRP (−120 to −80 dBm) and 40% quality (SINR −5 to 20 dB, or RSRQ −20 to −8 dB as a fallback), plus 10 for 5G. A SIM's score is its best technology's score.
  - `Leader`: picks the best SIM with 5-point hysteresis, so the banner doesn't flicker.
  - `SwitchAdvisor`: flags the non-data SIM once it has led the data SIM by 15 or more points for 30 seconds.
  - `Background.decide/action`: averages 3 samples and alerts once per change.
- **`RideService.kt`** (ride mode)
  - A foreground service with type `specialUse` and a **silent** ongoing notification headed "Jio 4G works best now".
  - **Hard requirement: no pop-up, sound or vibration while ride mode is on**, because the owner is riding.
- **`Background.kt`** (outside ride mode)
  - A WorkManager periodic job (`CheckWorker`) runs about every 15 minutes. It takes 3 readings 10 seconds apart and posts a high-importance "Better network" alert once per change.
  - It must stay quiet while ride mode is running.
  - It uses `SharedPreferences` to remember which SIM it has already alerted about.
- **`MainActivity.kt`**: one Compose screen with SIM cards, the headline, a ride-mode button and the "Alerts when not riding" switch.
- **Privacy:** the app has **no INTERNET permission**, on purpose. Nothing should ever leave the phone.

## Build notes
- AGP 8.7.2, Kotlin 2.0.21, compileSdk/targetSdk 35, minSdk 31, JDK 17 target.
- It was built offline against a local Gradle cache. That is why the build file pins `guava:31.1-android`, `room-ktx:2.6.1` and `sqlite-framework:2.4.0`.
- There is no Gradle wrapper. If you can't build, review statically and say so.
- Unit tests are in `app/src/test`: 14 JVM tests covering scoring, hysteresis and alert logic.

## What to look for, in priority order
1. **Wrong answers on a real phone.**
   - Telephony API misuse.
   - Value ranges and "unavailable" sentinels in the parsing.
   - Samsung or Qualcomm quirks, such as positive RSRP or stale NR readings after dropping to LTE.
   - Whether `getSignalStrength()` from a background worker returns fresh or stale data.
   - Whether the per-subscription callbacks really report per SIM.
   - Data-SIM changes made while the app is running.
2. **Safety rule broken.** Any path that could make a sound, vibrate or pop up while ride mode is on, including races between the worker and the service starting. Note that `RideService.running` is an in-memory flag.
3. **Reliability.**
   - Android 14/15 foreground-service rules for `specialUse`.
   - Notification permission handling.
   - The service being killed and restarted (`START_STICKY` after process death).
   - WorkManager under Doze and Samsung's battery management.
   - The reference counting in `Monitor` across activity recreation and the service.
   - Threading: callbacks run on the main executor, `update` is synchronized, and the worker runs on a background dispatcher.
4. **Logic bugs** in `Score`, `Leader`, `SwitchAdvisor` and `Background`, and any tests that pass for the wrong reason.
5. **Battery cost** of ride mode and the background checks.
6. Anything that would add network access or leak data.

Out of scope: style, naming (the package is still `com.kj.signalduo` from an older name, which is intentional), UI polish and architecture rewrites.

## Output format
List findings ranked most severe first. For each one, give:
- **Severity:** bug, risk or nit.
- **Location:** `file:line`.
- **What goes wrong:** a concrete scenario, for example "Jio on SA, data on Airtel, screen off → …".
- **Fix:** the smallest change that fixes it.

Mark anything you can't confirm without a real device as **"needs device check"**, and say what to log to confirm it. If you find nothing serious, say so plainly. Don't pad the list.
