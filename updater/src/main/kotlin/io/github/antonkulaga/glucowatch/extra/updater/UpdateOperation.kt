package io.github.antonkulaga.glucowatch.extra.updater

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The one update that may run in this app process at a time, whatever happens to the screen that started it (turned,
 * closed, opened twice). Each attempt downloads into a file of its own, so a second attempt can never replace or
 * delete the file the first one verified and hands to Android.
 */
internal object UpdateOperation {
    private val running = AtomicBoolean(false)
    /** What the update screen shows when it is opened again while an update runs, or after one ended. */
    @Volatile var status: String? = null
    @Volatile var session: Int = -1
    /** The checked phone update, waiting for the watch to take its packages first. */
    @Volatile var pendingPhone: java.io.File? = null

    fun begin(): Boolean = running.compareAndSet(false, true)

    fun end(message: String?) { status = message; session = -1; pendingPhone = null; running.set(false) }

    val busy get() = running.get()

    fun newFile(context: Context): File {
        context.cacheDir.listFiles { f -> f.name.startsWith("update-") && f.name.endsWith(".apk") }?.forEach { it.delete() }
        return File(context.cacheDir, "update-${System.nanoTime()}.apk")
    }

    /** Ends an Android install session that will not complete (refused, cancelled, failed), and its file. */
    fun abandon(context: Context, message: String?) {
        if (session >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(session) }
        context.cacheDir.listFiles { f -> f.name.startsWith("update-") }?.forEach { it.delete() }
        end(message)
    }
}
