# ServiceLoader finds the bridge by name, and the Connect IQ SDK keeps its own classes.
-keep class io.github.antonkulaga.glucowatch.extra.garmin.GarminBridge { <init>(); }
-keep class com.garmin.android.connectiq.** { *; }
-dontwarn com.garmin.**
