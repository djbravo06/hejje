# Hejje Guruthu – Google Play launch kit

Everything to paste into Play Console, and the steps only you can do. The app itself is ready for
Play: the GitHub updater is gone, every release builds a Play bundle (`hejje-<version>.aab` on the
GitHub release), and the privacy policy is published.

## 1. Store listing

**App name** (30 characters max): `Hejje Guruthu`

**Short description** (80 max):

> Records every drive on its own. Trips, stats and stops stay on your phone.

**Full description**:

> Hejje Guruthu records your drives by itself. Pair it with your car's or bike's Bluetooth once,
> and every trip is saved the moment you drive off: no buttons, no accounts.
>
> SEE EVERY DRIVE
> • Your route on the map, coloured by speed
> • Distance, time, average and top speed, time stuck in traffic
> • A timeline of each trip: where you stopped and for how long
> • Elevation, cornering, braking and a smoothness score
>
> MADE FOR REAL TRAFFIC
> • Measures crawling and stop-and-go traffic with your phone's motion sensors as well as GPS
> • A calm drive card: one big speed figure, distance, time and only what matters now
>
> SEE EVERY TRIP CLEARLY
> • Speed, elevation and braking charts linked to the map; average, cruising and top speed
> • Insights by week, month or year; segments to compare every drive on a road
> • Export a trip as a PDF report
>
> STOPS YOU REMEMBER
> • After parking, name the place: food, coffee, fuel or anything you like
> • Next time you drive that road, Hejje tells you the stop is coming up
>
> REPLAY YOUR DRIVE
> • Turn any trip into a short vertical video over a 3D landscape with real hills, the real sky of that hour
>   (night, sunrise, sunset) and the real weather, with your highlights
> • Road names painted on the road, nearby villages and towns named as you pass
> • Replay the whole trip or just a part of it
> • Made on your phone; share it or save it to your gallery
>
> ON ANDROID AUTO
> • Hejje's own map on the whole car screen: the road and area you're on, the drive so far and your places
> • A small box with your speed and the drive
> • Turn-by-turn directions along any trip you've driven, by voice too ("Navigate to Office")
> • Six map styles with day and night looks, 3D buildings, heading-up or north-up
>
> YOUR DATA STAYS YOURS
> • Trips are stored only on your phone
> • No account, no cloud, no ads, no tracking
> • Privacy zones hide your home and work on shared maps and exports
> • Export to GPX, back up to a folder you choose
>
> "Hejje" is Kannada for footprint.

**Category**: Auto & Vehicles. **Contains ads**: No. **In-app purchases**: No.

**Privacy policy URL**: <https://github.com/usr-canis/hejje/blob/HEAD/PRIVACY.md>

**Graphics** (in [`docs/store/`](store/); `StoreGraphicsTest` redraws the icon and feature graphic):
- App icon 512 × 512: `icon-512.png`
- Feature graphic 1024 × 500: `feature-1024x500.png` (24-bit, no transparency: Play rejects one with an alpha channel, so flatten the test's output before copying it here)
- Phone screenshots 1169 × 2338 (1:2): `phone-1.png` to `phone-8.png`, from the screen tests. Screenshots from a real
  phone look better (they show map tiles); any 9:16 to 1:2 portrait shot works.
- Android Auto screenshots, if Play asks for them: take them in the Desktop Head Unit or the car.

## 2. App content forms

**Target audience**: 18 and over (a driving app; this also keeps it out of the Families programme).

**Content rating** questionnaire: a utility app. No violence, sexual content, profanity, drugs,
gambling, user-to-user communication, or sharing of the user's location with other users. Expected
rating: Everyone / PEGI 3.

**Ads**: No ads.

**App access** (for reviewers): "All features are available without an account. Recording starts
automatically when the phone connects to the car chosen in Settings → Car. Without a car, start
and stop a recording with the Record button on the Trips screen or the Quick Settings tile."

**News app / COVID / Government / Financial features**: No.

## 3. Data safety

Everything the app stores stays on the phone (not "collected" in Play's sense). A few things leave
the phone, all over HTTPS:

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** |
| Do you provide a way for users to request that their data is deleted? | **Yes** (Settings → Delete all data; uninstalling removes everything) |

Data types:

| Type | Collected | Shared | Why it is declared | Optional? | Purpose |
|---|---|---|---|---|---|
| **Location → Precise location** | Yes | Yes | Trip start, end and on-the-way coordinates are sent to OpenStreetMap's Nominatim to show place names; a map search sends the typed text and the drives' rough area | Yes: Settings → "Look up place names" | App functionality |
| **Location → Approximate location** | Yes | Yes | Map tile requests (OpenFreeMap, and AWS terrain tiles for replay videos) reveal the area being viewed; replay videos send the trip's date and rough position (about 10 km) to Open-Meteo for its weather | No (replay videos only when the user makes one) | App functionality |

Optional GitHub backup: when the user sets it up with their own repository and token, trips and
places are sent to that GitHub repository at the user's request, to an account the user controls.
If Play counts this as sharing, declare Location (precise) as shared, optional, for backup.

Not collected: personal info, financial info, health, messages, photos, audio, files, calendar,
contacts, app activity, web history, device IDs, diagnostics. No analytics or crash-reporting
code is included.

Ephemeral processing: the app does not keep the data off the phone. Answer "No" if Play asks
whether data is processed ephemerally, because the third-party services may keep server logs.

## 4. Permission declarations

**Location in the background** (Policy → App content → Sensitive permissions, or "Location
permissions" when reviewing a release).

*App purpose* (313 of 500 characters):

> Hejje Guruthu is a drive logger. It records the user's own car, motorbike and bicycle trips: the route, distance, time, speed, stops and where the vehicle was parked. Trips are kept on the phone, with no account, ads or analytics, and are shown as trip pages, a trip list and weekly, monthly and yearly summaries.

*Location access: one feature that needs background location* (467 of 500 characters):

> Automatic trip recording. When the phone connects to the user's vehicle over Bluetooth (the car stereo, or a bike's device), the app starts recording the trip in the background, without being opened. It stops when the vehicle disconnects or after 15 minutes without moving. Location is used only while a trip is recorded, and a notification shows the whole time. Without background access, trips would be missed, since the app is almost never on screen while driving.

Longer version, for other forms:

> Hejje Guruthu records drives automatically. When the phone connects to the user's car or bike
> over Bluetooth, the app starts recording the trip's route in the background, and stops when the
> vehicle disconnects or after it has stood still for a set time, so the user never has to open the app. Location is used only while a drive is
> recorded; a notification is shown the whole time. Without background location, trips would be
> missed whenever the app is not on screen, which is nearly always while driving.

**In-app notice** (Play's "prominent disclosure"): the welcome guide's "Allow it all the time"
step shows this, right before Android's own prompt:

> This app collects location data to record your drives (route, distance, speed and where you
> park) even when the app is closed or not in use. Your trips stay on this phone and are never
> used for ads. To name places, start and end points are sent to OpenStreetMap; you can turn this
> off in Settings.

**Demo video** (needed, 30–60 s, unlisted YouTube link). Record on the phone:
1. Install fresh (or clear the app's storage) and open it. Go through the guide to the
   "Allow it all the time" step, show the notice, tap "Open location setting" and choose
   "Allow all the time".
2. Show Settings → Garage → your car, with its Bluetooth device added and "Start when Bluetooth
   connects" on.
3. Close the app. Connect the phone to the car (start the engine); show the "Recording"
   notification appearing by itself.
4. Drive a short distance. Disconnect; show the trip saved in the app with its route.

**Foreground service type: location** (Policy → App content → Foreground service permissions):
choose **Location**, describe it as "Records the route of a drive while the user drives, started
automatically when the phone connects to the car, with an ongoing notification", and reuse the
same video.

Other permissions need no form: notifications, Bluetooth "nearby devices" (to see the car
connect), companion device (to link the car), boot (to resume after a restart), and Physical
activity (`ACTIVITY_RECOGNITION`, only asked when "Start by motion" is turned on; used on the
phone only). Data safety is unchanged: none of it is collected or shared.

## 5. Signing and your current install

Upload the `.aab` from the GitHub release. Play Console offers two ways to sign:

- **Let Google create the app signing key (simplest).** The key the GitHub builds use becomes the
  upload key. Your phone's current GitHub install cannot update from Play, so first make a backup
  (Settings → Back up), uninstall, install from Play, and restore the backup.
- **Use your existing key** ("Export and upload a key from Java keystore" with Google's PEPK tool
  and the keystore you keep for the GitHub builds). Play then updates your current install
  directly, keeping all trips. A little more setup.

Keep the keystore and its password safe either way: losing the upload key means asking Google to
reset it.

## 6. Android Auto

In Play Console: Release → Setup → Advanced settings → Form factors → add **Android Auto** and
accept the car app quality terms. The car app is in the **navigation** category: a free-drive map
(your position, the road you're on, the drive so far and your places) plus **turn-by-turn guidance
along a trip you drove before** ("Drive again"): next turn and road, distance and time left, spoken
prompts, directions on the car's cluster, an ongoing navigation notification (NF-3), and a way back
when you leave the route. It handles navigation requests from Google Assistant, Gemini and other apps
(NF-6, VC-1) by following a trip that ends at the destination, or says "No trip there yet". It has a
test drive mode (NF-7): when Android Auto asks for a simulated drive, Drive again moves along the
chosen trip by itself at its recorded pace. Every
map style has day and night versions that follow the car (MR-1), and nothing on the map is animated
(SA-1). It has no address search or rerouting, so the car review may still ask for more; the phone
app can go live meanwhile. If that happens, reply in the review describing Drive again (Android
Auto → Drive again → pick a trip) and "Navigate to <a place you've driven to>".

## 7. Release order

1. Internal testing track first (just you): upload the `.aab`, install from the test link, check a
   drive and Android Auto.
2. Then production. Google's first review usually takes a few days, longer for apps with
   background location.
