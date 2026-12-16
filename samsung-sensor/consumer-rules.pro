# ServiceLoader finds the recorder by name: keep it and its constructor in a minified app.
-keep class io.github.antonkulaga.glucowatch.extra.samsungsensor.SamsungBeats { <init>(); }
-keep interface io.github.antonkulaga.glucowatch.extras.BeatSource { *; }
# Samsung's SDK binds to the Health Platform over AIDL and reads its values by key: keep it whole.
-keep class com.samsung.android.service.health.tracking.** { *; }
-dontwarn com.samsung.android.service.health.tracking.**
