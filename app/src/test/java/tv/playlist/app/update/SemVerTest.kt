package tv.playlist.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {
    private fun cmp(a: String, b: String) = SemVer.parse(a)!!.compareTo(SemVer.parse(b)!!).let { if (it < 0) -1 else if (it > 0) 1 else 0 }

    @Test fun ordersPatchAndMinor() {
        assertEquals(-1, cmp("1.2.2", "1.3.0"))
        assertEquals(0, cmp("1.3.0", "1.3.0"))
        assertEquals(1, cmp("1.10.0", "1.9.0"))
        assertEquals(1, cmp("2.0.0", "1.99.99"))
        assertEquals(-1, cmp("1.3.0", "1.3.1"))
    }

    @Test fun stripsLeadingV() {
        assertEquals(0, cmp("v1.3.0", "1.3.0"))
        assertEquals(0, cmp("V1.3.0", "v1.3.0"))
        assertTrue(SemVer.isNewer("v1.3.0", "1.2.2"))
    }

    @Test fun handlesPreRelease() {
        assertEquals(-1, cmp("v1.3.0-rc1", "1.3.0"))
        assertEquals(1, cmp("1.3.0", "1.3.0-rc.2"))
        assertEquals(-1, cmp("1.3.0-rc1", "1.3.0-rc2"))
        assertEquals(-1, cmp("1.3.0-rc.2", "1.3.0-rc.10"))
        assertEquals(-1, cmp("1.3.0-alpha", "1.3.0-beta"))
        assertEquals(0, cmp("1.3.0+7", "1.3.0"))
        assertFalse(SemVer.isNewer("v1.3.0-rc1", "1.3.0"))
        assertTrue(SemVer.isNewer("v1.3.0", "1.3.0-rc1"))
    }

    @Test fun missingPartsAreZero() {
        assertEquals(0, cmp("1.3", "1.3.0"))
        assertEquals(0, cmp("2", "2.0.0"))
    }

    @Test fun rejectsGarbage() {
        assertNull(SemVer.parse(""))
        assertNull(SemVer.parse(null))
        assertNull(SemVer.parse("latest"))
        assertNull(SemVer.parse("1.2.3.4"))
        assertFalse(SemVer.isNewer("latest", "1.0.0"))
    }
}
