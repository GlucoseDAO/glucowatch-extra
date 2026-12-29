package io.github.antonkulaga.glucowatch.extra.updater

/**
 * One count for everything an update fetches (the phone app, the watch app, the face): the person asked for one
 * download, so the number goes from 0 to 100 once and never back. [sizes] are the files' sizes as GitHub lists them; with one unknown
 * there is no honest percentage, and the megabytes so far are said instead. Tells [say] a line only when it changed.
 */
internal class PackageProgress(private val what: String, sizes: List<Long?>, private val say: (String) -> Unit) {
    private val total = sizes.takeIf { it.isNotEmpty() && it.all { size -> size != null && size > 0 } }?.sumOf { it!! }
    private var before = 0L
    private var current = 0L
    private var last: String? = null

    /** [bytes] of the file being fetched now are here. A fetch that starts again counts from its own start, not down. */
    fun at(bytes: Long) { current = maxOf(current, bytes); tell() }

    /** The file being fetched is complete; the next one is counted on top of it. */
    fun next() { before += current; current = 0; tell() }

    private fun tell() {
        val done = before + current
        val line = if (total != null) "Downloading $what… ${(done * 100 / total).coerceAtMost(100)} %" else "Downloading $what… ${done / 1_000_000} MB"
        if (line != last) { last = line; say(line) }
    }
}
