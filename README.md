<p align="center">
  <img src="docs/store/feature-1024x500.png" alt="Hejje Guruthu" width="100%">
</p>

# Hejje Guruthu (ಹೆಜ್ಜೆ ಗುರುತು)

**Every drive, recorded on its own.** Get in the car and Hejje starts recording. Get out and the trip is saved: route, distance, time, speed and where you parked. You never have to open the app.

*Hejje Guruthu* means "footprints" in Kannada. Free, no account, no ads, and your trips stay on your phone.

<p align="center">
  <img src="docs/store/phone-1.png" alt="Drive card while recording" width="24%">
  <img src="docs/store/phone-2.png" alt="Trips" width="24%">
  <img src="docs/store/phone-3.png" alt="Trip details" width="24%">
  <img src="docs/store/phone-5.png" alt="Insights" width="24%">
</p>

## Highlights

| | |
|---|---|
| **Records by itself** | Starts when the phone connects to a vehicle's Bluetooth; ends when it disconnects or after standing still (15 min by default). Pocket or mount, app closed. |
| **Any vehicle** | A Garage for cars, motorbikes, scooters and bicycles, each with its own Bluetooth devices and settings. Mark a trip as passenger. |
| **Honest figures** | Anything that can only be estimated is marked ≈, and figures that don't fit the vehicle are flagged instead of shown as fact. |
| **Every trip in detail** | Route map coloured by speed, a timeline of stops, linked speed, elevation and braking charts, cruising and top speed. |
| **Insights** | Week, month, year or all time: totals, highlights, a driving calendar, speed, idle and RPM bands, and Segments you drive often. |
| **Car data (optional)** | A Bluetooth OBD-II adapter adds engine speed, coolant, fuel use and economy. Read-only. |
| **Share** | A picture of the trip, a PDF report, or a replay video of the route in 3D, with private places cut out. |

## What it does

### Recording
- Starts on a vehicle's Bluetooth (car audio, a helmet headset), or by hand from the app, the home-screen widget or the "Record drive" Quick Settings tile.
- Ends on Bluetooth disconnect or after standing still; each vehicle sets which.
- Started by hand with no vehicle's Bluetooth connected? The trip stays "Vehicle not set" and you're asked which it was. Nothing is guessed.
- Optional **Start by motion** for vehicles without Bluetooth: the phone notices you've set off (or left the parking spot) and starts recording. The part before it noticed isn't recorded, and the trip page says so, with a dashed line from where you probably started; it's never added to the figures.
- If Android blocks a start in the background, a notification lets you start with one tap, and missed connections are caught up when the app next runs.
- A calm drive card while you drive: one big speed figure, distance and time, and one line for what matters now (the next stop, or an engine warning only when something is wrong).
- Speed comes from GPS plus the phone's motion sensors, so it reacts quickly and reads zero when you stop.

### Vehicles
- Add any number of cars, motorbikes, scooters and bicycles in **Settings → Garage**.
- Each trip shows its vehicle with an icon; change it, or mark yourself as passenger, from the trip page or while recording.
- On two-wheelers, lean in turns and braking force are worked out from GPS and marked ≈. A bicycle counts only hard braking and uses its own speed bands.
- Passenger trips leave out driving style and engine figures and stay out of Insights by default.

### Trips
- Map of the route coloured by speed, a timeline (start, stops of 15 minutes or more, finish) and a fluidity score.
- Speed, elevation and hard acceleration/braking charts linked to the map: tap or drag any chart to see where you were. Tap a braking point to see how hard it was, in g.
- Total and moving time, average, cruising (the speed you held longest) and top speed, idle time, speed and RPM bands.
- Tags (Commute, Errand, Road trip, Work, or your own) and notes.
- **Search:** places (start, end and on the way), notes, tags, dates ("12 oct", "last week") and distances ("over 50 km"), typos allowed, best match first. Press Search on the keyboard to find a place on the map and list the trips that went near it.

### Insights and segments
- Pick a period and step back through earlier ones; every section follows it. Filter by vehicle.
- Overview compared with the last period, highlights, a calendar, and when, how and where you drive.
- **Segments:** pick two points on a road to see that stretch's stats and compare every drive through it. Hejje also suggests stretches you've driven three or more times.

### Car data from an OBD adapter (optional)
- Works with Bluetooth OBD-II adapters (ELM327, Classic or BLE). Off by default; while off, nothing about it shows.
- Each adapter is checked step by step before use. Add one or several; each car, motorbike or scooter picks its adapter (two vehicles can share one) and keeps its own fuel type, engine size, cylinders, highest RPM and fuel colours.
- Drives started by hand look for your saved adapters (3 tries each); the one that answers sets the vehicle. None answering: the drive is recorded without OBD.
- The car's wheel speed leads speed and distance, corrected against GPS. If the adapter drops, the drive carries on with GPS.
- Per trip: fuel used and economy (estimates), idling, RPM, warm-up, battery and the check-engine state. Time by RPM is split into fifths of each vehicle's highest RPM.
- **The engine** rests at the end of OBD trip pages and of Insights: scroll past everything to meet it. It shows its moods along the drive (tap one to see where) and says a few calm, true lines from the readings. It never appears for drives without the adapter, and never on the car screen.
- Read-only: Hejje never clears fault codes or changes anything in the car.

### Extras
- **Replay video:** a short vertical video of any trip or part of one, made on the phone: a 3D view over real terrain with the real sky and weather of that hour, road and town names along the way.
- **Stop reminders:** name a stop after you park; later drives tell you when it's coming up.
- **Parked car:** where you left each vehicle and how long ago.
- **Android Auto:** Hejje's own map over the whole car screen. It turns with you (or keeps north up), names the road and area you're on, draws the drive so far along the roads and your places with their full names, and keeps a small fixed box with your speed, the drive, and RPM or elevation. Pan, zoom, and a **3D** mode to tilt and turn the view; **Reset view** goes back to following you. Six styles, Hejje, Neon dusk, Atlas, Sunset, Arctic and Terrain, each with a day and a night look that follows the car, and optional 3D buildings that let roads show through.
- **Drive again:** on the car screen, pick a recent trip or a trip to one of your places, as driven or the other way, and get turn-by-turn directions along it: the next turn and road, distance and time left, spoken prompts (phone's voice, can be muted) and the car's own display. Leave the trip and it points you back to it. "Navigate to Office" from Google Assistant, Gemini or another app picks a trip you drove there. An ongoing notification shows the next turn, and a test drive mode replays the route for checking. It follows a trip you drove; it doesn't search for addresses or plan new routes.
- **Follow roads:** trip lines are fitted to the roads they were driven on, and distance is measured along them; where no road fits (car parks, tracks, new roads) the GPS path is kept. The original GPS is always kept, and Settings › Maps › Follow roads switches it all back.
- **Home-screen widget:** this week's distance, where you parked and **Start drive**; while recording, the drive's distance and time and **Stop drive**.

<p align="center">
  <img src="docs/store/phone-4.png" alt="Trip timeline and speed chart" width="24%">
  <img src="docs/store/phone-6.png" alt="Garage" width="24%">
  <img src="docs/store/phone-7.png" alt="Segment across all drives" width="24%">
  <img src="docs/store/phone-8.png" alt="Drive card with OBD, dark theme" width="24%">
</p>

<p align="center">
  <img src="docs/store/auto-map.png" alt="Android Auto: Hejje's own map with the road name, the drive and the speed box" width="80%">
</p>

## Private by design

- No account, no ads, no analytics. Trips are stored only on your phone.
- **Private places:** add Home, Work and more. Routes near them are always hidden on shared pictures, videos, PDFs and GPX files, and can be hidden in the app too.
- What leaves the phone: map tiles, and, only if "Look up place names" is on, points sent to OpenStreetMap to find their names, and the text of a map search.
- Export everything to one file, import a backup or GPX, or delete it all from Settings.
- Optional automatic backups, both keeping each trip's vehicle:
  - to a folder on the phone (daily, weekly, monthly or by hand)
  - to a private GitHub repository of yours: send after each trip, daily, weekly or monthly, and optionally bring back what another phone of yours changed there (two-way sync; deletions from there are only applied after you confirm). The access token is stored encrypted on the phone.

Full details: [Privacy policy](PRIVACY.md).

## Get it

- **Google Play:** coming soon.
- **Now:** download the APK from [Releases](https://github.com/usr-canis/hejje/releases).

Needs Android 8.0 or newer with Google Play services. During setup, allow location ("Allow all the time") and Bluetooth so drives can start on their own. Works in kilometres or miles, light or dark.

## Build it

Kotlin and Jetpack Compose. With JDK 21 and the Android SDK installed:

```sh
./gradlew assembleDebug        # debug APK
./gradlew testDebugUnitTest    # tests, including the screenshots in app/build/screens
```

The screenshots in [`docs/store`](docs/store) come from those screen tests.

### One-time setup: Play Store upload

The release workflow sends each release's bundle (`.aab`) to the Play Store's **internal testing** track. Test releases with a label (`1.3.0-auto`) stay on GitHub only. Until this is set up the upload step is skipped with a warning; the GitHub release still works.

1. In [Google Cloud Console](https://console.cloud.google.com/), create a service account and download a JSON key for it.
2. In [Play Console](https://play.google.com/console/) → **Users and permissions**, invite the service account's email and give it **Release to testing tracks** for Hejje Guruthu.
3. In the GitHub repository → **Settings → Secrets and variables → Actions**, add a secret named `PLAY_SERVICE_ACCOUNT_JSON` with the whole JSON key as its value.

The next release then appears in internal testing.

## Credits

The wordmark ಹೆಜ್ಜೆ uses the Mallige font (GPL v2, see [`third_party/mallige`](third_party/mallige)). Maps from [OpenFreeMap](https://openfreemap.org), data © OpenStreetMap contributors. Map labels use glyphs made from [Roboto](https://github.com/googlefonts/roboto-2) (Apache 2.0, licence in `app/src/main/assets/glyphs`).
