# ServiceLoader finds the updater by name: keep it and its constructor in a minified app.
-keep class io.github.antonkulaga.glucowatch.extra.updater.GitHubUpdates { <init>(); }
-keep interface io.github.antonkulaga.glucowatch.extras.PhoneExtra { *; }
# Install on watch: the ADB client finds Conscrypt by reflection (SslUtils, PairingConnectionCtx).
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
