package io.github.antonkulaga.glucowatch.extra.updater

/**
 * What Install on watch reads from its four fields, with no Android types so it can be tested. The fields follow the
 * watch's two screens: Pair new device shows the code and an address with the pairing port; the main Wireless
 * debugging screen shows the address with the debugging port. A field that is missing or wrong is named, so the
 * screen can mark that field instead of writing a line under the button (the owner, 2026-12-13: a tap that said
 * nothing he could see, with the pairing port left out).
 */
internal object InstallForm {
    enum class Field { CODE, ADDRESS, PAIR_PORT, CONNECT_PORT }
    /** The watch packages the report names, as WatchPackages keeps them. */
    const val APP = "io.github.antonkulaga.glucowatch"
    const val FACE = "io.github.antonkulaga.glucowatch.watchface"

    sealed interface Reading
    data class Ready(val host: String, val pairPort: Int, val pin: String, val connectPort: Int) : Reading
    data class Missing(val field: Field, val message: String) : Reading

    private fun port(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    fun read(code: String, address: String, pairPort: String, connectPort: String): Reading {
        val typed = address.trim()
        val host = typed.substringBeforeLast(':', typed).trim()
        // An address pasted with its port ("192.168.1.42:37155") still works: the port goes where it belongs.
        val portInAddress = typed.substringAfterLast(':', "").takeIf { ':' in typed }?.let(::port)
        val pin = code.trim()
        if (host.isEmpty()) return Missing(Field.ADDRESS, "Type the watch's IP address.")
        if (pin.isNotEmpty() && (pin.length != 6 || pin.any { !it.isDigit() })) return Missing(Field.CODE, "The pairing code has six digits.")
        if (connectPort.isNotBlank() && port(connectPort) == null) return Missing(Field.CONNECT_PORT, "A port is a number up to 65535.")
        if (pairPort.isNotBlank() && port(pairPort) == null) return Missing(Field.PAIR_PORT, "A port is a number up to 65535.")
        if (pin.isEmpty() && pairPort.isNotBlank())
            return Missing(Field.CODE, "Type the pairing code shown with the pairing port, or clear the pairing port.")
        // A port pasted with the address is the pairing port only when a code came without its own pairing port.
        val pastedIsPairing = pin.isNotEmpty() && pairPort.isBlank()
        val pairing = port(pairPort) ?: if (pastedIsPairing) portInAddress else null
        if (pin.isNotEmpty() && pairing == null)
            return Missing(Field.PAIR_PORT, "Type the pairing port: on Pair new device, the number after the colon under the code.")
        // Otherwise it is the debugging port, unless that field says another.
        val connecting = port(connectPort) ?: if (!pastedIsPairing) portInAddress else null
        return Ready(host, pairing ?: 0, pin, connecting ?: 0)
    }

    /**
     * One line on what the paired watch last said it runs, against this phone's release: the watch reports version
     * codes, so a version name is given only where the codes match this phone's. [installed] null: it never reported.
     */
    fun watchLine(installed: Map<String, Long>?, seenMillis: Long, nowMillis: Long, mineCode: Long, mineName: String): String {
        if (installed == null) return "This phone has no report from the watch yet. GlucoWatch on the watch sends one once it is paired " +
            "with this phone (Settings › Phone)."
        fun state(pkg: String, name: String) = when (val code = installed[pkg]) {
            null -> "$name not installed"
            mineCode -> "$name $mineName"
            in Long.MIN_VALUE until mineCode -> "$name older than $mineName"
            else -> "$name newer than this phone's $mineName"
        }
        val minutes = ((nowMillis - seenMillis) / 60_000L).coerceAtLeast(0)
        val age = when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 48 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
        return "On the watch, as it reported $age: ${state(APP, "GlucoWatch")}, ${state(FACE, "face")}."
    }
}
