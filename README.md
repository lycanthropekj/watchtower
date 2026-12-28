# Watchtower

An Android app for phones with two SIMs. It shows which SIM has the better signal right now, and whether that's on 4G or 5G.

It was made for rides, when you can't keep checking which network is working. Start ride mode, and your notification panel says something like "Jio 4G works best now".

## What it does

- **Compares both SIMs.** Each one gets a score from 0 to 100, with its 4G and 5G readings shown separately.
- **Scan now** takes three readings over about 22 seconds, averages them and says which SIM works best.
- **Ride mode** keeps the answer in your notification panel, with no pop-ups, sound or vibration.
- **Alerts when you're not riding.** It checks about every 15 minutes, and tells you once when your other SIM becomes clearly better than the one carrying your data.
- **Rests on Wi-Fi.** Ride mode and alerts pause while Wi-Fi works, and start again when it's off or has no internet.

## What it doesn't do

- **Switch SIMs for you.** Android doesn't let ordinary apps do that. Watchtower opens your phone's network settings instead.
- **Measure speed.** The score comes from signal strength and quality. A strong signal on a crowded tower can still be slow.
- **See everything.** Phones often measure only 4G on the SIM that isn't carrying data, so its 5G may be missing.

It was built for a Samsung Galaxy S24 Ultra with Airtel and Jio SIMs. Other phones and networks may behave differently.

## Privacy

The app has no internet permission, so it can't send your data anywhere. It asks for Phone access, to read each SIM's signal, and for Notifications, for ride mode and alerts.

## Build and install

There's no ready-made APK here, so you build it yourself. It was built with JDK 21, Gradle 8.10.2 and Android SDK 35. The repo has no Gradle wrapper, so install Gradle first.

```bash
git clone https://github.com/lycanthropekj/watchtower.git
cd watchtower
export ANDROID_HOME=/path/to/your/android-sdk
gradle :app:assembleDebug
```

Copy `app/build/outputs/apk/debug/app-debug.apk` to your phone and open it there. You need Android 12 or newer.

To run the tests (no phone needed): `gradle :app:testDebugUnitTest`

## How the score works

Signal strength counts for 60% and signal quality for 40%. 5G gets 10 extra points, because it usually carries more data at the same strength. The weights are a rule of thumb, not a standard.

| Reading | Scores nothing at | Scores full marks at |
|---|---|---|
| Strength (RSRP) | −120 dBm | −80 dBm |
| Quality (SINR) | −5 dB | 20 dB |
| Quality, if the phone gives no SINR (RSRQ) | −20 dB | −8 dB |

70 and above is good, 45 to 69 is OK, and anything lower is weak. The headline moves to the other SIM only when that one is 5 points ahead, so it doesn't flicker. An alert needs a lead of 15.
