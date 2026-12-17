<p align="center">
  <img src="docs/store/feature-1024x500.png" alt="Hejje Guruthu" width="100%">
</p>

# Hejje Guruthu (ಹೆಜ್ಜೆ ಗುರುತು)

**Every drive, recorded on its own.** Get in the car and Hejje starts recording. Get out and the trip is saved: route, distance, time, speed and where you parked. You never have to open it.

*Hejje Guruthu* means "footprints" in Kannada.

<p align="center">
  <img src="docs/store/phone-2.png" alt="Trips" width="30%">
  <img src="docs/store/phone-1.png" alt="Live cluster while driving" width="30%">
  <img src="docs/store/phone-3.png" alt="Trip details" width="30%">
</p>

## What it does

**Records by itself**
- Starts when your phone connects to a vehicle's Bluetooth and stops when it disconnects, or after standing still for a while (15 minutes by default, set per vehicle).
- Works with the phone in your pocket and the app closed.
- Prefer to tap? Use the Start button or the "Record drive" Quick Settings tile.

**Cars, motorbikes, scooters and bicycles**
- A Garage in Settings: add any number of vehicles, each with its own Bluetooth devices (car audio, a helmet headset), how its drives start and end, and its braking sensitivity.
- Each trip shows its vehicle; change it, or mark that you were a passenger, from the trip page or while recording.
- On two-wheelers the figures that can only be estimated say so: lean in turns and braking force are marked ≈, and a bicycle counts only hard braking.

**Feels like a dashboard**
- A calm drive card while you drive: one big speed figure, distance and time, and one line for what matters now (next stop, or an engine warning only when something is wrong).
- Speed comes from GPS plus the phone's motion sensors, so it reacts fast and reads zero when you've stopped.

**Every trip, in detail**
- A map of the route, coloured by speed.
- A timeline of the drive: start, stops along the way, finish.
- Speed, elevation and hard acceleration/braking charts, linked to the map: tap or drag any of them to see where you were.
- Average, cruising (the speed you held longest) and top speed.
- Tags (Commute, Errand, Road trip, Work, or your own) and notes.
- Trip search (full screen, with date, distance and tag filters, recent searches and frequent places): places (start, end and on the way), notes, tags, dates ("12 oct", "last week", "saturdays") and distances ("over 50 km"), typos allowed, best match first. Press Search on the keyboard to find the place on the map and list trips that went near it, with adjustable distance.
- A picture of the trip to share, or a full A4 PDF report, with private places hidden.

**Insights**
- Pick a week, month, year or all time and step back through earlier ones; every section follows it.
- Overview with a comparison to last period, highlights, a driving calendar, when, how and where you drive.
- **Segments:** pick two points on a road (from a trip or from Insights), see this drive's stats and compare every drive between them. Save the ones you drive often.

**Stop reminders**
- Name a stop after you park: food, coffee, or whatever you like.
- On later drives Hejje tells you when one is coming up, by notification, voice or not at all.

**Parked car**
- Shows where you left the car and how long ago.

**Car data from an OBD adapter (optional)**
- Plug a Bluetooth OBD-II adapter (ELM327, Classic or BLE) into the car and turn it on in Settings. Off by default; while off, nothing about it shows.
- Hejje checks the adapter step by step before using it: connection, adapter, the car's protocol (found automatically), engine data, and a ten-second test.
- Set up one adapter or several. Each car in the Garage picks its adapter (two cars can share one you move between them) and keeps its own fuel, engine size, cylinders, highest RPM, fuel colours and learned speed correction.
- When the car's Bluetooth connects, Hejje finds that car's adapter and connects; if it drops, the drive carries on with GPS and it reconnects. Bikes never connect to one.
- The car's wheel speed leads the speed and distance (corrected against GPS), so stops and starts are seen at once and tunnels keep counting.
- Live engine speed, coolant and fuel use; per trip: fuel used and economy (estimates), idling, RPM, warm-up, battery and the check-engine state.
- Read-only: Hejje never clears fault codes or changes anything in the car.

**Android Auto**
- A compass with the road you've driven, and your speed and driving time under it, updated live.
- Trip distance, average speed, elevation and top speed beside it.

**Replay video**
- Turn any trip into a short vertical video, made on your phone: a close, 3D view of your route over real hills, fields, lakes and towns, with the real sky of that hour (night, sunrise, sunset) and the real weather.
- One continuous shot from just behind the arrow, like a navigation view: calm through each highlight, dawn or dusk (the camera looks up at the sky) and the start of rain, never more than twice that pace in between. On long trips the camera rises gently between highlights and comes back down for each. A short hop takes about 20 seconds, a long road trip up to a minute.
- The road you're on is painted on the road when it changes (its number, like NH 48, when it has one), and the nearest village or town is named as you pass; a drive inside a city names only the roads.
- Replay the whole trip or just a part: drag two markers on the route or pick a suggested stretch.
- Switch apps while it's being made and it carries on in a small floating window, then saves itself to your gallery. Private places are cut out, as in share cards.

**Home-screen widget**
- The Trips tab's week card on your home screen: this week's distance, where you parked, and **Start drive**. While recording it turns dark with the drive's distance and time and **Stop drive**. Smaller sizes keep the figure and a round button.

<p align="center">
  <img src="docs/store/phone-4.png" alt="Trip timeline" width="30%">
  <img src="docs/store/phone-5.png" alt="Insights" width="30%">
  <img src="docs/store/phone-6.png" alt="Dark theme" width="30%">
</p>

<p align="center">
  <img src="docs/store/auto-cluster.png" alt="Android Auto: compass, speed, driving time and trip figures" width="80%">
</p>

## Private by design

- No account, no ads, no tracking. Your trips stay on your phone.
- **Private places:** add Home, Work and more. Routes near them are always hidden on shared pictures and GPX files, and can be hidden in the app too.
- The only things that leave the phone: map tiles, and (if "Look up place names" is on) start, end and on-the-way points sent to OpenStreetMap to find their names, and the text of a map search.
- Export everything to one file, import a backup or GPX, or delete it all from Settings.
- Automatic backups, if you want them: to a folder on the phone (daily, weekly or by hand) and to a private GitHub repository of yours (after each trip, daily, weekly or by hand). Both keep each trip's vehicle.

Full details: [Privacy policy](PRIVACY.md).

## Get it

- **Google Play:** coming soon.
- **Now:** download the APK from [Releases](https://github.com/usr-canis/hejje/releases).

Needs Android 8.0 or newer with Google Play services. During setup, allow location ("Allow all the time") and Bluetooth so drives can start on their own.

Works in kilometres or miles, light or dark.

## Build it

Kotlin and Jetpack Compose. With JDK 21 and the Android SDK installed:

```sh
./gradlew assembleDebug        # debug APK
./gradlew testDebugUnitTest    # tests, including the screenshots in app/build/screens
```

### One-time setup: Play Store upload

The release workflow sends each release's bundle (`.aab`) to the Play Store's **internal testing** track. Test releases with a label (`1.3.0-auto`) stay on GitHub only. Until this is set up the upload step is skipped with a warning; the GitHub release still works.

1. In [Google Cloud Console](https://console.cloud.google.com/), create a service account and download a JSON key for it.
2. In [Play Console](https://play.google.com/console/) → **Users and permissions**, invite the service account's email and give it **Release to testing tracks** for Hejje Guruthu.
3. In the GitHub repository → **Settings → Secrets and variables → Actions**, add a secret named `PLAY_SERVICE_ACCOUNT_JSON` with the whole JSON key as its value.

The next release (for example "Run workflow" with `1.14.0`) then appears in internal testing.

The wordmark ಹೆಜ್ಜೆ uses the Mallige font (GPL v2, see [`third_party/mallige`](third_party/mallige)).
