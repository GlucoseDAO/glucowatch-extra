package io.github.antonkulaga.glucowatch.extra.updater

import io.github.antonkulaga.glucowatch.extra.updater.InstallForm.Field
import io.github.antonkulaga.glucowatch.extra.updater.InstallForm.Missing
import io.github.antonkulaga.glucowatch.extra.updater.InstallForm.Ready
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InstallFormTest {
    @Test fun `the owner's case - code and address without the pairing port - names the pairing port`() {
        val read = InstallForm.read("665762", "192.168.1.222", "", "35311")
        assertEquals(Field.PAIR_PORT, (read as Missing).field)
    }

    @Test fun `code with the pairing port in its own field`() {
        assertEquals(Ready("192.168.1.222", 41234, "665762", 35311), InstallForm.read("665762", "192.168.1.222", "41234", "35311"))
    }

    @Test fun `an address pasted with the pairing port still pairs`() {
        assertEquals(Ready("192.168.1.42", 37155, "123456", 0), InstallForm.read("123456", " 192.168.1.42:37155 ", "", ""))
    }

    @Test fun `already paired - a port pasted with the address is the debugging port`() {
        assertEquals(Ready("192.168.1.42", 0, "", 40001), InstallForm.read("", "192.168.1.42:40001", "", ""))
        assertEquals(Ready("192.168.1.42", 0, "", 0), InstallForm.read("", "192.168.1.42", "", ""))
    }

    @Test fun `with its own pairing port, a port pasted with the address is the debugging port`() {
        assertEquals(Ready("192.0.2.2", 41111, "123456", 42222), InstallForm.read("123456", "192.0.2.2:42222", "41111", ""))
        assertEquals(Ready("192.0.2.2", 41111, "123456", 43333), InstallForm.read("123456", "192.0.2.2:42222", "41111", "43333"))
    }

    @Test fun `a pairing port without a code names the code`() {
        assertEquals(Field.CODE, (InstallForm.read("", "192.0.2.2", "41111", "") as Missing).field)
    }

    @Test fun `each wrong field is named`() {
        assertEquals(Field.ADDRESS, (InstallForm.read("123456", "", "1", "") as Missing).field)
        assertEquals(Field.CODE, (InstallForm.read("12345", "10.0.0.2", "37155", "") as Missing).field)
        assertEquals(Field.CODE, (InstallForm.read("12a456", "10.0.0.2", "37155", "") as Missing).field)
        assertEquals(Field.CONNECT_PORT, (InstallForm.read("", "10.0.0.2", "", "70000") as Missing).field)
        assertEquals(Field.PAIR_PORT, (InstallForm.read("123456", "10.0.0.2", "x", "") as Missing).field)
    }

    @Test fun `the watch line compares codes with this phone's`() {
        val now = 1_000_000_000L
        assertTrue(InstallForm.watchLine(null, 0, now, 38, "0.1.33").startsWith("This phone has no report"))
        assertEquals("On the watch, as it reported 5 min ago: GlucoWatch older than 0.1.33, face not installed.",
            InstallForm.watchLine(mapOf(WatchPackages.APP to 37L), now - 5 * 60_000L, now, 38, "0.1.33"))
        assertEquals("On the watch, as it reported 3 h ago: GlucoWatch 0.1.33, face 0.1.33.",
            InstallForm.watchLine(mapOf(WatchPackages.APP to 38L, WatchPackages.FACE to 38L), now - 3 * 3_600_000L, now, 38, "0.1.33"))
    }
}
