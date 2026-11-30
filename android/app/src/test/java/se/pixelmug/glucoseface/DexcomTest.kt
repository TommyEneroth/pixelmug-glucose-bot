package se.pixelmug.glucoseface

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DexcomTest {
    @Test fun readsBothDateFormats() {
        assertEquals(1796063701235L, Dexcom.parseWt("Date(1796063701235)"))          // since late 2026
        assertEquals(1699999999999L, Dexcom.parseWt("/Date(1699999999999+0000)/"))   // before
        assertNull(Dexcom.parseWt("garbage"))
        assertNull(Dexcom.parseWt(null))
    }
}
