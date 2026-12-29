# unoMaps app

The Android app.

## Map and places
Works, checked on an Android 14 emulator (not yet on a real phone):
- Own light and dark map styles, 3D buildings, theme: system, light, dark
- Position on the map, follow until you move the map
- A search page over the map: past searches, saved places with Home and Work, completions, places with how far they
  are, and choosing a spot on the map instead; long press drops a pin and names it
- A microphone in the empty search field, on the map and in driving mode: the phone's own speech app listens (no microphone
  permission), and what it heard is searched for at once. Without such an app there is no button
- A kind of place can be searched for in English or Polish ("sushi", "apteka", "sushi Wieliczka"), from OpenStreetMap's
  tags; when the Overpass server does not answer, what is left is the downloaded lists or the search server, which
  knows no cuisines
- Reviews from [Mangrove](https://mangrove.reviews) (open, signed, CC BY 4.0): stars on result cards and place pages,
  write, change and delete your own, report abuse. Read by area, published only through a node, and each place gets
  its own key unless the writer chooses to link their reviews
- A few lines and a picture from Wikipedia for places OpenStreetMap links to an article, in the app's language where
  there is one, fetched through a node
- A photo on a place's page, with its author and licence, where OpenStreetMap links to one on Wikimedia Commons or to
  a Wikidata item that has one. Pictures linked on other sites are not shown: nothing says they may be
- Opening hours, phone and website for search results and places tapped on the map, from the node's lists of places
  (`--places`), matched by name and position
- Results as cards with filters (open now, takeaway, delivery, outdoor seating, wheelchair) and order by distance;
  a place's page has hours through the week, phone, website, menu, coordinates and sharing, how long the drive takes,
  and Directions or Start
- Before setting off, a card lists the way (your location, stops, destination): drag to reorder, remove, or tap a name
  to change it; "Add stops" opens search and the place picked goes last. During a drive a stop goes where it adds least
- Nearby: fuel, parking, EV charging, food, ATM, pharmacy, workshop; details with hours, phone and website where mapped
- "Open now" or "closed now" for the common forms of OpenStreetMap hours, with Polish public holidays; otherwise only the hours as written
- Lists for saved places (Home, Work, Favourites, Want to go, Saved), recent places and searches, on the phone only
- Polish and English; theme also by sunrise and sunset
- Portrait and landscape

Not yet:
- Saved places cannot be renamed, and there are no lists of your own making
- No photos or price ranges; reviews are only what people have published on Mangrove, which in Poland is little yet
- No new routes or search without a connection (see [Offline areas](#offline-areas))

## Navigation

Needs a Valhalla server with Polish tiles. None is deployed yet: run one on the development computer
(see [Getting started](../docs/wiki/Getting-Started.md#routes)). The emulator reaches it at `10.0.2.2:8002`, the default. For a real phone on the
same network build with `./gradlew assembleDebug -PvalhallaUrl=http://<computer address>:8002`; the server listened only on the
computer itself during testing, so it has to be opened to the network first. Release builds refuse plain HTTP.

Works, checked on an emulator only:
- Up to five stops on the way, added before or during the drive and drawn on the map as white rings; a new stop goes
  where the route already passes it. Picking one, the kinds of place are searched within 500 m of the road ahead
  (60 km of it) and listed by how far along they are. A stop passed drops off the list
- Motorway assistant: while navigating, a button beside the turn banner shows the distance to the next filling station
  (hgv ones for a truck). It opens the next station, rest area (MOP) and toll gate with their distances, and adds the
  first two as stops. Only places within 200 m of the route count, on motorways and expressways within 300 m and on the
  driver's side; a toll gate only where the route goes through it. The road ahead is asked about once, then again after
  40 km. Without Overpass only filling stations are known. Rest areas and toll gates are covered by unit tests but have
  not been seen on a live drive yet
- Settings: keep the screen on while driving (on by default); your position as a car or an arrow, in four colours; end
  the drive after 15 minutes without moving (off by default; a navigation ended this way is offered again); a way to
  the system's battery optimisation list
- Motorcycle mode, on while the vehicle is a motorcycle: black turn banner, a wide magenta route and black-on-white
  (or white-on-black) panels; speech goes to a connected headset as in a call, so an intercom lets it through (Android 12
  and newer; not tried with an intercom); "still there?" is never asked
- Route to any place, up to three to choose from, each with its time on the map and in a list, also during the drive;
  avoid toll roads, motorways or ferries (a strong preference, not a ban) and unpaved roads (a ban, but for where the
  drive starts and ends; with no other way through they are used and the driver is told). Arrival times know only the
  traffic drivers share
- Driving screen: turn banner with lanes, limit and speed in one pill at the top left, a car
  that glides between position fixes, a camera that follows it until you move the map, then a re-centre button
- Turn-by-turn in Polish or English with spoken instructions, including which lanes to take
- One button for zoom and sound, and one for reports, at the bottom beside the road's name
- A road that goes by a number shows it as its sign does, in the colours of the country it is in (Europe; plain white elsewhere)
- Three choices of sound under it: muted, alerts only (no turn instructions), all; remembered between drives
- Automatic new route after leaving the old one
- Speed: current speed and limit, amber over the limit, red over the tolerance. Settings for tolerance (km/h or percent,
  one or per kind of road), sound (chime, voice, none), vibration, repeats, the stronger warning at 50 km/h over,
  announcing limit changes, and vehicle (trailers and trucks get their lower limits)
- Traffic lights along the route on the driving map
- The next camera or report waits at the edge of the map, pointing the way, while the map following the car does not reach
  it or a card covers it (phone and car screen)
- Search, voice and menu are glass buttons in the top right corner of every map but the route's. Off the road the search takes
  the whole line, with shortcuts under it; while driving the speed is on that line, and the shortcuts are on the search page
- Buttons, menus and panels over the map are of glass: one small copy of the map, ten times a second at most, is blurred for
  all of them. It can be switched off, and is off from the start on phones with little memory. Speed and warnings stay solid
- Menu button beside the search: drive now, theme, settings (a full screen), and a switch, on by default, that opens
  the app straight into driving mode
- While that switch is on the map follows as driving does, the car turned the way it goes, and goes back to driving ten
  seconds after you move off with the map left alone. The back gesture leaves driving mode
- Settings by category (Material 3 Expressive segmented lists); About lists the data sources and the licences of the
  libraries, generated by `tools/licenses.py`, which is to be run again when dependencies change. Libraries that
  ship no licence file get the one from their repository, kept in `tools/licences`. Before release: the privacy policy is only a [draft](../docs/privacy-policy.md)
- A warning card can be swiped away, which hides it for that drive
- Four map styles (ours, ours without shop and place names, ours without those and building numbers, and a detailed one fetched from OpenFreeMap, which
  falls back to ours without a connection), 3D buildings can be switched off, and building numbers come in four sizes
- Map data credits show for six seconds when the app first draws a map, then fold into a small ⓘ button
- Lane bar, and in the turn banner the exit number, road numbers and destinations from the signs. The drawn junction
  view was built and then removed: it covered a third of the screen and added little to the lane arrows
- Picture-in-picture with report police, mute (back to the last choice) and end buttons; goes on in the background
- A notification with the next turn, time and distance left, arrival and Stop. On Android 16 it is a progress
  notification: the trip as a bar with a leg for each stop, marks for stops and the next toll gate, the vehicle on it,
  and a status bar chip with the distance to the turn. The chip does not show while the floating window is up
- Shortcuts on a long press of the app's icon: Drive, Search, Fuel nearby and the two newest saved places
- If Android closes the app mid-drive, it is offered again for six hours, on a sheet with the route on a map, time,
  arrival and stops: set off at once, look at the other routes, or discard
- Places have a mark for their kind (fuel, parking, food, shop and so on): in results, in lists, for stops, and on our
  own map style in place of bare names. The detailed map keeps the marks its own style has
- Simulated drive, for trying it without a car

Built but not tested at all (it needs real hardware):
- Offering to open the app when a car connects over Bluetooth
- Vibration and the warning sounds; nobody has heard the voice either

Limits:
- Where the map has no speed sign, a default is shown (with a grey ring) only for motorways, residential and service
  streets, living streets, and other roads that are built-up enough, less so where they have a street name. Elsewhere
  nothing: Polish villages often look like open road to the map, and a wrong 90 is worse than no number. Most unsigned
  roads between villages are left without. The rule was measured against 9,000 roads whose limit the map says is the
  built-up or the open-road one: 90 % of the 50s on main roads are right, 96 % or more on the others. A sparser road with a
  street name also shows 50, right three or four times in five, but is never warned about, announced or scored. A library for
  legal defaults needs map tags the routing server does not pass on.
- Expressways are not told apart from other trunk roads, so their defaults are not guessed

Driving mode (the Drive button on the map, or a tap on the car notification) follows the car with no route, shows this
road's limit and gives the same speed warnings, also in the background and in picture-in-picture. It asks the routing
server which road the car is on: at the first position, then every 30 m or so, and every 8 m once off the line of the
road it knew. Without the server or a downloaded area there is no limit and no warning.

Not yet:
- A 3D car

Navigation has not been driven for real, 200 km without a blocking fault: that needs a real phone,
a routing server it can reach, and a driver. For a soak test a debug build reads an integer `simWarp` from its settings
file and simulates that many times faster.

## Reports, cameras and section control

Needs the issuer and at least one node: see [../server/README.md](../server/README.md). The emulator reaches them at
`10.0.2.2:8788` and `10.0.2.2:8787`; change with `-PissuerUrl=` and `-PnodeUrl=` (a comma-separated list, used in turn if
one does not answer), or in the app under Servers. Every request is sealed (Oblivious HTTP), so an address may be a relay.
Without a node there are no reports, cameras or sections. Other apps can add warnings of their own as
[plugins](../docs/wiki/Writing-a-Plugin.md): `plugin-api` is what they build on, `plugin-sample` an example. Other servers can also come from a `unomaps://server` link or a
signed list (`-PserversUrl=`, `-PserversKey=`): see [how drivers find a server](../server/README.md#how-drivers-find-a-server).

What to warn about is decided in the shared [core](../core), so that iOS behaves the same.

Checked on an emulator against local servers and a command-line "second phone", driving without a route:
- Tokens fetched through attestation (the issuer's lenient mode, for emulators) and a relay
- Reporting from the app: six large buttons, then the variants; police, crash and traffic send the usual one after
  five seconds
- Warning cards with distance, the one after next; police on the other side
- From the chosen 1, 2 or 3 km the next thing is only in the speedometer, silent; card and voice come at 500 m (20 s
  away at speed). Cameras and police chime once more at 200 m (6 s away at speed), unless switched off or told of less
  than 5 s before. Speed cameras for the other direction are told of only if switched on, as on the other side; on the
  map while driving they always show. The card only warns, and is swiped away; what a driver knows of the thing is asked once it is passed
- Trust stamps: a report of yours that others confirm earns one, asked for 5 to 20 minutes later while the app is in
  use; your next report spends it and is believed at once. Nothing in the app shows how many are held
- Thanks: when others like what you reported or liked, a card says how many drivers it helped, once no warning is
  showing. Asked every few minutes while driving mode is on; cameras from the map take no likes, so none for those
- "Still there?", at the bottom of the screen, answered by buttons or by swiping
- Optional, off by default: an unconfirmed report passed and left unanswered is told to the servers. Three such passers,
  with no confirmation, halve the report's life. It is never counted as "gone"
- Section control from the start and joined part way
- Faded icons for unconfirmed reports, counts on reports close together
- The settings screen; dark and light theme, Polish and English, landscape
- Warnings while following a route, fixed cameras on screen, the floating button and picture-in-picture

Against the real road network (`core/tests/roads.rs`): all 339 cameras driven up to were warned of, and none of 27 drives
on a road 40-150 m beside one.

- Police set to chime only: the chime and no words. A type switched off is covered by a test in core
- Spoken turns in a simulated drive: each was sent to the speech engine within a few metres of its distance, and
  "alerts only" kept them quiet. Nobody has listened to them
- A jam stretch drawn on the map; light theme of the map and settings; settings and driving in landscape

Before a chime or words over Bluetooth the app plays half a second of silence, as a sleeping link swallows what comes first;
as a phone call, it waits up to 3 s for the call's link. The order was checked on an emulator, with the phone's speaker.

Not checked: Bluetooth and call-channel output, a tunnel on a phone, anything on a real phone.

Limits:
- No warnings of accident black spots: there is no data for them yet
- "Wrong limit" (also one tap on the limit sign) and "missing road" are only reported (a node keeps them in `review.jsonl`); nothing corrects the map
- Police within 20 m of the line, or across on the left under the same name, are warned of: a road alongside that close
  or that alike is not told apart
- The floating button offers four kinds of report, without subtypes or "other side". Dragged to the cross at the bottom it
  is gone until the app is left again; moved elsewhere, it is there the next time too
- Sections have no tolerance of their own beyond the one for cameras, and a limit that changes inside one is not known
- Where the road splits just before a reported thing, only a chime until it is clear which way the car takes
- No Play Integrity check

## Search in settings
`SettingsSearch.kt` lists every setting that can be found, with other words it answers to. A new row has to be listed
there, or `SettingsSearchTest` fails.

## Backups
Settings → Backup writes one JSON file to a folder the driver picks in Android's own file picker, by hand, daily or
weekly, and restores from such a file. `Backup.kt` says what is in it: a new setting has to be listed there as backed up
or left out, or `BackupTest` fails. Anonymous tokens, plugin choices, review keys and downloaded areas are left out. The
five newest automatic copies are kept. The file is encrypted only if the driver sets a
password (`BackupLock.kt`: AES-256-GCM, PBKDF2); the phone keeps the key made from it, not the password. Restoring replaces the settings, adds the places,
vehicles and trips, and restarts the app.

## Offline areas
Settings → Offline maps downloads the map of an area with its routing data, places, speed cameras, section control and
truck limits. The map's address is dated, so the app keeps to the one its areas came
from until "Update all" or the server drops it.

Inside a downloaded area the phone's own router answers first, whether there is a connection or not: routes, which road
the car is on, and the short questions about the road ahead (`LocalRouter.covers`). The areas must hold the country
around the drive as well, be whole, and be less than 30 days old. The server is asked where they do not, when the phone
cannot answer, and for a way round when jams add two minutes or more to the phone's route.

When no server answers:
- routes and the road under the car come from the phone's own router (valhalla-mobile) here too, from the server's tiles
  (`--route-tiles` on the node): no traffic, and as old as the download. Without tiles, only what is nearly straight
  ahead warns, with a chime rather than a voice
- search, the nearby chips and the names of spots come from an SQLite index the phone builds from the node's lists of
  places (`--places`). Words match by how they begin, Polish marks are not needed, nothing corrects spelling, and what
  lies outside the downloaded squares is not found

Sizes in the list count what areas share once for each.

Checked on the emulator, around Warsaw: about 140 MB of map (62 MB of it fonts that areas share), up to 230 MB of routing
tiles and 90 MB of place indexes for two overlapping areas, each dense half-degree square indexed in about a minute.
In airplane mode after a restart, the map drew, a camera chimed, a low bridge showed on the map for a truck, a street and
a house number were found, a dropped pin was named and routed to, the Fuel chip listed stations, and leaving the route
gave new ones with spoken turns, lanes and the speed limit. A release build named a pin and routed to it. Also adding and
deleting areas, a download cut off by stopping the app, "Update all". Not checked: taking over newer map, tiles or places,
a server that has dropped the dated address, a long or truck route asked in the app (the routing spike did both), an area
near a border, a real phone.

## Traffic
- Coloured lines on the three maps where enough drivers share their speed, asked of the node by map cell every 30 seconds.
  Switch: Settings, Map
- "Share my speed", off by default: short anonymous pieces, never the first or last 300 m of a trip. A simulated drive
  sends nothing
- The route's arrival time includes it when the node writes Valhalla's traffic file (see [../server](../server))

Not yet: the licensed traffic layer (needs a written agreement) and a comparison with
real roads, which needs real drivers.

## Trips
- Noted by themselves in driving mode and on a route (simulated drives are not). A trip ends after 5 minutes standing;
  under 500 m or a minute is not kept. Account menu, Trips
- Score 0–100 from speeding (only where the limit is known), harsh braking, acceleration and cornering, worked out in
  core (`core/src/trip.rs`) from position fixes alone, so it is rough: no motion sensors
- Each trip has a map of its route, what was reported on it, and thanks received for that
- Kept in the app's own files only, never sent or backed up; can be switched off or deleted

Checked on the phone emulator: two mock drives, the score, the map, a police report counted, deleting. The thanks rows
only with made-up entries. Not checked: a trip on a route or from the car, Polish wording, dark theme, landscape.

## Trucks
- Settings, Truck: up to five vehicles with their real size and weight; no truck route until one is confirmed
- Routes by the router's truck costing with sizes rounded up. A route that still drives into a mapped limit is asked
  for again around that spot, up to three times
- Warnings for low bridges, weight, width and length limits and lorry bans; the route summary with the tightest limits,
  underpasses of unknown height and the ban on lorries over 12 t; no-overtaking sign on two-lane motorways and
  expressways; truck parking and fuel; reports of low bridge, weight limit, no trucks, full parking and ITD checks
- Needs a node with `--restrictions` (see [../server](../server))

Acceptance test (`core/examples/truck_routes.rs`, 40 t): 500 routes of 3 to 60 km on tiles built with
`truck_tags.py` break no mapped limit; 138 more requests got no truck route at all. In each, at least one end could
not be reached from, or could not reach, any of three points on trunk roads: 117 pairs route for a small vehicle, 12
route once the app's restricted-road filter is dropped, 8 are refused to a truck of any size and 1 has no car route
either. The ends are random points near limits, so the share says little about real destinations. One known cause of
wrong refusals: `truck_tags.py` ignores "except for access or delivery" plates, mapped on 90 of the 2543 ways with a
lorry weight tag.

With the plates passed on (`maxweight:conditional = none @ destination`), a rerun routed 500 with 134 refused. Two
crossed a limit of the importer's file: one at its very start, one on a road signed "except deliveries" 1.6 km before
its destination, which is the plate doing its work. It tests
against the map's limits only, which are incomplete.

Checked on the phone emulator: the settings page, a warning at a mapped weight limit, the route summary, a route asked
for again around a limit the router did not know. Not checked: a
drive with a truck, the rest on screen, Android Auto. The ban calendar leaves out the exemptions.

## Drones

A drone farther off than the warnings reach is told of once per drive if it is within 500 m (plus a declared flight's
radius) of the road ahead, or of a police report within 5 km of the car. Covered by unit tests; no drone has been near.
- Declared flights from the node, drawn as circles and warned of at their edge. No source is connected
- "Listen for drones (experimental)", off by default: Remote ID over Bluetooth and Wi-Fi while driving. Nothing heard is
  stored or sent, and serial numbers and operator positions are never read
- Alerts go by distance from the car, not from the whole route

Checked on the phone emulator: the switch and permission, and a made-up declared flight drawn and announced. The radio
listener has never heard a real drone, and has not been tried on real phones.

## Outside Poland
Police and camera warnings are off, decided on the phone from its position (`core/src/policy.rs`). Hazards stay on.
Not checked on a device abroad.

## Android Auto
The car draws the same map, speedometer and warning cards as the phone; turn banner, search, places, route choice and
reporting are the car library's templates. "Still there?" is asked after passing, as on the phone: by the car's own alert,
or in cars without those (Car API below 5) by a panel beside the map. The buttons ask to stay up (Car API 5);
older cars hide them while the screen is left alone, so nothing that has to be answered may be put there.

A tap on the map picks a place to go to, or says what a mark is; the car passes on only where it was (Car API 5).
On the way places cannot be picked. Cars with a map behind the wheel (Car API 6) get a session of their own for it,
`CarCluster.kt`, which may draw nothing but the map.

Asked aloud (`CarVoice.kt`): where to go, a stop on the way, a place to look for, reports, sound, traffic, tolls and
motorways before setting off, the time and distance left, the next turn, ending the route. Anything else is answered with
"cannot do that", as Google asks. The phone takes the same requests except reports, which any app could send it.

Try it on the Android Automotive emulator (an `automotive` system image), which shows the same screens:

    ./gradlew assembleAutomotive
    adb install androidApp/build/outputs/apk/automotive/androidApp-automotive.apk

Checked there: the map by day and night, permission request, search, places, report grid, route choice, a simulated
drive with turn guidance and the turn after next, a warning and hiding it, "still there?" both ways, a new route on the way,
taps on places and marks, the map on the instrument cluster, and the spoken requests, sent with `adb` as the assistant would.

Not checked: the desktop head unit, a phone with Android Auto, a real car, the assistant itself, a car with an old
Car API (its panel was forced on a new one), lane pictures and roundabout numbers in the car's banner, nearby results,
rotary control. A release build
accepts only the hosts on the car library's sample list; Play review has not been tried.

Without a destination the next camera is not always known from far off: of 39 Warsaw approaches at a 2 km setting, 69%
showed from near that distance and 7% only in the last 300 m (mostly real turns and winding roads on the way).

## Before anyone else uses it
A release build asks routes, search and nearby places of your own nodes only. A debug build, when no node can answer,
asks the public services set in `androidApp/build.gradle.kts` directly, and they see the phone's address and roughly
where it is looking. OpenFreeMap (map tiles) is still asked directly by both; `-PtilesUrl=https://<host>` builds the app against your own
copy of it instead. Overpass was slow and at times did not
answer during testing; nearby then falls back to search after 8 seconds, without opening hours or phone numbers.

## Design notes
- `Appearance.kt` holds the theme (system, light, dark, AMOLED black, by the sun) and the accent: the phone's own
  (Material You, from Android 12 on) or one of the presets, made from a hue with Material's tones. The motorcycle mode
  has its own high contrast. Colours that mean something, such as warnings, traffic and the route, never change. On AMOLED black the
  map itself is in greys (`blackened` in `MapStyle.kt`), so that these are all the colour there is. There are four grounds
  (`levels`): the page, what floats, a card or menu, and what is set into a card. Use `surface`, `surfaceContainerLowest`,
  `surfaceContainerHigh` and `surfaceContainerHighest` for them. Menus are frosted glass (`Glass.kt`):
  `FloatingMenu`, or `GlassMenu` with a `MenuCard` for each group.
- One Android module, and no Koin, Room or DataStore: what is kept on the phone is in SharedPreferences. Worth revisiting before an iOS version.

## Build
Needs the Android NDK (SDK manager) and Rust with `rustup target add aarch64-linux-android x86_64-linux-android`: the
build compiles the shared [core](../core) for the phone and generates its Kotlin bindings.

    ./gradlew testDebugUnitTest assembleDebug
    adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk

`local.properties` must point at the Android SDK. Map styles are generated: edit `tools/make_styles.py` and run it.

Screenshot tests render the turn banner, speed pill, what-is-ahead card and position marker, light and dark, on the
computer (`androidApp/src/screenshotTest`). `./gradlew validateDebugScreenshotTest` compares them with the pictures in
`androidApp/src/screenshotTestDebug/reference`, which are not in git: `updateDebugScreenshotTest` makes them, before the
first change to compare and again after one that is meant. They are not in CI.

## Release build

To judge how fast the app is, do not use a debug build: it starts several times slower. `./gradlew assembleOptimized`
builds the release as it will run, signed with the debug key so that it installs over a debug build, and allowed to
reach development servers over plain HTTP. Not a release.

`./gradlew assembleRelease` shrinks the code and resources (`androidApp/proguard-rules.pro` keeps what the Rust core is
reached through). Without a key the APK comes out unsigned. To sign it, put `app/keystore.properties`, which git
ignores, beside this file:

```
storeFile=release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

With `-PperProcessor` there is an APK for each processor (about 31 MB for a phone) beside the universal one (about 56 MB).
The published releases are built so.

A release refuses plain HTTP, so give it servers with TLS: `-PvalhallaUrl=`, `-PnodeUrl=` and `-PissuerUrl=`.
