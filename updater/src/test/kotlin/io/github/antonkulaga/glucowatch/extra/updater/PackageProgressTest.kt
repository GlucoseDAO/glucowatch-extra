package io.github.antonkulaga.glucowatch.extra.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PackageProgressTest {
    private val lines = mutableListOf<String>()
    private fun percents() = lines.map { Regex("(\\d+) %").find(it)!!.groupValues[1].toInt() }

    @Test fun `three files are one download from 0 to 100`() {
        val sizes = listOf(60_000_000L, 30_000_000L, 10_000_000L)
        val progress = PackageProgress("GlucoWatch 0.1.50", sizes) { lines += it }
        for (size in sizes) { for (part in 0..100) progress.at(size * part / 100); progress.next() }
        assertEquals("Downloading GlucoWatch 0.1.50… 0 %", lines.first())
        assertEquals("Downloading GlucoWatch 0.1.50… 100 %", lines.last())
        assertEquals((0..100).toList(), percents())
    }

    @Test fun `it never goes back`() {
        val progress = PackageProgress("it", listOf(100L, 100L)) { lines += it }
        progress.at(80); progress.at(10); progress.next(); progress.at(0); progress.at(100); progress.next()
        assertTrue(percents().zipWithNext().all { (a, b) -> b > a }, lines.toString())
    }

    @Test fun `more bytes than GitHub listed still end at 100`() {
        val progress = PackageProgress("it", listOf(100L)) { lines += it }
        progress.at(140); progress.next()
        assertEquals(listOf(100), percents())
    }

    @Test fun `one unknown size gives megabytes for the whole`() {
        val progress = PackageProgress("it", listOf(5_000_000L, null)) { lines += it }
        progress.at(5_000_000); progress.next(); progress.at(2_000_000); progress.next()
        assertEquals(listOf("Downloading it… 5 MB", "Downloading it… 7 MB"), lines)
    }
}
