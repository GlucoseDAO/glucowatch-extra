# ServiceLoader finds the watch updater by name: keep it and its constructor in a minified app.
-keep class io.github.antonkulaga.glucowatch.extra.watchupdater.WatchUpdates { <init>(); }
-keep interface io.github.antonkulaga.glucowatch.extras.WatchExtra { *; }
