package io.github.antonkulaga.glucowatch.extra.updater

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * What GitHub says the latest GlucoWatch release is. Read from the public API with no account; nothing about the phone
 * or the person is sent. Only a release that is published (not a draft, not a pre-release) counts.
 */
internal data class Release(val tag: String, val version: String, val notesUrl: String, val assets: Map<String, String>,
                            /** The assets' sizes in bytes, by address; one GitHub did not say is missing. */
                            val sizes: Map<String, Long> = emptyMap()) {
    /** The full build's phone APK of this release, by its exact name, or null when the release has none. */
    fun phoneApk(): String? = assets["glucowatch-phone-full-$version.apk"]

    companion object {
        const val API = "https://api.github.com/repos/GlucoseDAO/glucowatch/releases/latest"

        /** The version a release tag names: `v0.1.27` (the release, tagged on the F-Droid commit) or `full-v0.1.27`. */
        fun version(tag: String): String = tag.removePrefix("full-").removePrefix("v")

        /**
         * Where the latest release is read: GitHub, always, in a release build. A debuggable build may be pointed at a
         * test server by a file `files/release-api.txt` (written with `adb shell run-as`), for the emulator check of an
         * update; a release build never reads it.
         */
        fun address(context: android.content.Context): String {
            if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return API
            return context.filesDir.resolve("release-api.txt").takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null } ?: API
        }

        fun sizes(assets: org.json.JSONArray): Map<String, Long> = (0 until assets.length()).mapNotNull { i ->
            assets.getJSONObject(i).let { asset -> asset.optLong("size").takeIf { it > 0 }?.let { asset.getString("browser_download_url") to it } }
        }.toMap()

        fun latest(api: String = API): Release {
            val connection = URL(api).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000; connection.readTimeout = 30_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "GlucoWatch-updater")
            try {
                if (connection.responseCode != 200) throw IllegalStateException("GitHub answered ${connection.responseCode}")
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                require(!json.optBoolean("draft") && !json.optBoolean("prerelease")) { "The latest release is not published" }
                val tag = json.getString("tag_name")
                val list = json.getJSONArray("assets")
                val assets = (0 until list.length()).associate { i ->
                    list.getJSONObject(i).let { it.getString("name") to it.getString("browser_download_url") }
                }
                return Release(tag, version(tag), json.optString("html_url"), assets, sizes(list))
            } finally { connection.disconnect() }
        }
    }
}
