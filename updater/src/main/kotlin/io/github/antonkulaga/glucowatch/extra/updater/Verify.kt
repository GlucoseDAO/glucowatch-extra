package io.github.antonkulaga.glucowatch.extra.updater

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import io.github.antonkulaga.glucowatch.extras.PhoneExtras
import java.io.File
import java.security.MessageDigest

/**
 * Whether a downloaded APK may replace this app. Everything is read from the APK itself, which its signature
 * covers: the same package, a newer version, signed by the same certificate as the installed app, and marked as the
 * full build. A file from the release's own checksum list cannot prove any of this, since both builds share a key.
 */
internal object Verify {
    fun problem(context: Context, apk: File): String? {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return "The download is not an app"
        val installed = pm.getPackageInfo(context.packageName, flags)
        return when {
            archive.packageName != context.packageName -> "The download is another app (${archive.packageName})"
            archive.longVersionCode <= installed.longVersionCode -> "The download is not newer than this version"
            certificates(archive).isEmpty() || certificates(archive) != certificates(installed) -> "The download is not signed by GlucoWatch's key"
            archive.applicationInfo?.metaData?.getString(PhoneExtras.CHANNEL_META) != "full" -> "The download is not the full build"
            else -> null
        }
    }

    fun signers(info: PackageInfo): Set<String> = certificates(info)

    private fun certificates(info: PackageInfo): Set<String> {
        val signing = info.signingInfo ?: return emptySet()
        val chain = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        return chain.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }
}
