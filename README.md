# glucowatch-extra

The parts of [GlucoWatch](https://github.com/GlucoseDAO/glucowatch)'s full build that F-Droid's build must not carry
(GlucoWatch D17): an updater that downloads from GitHub releases, and later the bridge to Garmin's closed SDK.

These are Android libraries built **inside GlucoWatch's own build**: GlucoWatch pins a commit of this repository in
`extra.lock`, fetches it into its gitignored `extra/` with `uv run scripts/fetch_extra.py`, and includes the
libraries through lines marked `// full-only`. They depend only on GlucoWatch's `:extras-api` seams, never on the
app. GlucoWatch's F-Droid commit is generated from the release commit with those lines removed.

| Library | What it does |
|---|---|
| `updater` | Checks GitHub's latest GlucoWatch release once a day and from About. It downloads the full phone APK, checks that it is the same app, newer, signed with the same key and marked as the full build, then lets Android ask the person to install it. |

Apache-2.0, as GlucoWatch.
