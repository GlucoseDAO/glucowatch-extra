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
| `watch-updater` | On the watch: takes the watch app and face the paired phone offers, checks them, and installs both in one Android session after one tap. |
| `updater` | Checks GitHub's latest GlucoWatch release once a day and from About. It downloads the full phone APK, checks that it is the same app, newer, signed with the same key and marked as the full build, then lets Android ask the person to install it. **Install on watch** (About) puts the full watch app and the face of the phone's own release on a watch over its Wireless debugging: it pairs with the watch's six-digit code, checks both packages (right package, GlucoWatch's release key) and installs them. Its ADB client is libadb-android with spake2-java, copied unmodified (`updater/third_party/README.md`). |

Apache-2.0, as GlucoWatch.
