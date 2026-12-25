# Writing a plugin

A plugin is an ordinary Android app with one service that unoMaps asks for warnings. Use one to bring in data from
another service.

**It can add** warnings of the kinds unoMaps knows, speed cameras and average-speed sections. **It cannot add** general
places (fuel, parking, shops), new kinds, icons, map layers or screens inside unoMaps.

## Try the sample

```sh
cd app
./gradlew :plugin-sample:installDebug
```

Turn it on under **Settings → Plugins**. It makes up a police car and a camera ahead of you. It is one file:
[SampleService.kt](../../app/plugin-sample/src/main/kotlin/pl/unomaps/sample/SampleService.kt).

## The service

Depend on [`app/plugin-api`](../../app/plugin-api) (Apache-2.0). It is not published to a Maven repository: copy the
module into your project.

```kotlin
class MyPlugin : UnoPluginService() {
    override fun describe() = PluginDescription("My service", reports = false, votes = false)

    override fun area(request: AreaRequest): String = """
        {"markers": [{"id": "42", "kind": "police", "lat": 52.2320, "lon": 21.0122, "confirmed": true}]}
    """
}
```

```xml
<service android:name=".MyPlugin" android:exported="true">
    <intent-filter>
        <action android:name="pl.unomaps.PLUGIN" />
    </intent-filter>
</service>
```

Methods run off the main thread, so they may use the network. The app's label is the name drivers see on its warnings.

## What you are asked

| Method | When | You get |
|---|---|---|
| `describe()` | on connecting | nothing |
| `area()` | at most every 10 s while driving, and along planned routes | map cells with their middles; the position only if the driver allowed it |
| `report()` | the driver reports something, allowed it, and you said `reports` | kind, place, bearing |
| `vote()` | the driver answers "still there?" about your marker, and you said `votes` | your marker's id, yes or no |

Planned routes are asked about in batches of up to 19 cells, never with the position. A plugin needs no map-cell library.

## The answer to `area()`

```json
{
  "markers": [{"id": "42", "kind": "jam", "lat": 52.23, "lon": 21.01, "bearing": 90, "road": "Marszałkowska",
               "confirmed": true, "end": [52.24, 21.01]}],
  "cameras": [{"id": "c1", "lat": 52.23, "lon": 21.02, "bearing": 180, "limit": 50, "red_light": false}],
  "sections": [{"id": "s1", "limit": 90, "length": 4200, "shape": [[52.23, 21.01], [52.27, 21.01]]}]
}
```

Everything but `id` and position is optional (a marker needs `kind`, a section `length` and `shape`).

- `bearing`: the direction of travel it concerns, in degrees from north.
- `road`: the road's name as written.
- `end`: where a stretch such as a jam ends.
- `length`: metres. `limit`: km/h.

**Kinds:** `police`, `police_unmarked`, `speed_camera` (a mobile one; fixed ones go in `cameras`), `crash`, `crash_major`,
`crash_pile_up`, `stopped_car`, `object`, `animal`, `pothole`, `ice`, `fog`, `flood`, `lane_blocked`, `road_closed`,
`jam`, `standstill`, and for lorries `low_bridge`, `weight_limit`, `no_trucks`, `parking_full`, `inspection`.

Other kinds are dropped without a word, `drone` included.

## Limits

| | |
|---|---|
| Time to answer | 5 s |
| Your last answer stands for | 2 min |
| Answer length | 200,000 characters |
| Markers and cameras together | 500 |
| Sections | 50, of at most 2,000 points |
| Marker id | 100 characters |
| Speed limit | 5 to 200 km/h, otherwise ignored |

Return the same `id` for the same thing each time. Cache your service's data: a slow answer is thrown away.

What a unoMaps node or the map already says wins over your marker of the same thing.

## Settings and login

Set `settings` in `describe()` to the class name of an exported activity. The Plugins page opens it. Put your login and
options there.

## Looking after your users

- `UnoPluginService` answers only the package `pl.unomaps`. That is a check of the name, not of who signed it. If your
  service holds credentials or private data, also check the caller's signing certificate.
- Do not log positions.
- Use another service's data only as its terms allow.
- Sign updates with the same key, or unoMaps switches your plugin off.
