# Hejje Guruthu – Privacy policy

_Last updated: 21 December 2026_

Hejje Guruthu ("the app") records your drives on your phone. This policy explains what the app
does with your information. In short: **your trips stay on your phone**. There are no accounts,
no cloud storage, no analytics, no advertising and no tracking.

## What the app stores, on your phone only

- **Location while a drive is recorded**: GPS positions, speed and altitude, used to draw your
  route and work out distance, speed and other trip statistics.
- **Motion sensor readings** (accelerometer, gyroscope, gravity, barometer) while a drive is
  recorded, used to measure speed, braking, acceleration and turns more accurately.
- **Your vehicles** as you set them up in Settings › Garage: their names, types, and the Bluetooth
  names and addresses you choose for each (car audio, a helmet headset), so recording can start and
  stop when your phone connects to and disconnects from them. Each trip records which vehicle it was
  in and whether you were a passenger.
- **Readings from an OBD adapter**, only if you turn "Use an OBD adapter" on in Settings (it is off
  by default): the car's speed, engine speed, coolant and intake temperature, engine load, throttle,
  air flow, fuel level, battery voltage, the check-engine lamp and stored fault codes, the adapter's
  Bluetooth name and address, and the car's VIN (shown as its last four characters). They are used
  for speed, distance, fuel estimates and engine figures per trip. The app only reads from the car:
  it never clears fault codes or changes anything. Finding an adapter uses the "Nearby devices"
  permission, which is never used to work out your location.
- **Places you name** (for example home, work, or a food stop), their ratings, and notes and tags
  you add to trips.
- **Where you last parked.**
- **Settings** and a short **activity log** of recording events, to help diagnose problems.

This information is kept in the app's private storage on your phone. The developer never receives
it. It is not shared with anyone unless you choose to share or export it yourself.

## Location in the background

The app can record drives automatically when your phone connects to your car, even when the app is
closed. For this it asks for location access "all the time". Location is used only while a drive
is being recorded, and only for the purposes above. A notification is shown whenever recording is
in progress. You can turn automatic recording off in Settings, or remove the permission in Android
settings at any time.

## Start by motion (optional, off unless you turn it on)

If you turn on "Start by motion", the app asks for Android's **Physical activity** permission. Android
then tells the app when the phone seems to be in a vehicle, on a bicycle or on foot, and the app
starts or ends a drive accordingly. The app also asks Android to tell it when the phone leaves a
small area (about 150 m) around where your vehicle was last parked. These signals are used on your
phone only, to start and end recordings; they are not stored apart from the drive itself and a
line in the activity log, and they never leave your phone. Drives started this way say on the trip
page that their first part was not recorded. Turning the setting off stops both.

## What leaves your phone

The app uses the internet for these things only:

1. **Map tiles** from [OpenFreeMap](https://openfreemap.org), to draw maps. Like any web request,
   this tells the tile server your IP address and which map area is being shown.
2. **Place names** from the [Nominatim](https://nominatim.org) service of OpenStreetMap, to name
   where a trip started and ended, and the areas it passed on the way. The app sends the
   coordinates of those points (on the way: one point every few kilometres). When you press
   Search on the keyboard in trip search, it also sends the text you typed and the rough area
   your drives cover, to find that place on the map; your trips are not sent. All of this can
   be switched off in Settings ("Look up place names").
3. **Replay videos**, only when you tap "Make replay video" on a trip. The video is made on your
   phone. To draw it, the app downloads map tiles of the route's area from OpenFreeMap and terrain
   heights from the [Mapzen terrain tiles on AWS Open Data](https://registry.opendata.aws/terrain-tiles/), and asks
   [Open-Meteo](https://open-meteo.com) for that trip's weather: it sends the date and the car's
   rough position each hour, rounded to about 10 km. The finished video stays on your phone
   until you share or save it. Private places are cut out of the video's route, as in share cards.
4. **GitHub backup**, only if you turn it on in Settings with your own GitHub repository and access
   token. After each trip (or daily, weekly or monthly, as you choose), the app sends your trips
   (routes, times, notes, tags, vehicle), places, vehicles and settings to that repository on [GitHub](https://github.com), which you own and should keep
   private. If you also turn on bringing changes from GitHub, the app downloads from that same
   repository the trips, places and saved segments another phone of yours added or changed there;
   anything deleted there is only deleted on this phone after you confirm it. The token is stored
   encrypted on your phone and is sent only to GitHub. Turning it off forgets the token; what is
   already in the repository stays there until you delete it on GitHub.

These services have their own privacy policies:
[GitHub](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement),
[OpenFreeMap](https://openfreemap.org/privacy/),
[OpenStreetMap Foundation](https://osmfoundation.org/wiki/Privacy_Policy),
[Amazon Web Services](https://aws.amazon.com/privacy/) and [Open-Meteo](https://open-meteo.com/en/terms#privacy).

Nothing else is sent anywhere. The app does not contain analytics, crash-reporting or advertising
code.

## Android Auto

On Android Auto the app shows its own map with your position, the current drive and your saved
places on the car's screen. While that screen is open the app reads your location to move the map,
even when no trip is being recorded; it is not stored unless a trip is recorded. Map tiles come from
OpenFreeMap (and, for the Terrain style, elevation tiles from Amazon Web Services' public terrain
tiles), the same services the phone's maps and the replay already use. Road and area names are read
from those map tiles on the phone; no address lookup is made for them. Spoken directions use the
phone's own text-to-speech.

**Follow roads.** To fit trip lines to the roads, the app downloads OpenFreeMap map tiles of the
area each trip covers (after the trip, on any network, and once for older trips). Only tile numbers
are requested, like any map; your GPS points are never sent. The tiles are kept on the phone (up to
300 MB) and the fitting is done on the phone. Settings › Maps › Follow roads turns it off.

## Sharing, export and backup

You decide when to share a trip picture, export a GPX file or make a backup. Shared and exported
files go only where you send them. Automatic backups are written to a folder you choose.

## Deleting your data

- **Settings → Delete all data** removes all trips, places and settings from the app.
- Uninstalling the app removes everything it stored.

## Children

The app is not directed at children.

## Changes

If this policy changes, the new version will be published at this address with a new date.

## Contact

Questions: use the contact email shown on the app's Google Play page.
