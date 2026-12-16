# glucowatch-extra

The parts of [GlucoWatch](https://github.com/GlucoseDAO/glucowatch)'s full build that F-Droid's build must not carry
(GlucoWatch D17): an updater that downloads from GitHub releases, and later the bridge to Garmin's closed SDK.

These are Android libraries built **inside GlucoWatch's own build**: GlucoWatch pins a commit of this repository in
`extra.lock`, fetches it into its gitignored `extra/` with `uv run scripts/fetch_extra.py`, and includes the
libraries through lines marked `// full-only`. They depend only on GlucoWatch's `:extras-api` seams, never on the
app. GlucoWatch's F-Droid commit is generated from the release commit with those lines removed.

| Library | What it does |
|---|---|
| `garmin` | The phone's link to the gluco-garmin watch app over Garmin's Connect IQ Mobile SDK (closed, from Maven Central): sends the watch link's snapshot on fresh data and takes the watch's requests and acknowledgements. |
| `samsung-sensor` | On a Galaxy watch: records beat-to-beat intervals at night (22:00 to 10:00, while worn, setting **Night beats**) with Samsung's Health Sensor SDK, for the phone's morning HRV card (GlucoWatch D43). The watch app sends the batches to the phone over its link. Needs Samsung's SDK at build time, see below. |
| `watch-updater` | On the watch: takes the watch app and face the paired phone offers, checks them, and installs both in one Android session after one tap. |
| `updater` | Checks GitHub's latest GlucoWatch release once a day and from About. It downloads the full phone APK, checks that it is the same app, newer, signed with the same key and marked as the full build, then lets Android ask the person to install it. **Install on watch** (About) puts the full watch app and the face of the phone's own release on a watch over its Wireless debugging: it pairs with the watch's six-digit code, checks both packages (right package, GlucoWatch's release key) and installs them. Its ADB client is libadb-android with spake2-java, copied unmodified (`updater/third_party/README.md`). |

## Samsung's Health Sensor SDK (`samsung-sensor`)

Samsung publishes the SDK (`samsung-health-sensor-api-1.4.1.aar`) only as a download under its own licence, and that
licence does not let this repository carry it: **never commit the AAR**, here or in GlucoWatch. A full build of the
watch app needs a copy on the build machine. The module reads it from, in order:

1. the Gradle property `samsungSensorAar` (`-PsamsungSensorAar=/path/to/samsung-health-sensor-api-1.4.1.aar`),
2. the environment variable `SAMSUNG_SENSOR_AAR`,
3. `samsung-sensor/libs/samsung-health-sensor-api-1.4.1.aar` (the folder is gitignored).

GlucoWatch's settings include this module only when one of them holds the file. Without it the full build still
succeeds, with a Gradle warning naming the three places, and has no night beats: the watch then shows no Night beats
setting. The free build never includes this module. Give the property or variable as an absolute path.

On the watch, the SDK works only with Samsung's Health Platform: an app whose package and signing key Samsung has not
registered gets `SDK_POLICY_ERROR` unless the platform's developer mode is on (watch Settings, Apps, Health Platform or
Health Sensor Service: tap its title about ten times, then turn on Developer mode). Samsung requires partner approval
before an app using the SDK is distributed. The watch shows the error on the Night beats line in Settings.

Apache-2.0, as GlucoWatch (Samsung's SDK keeps its own licence and is not part of this repository).
