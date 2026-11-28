package com.dndbypass.urgentring.permissions

import com.dndbypass.urgentring.permissions.OemCompat.OpState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemCompatTest {

    @Test
    fun xiaomiFamily_anyCase_isDetected() {
        assertTrue(OemCompat.isXiaomiFamily("Xiaomi", "Redmi"))
        assertTrue(OemCompat.isXiaomiFamily("XIAOMI", null))
        assertTrue(OemCompat.isXiaomiFamily(null, "redmi"))
        assertTrue(OemCompat.isXiaomiFamily("Xiaomi", "POCO"))
        assertTrue(OemCompat.isXiaomiFamily("unknown", "Poco"))
        assertTrue(OemCompat.isXiaomiFamily(" xiaomi ", ""))
    }

    @Test
    fun otherPhones_areNotXiaomi() {
        assertFalse(OemCompat.isXiaomiFamily("samsung", "samsung"))
        assertFalse(OemCompat.isXiaomiFamily("Google", "google"))
        assertFalse(OemCompat.isXiaomiFamily("OnePlus", "OnePlus"))
        assertFalse(OemCompat.isXiaomiFamily(null, null))
        assertFalse(OemCompat.isXiaomiFamily("", ""))
        // Substrings don't count.
        assertFalse(OemCompat.isXiaomiFamily("notxiaomi", "redmibook"))
    }

    @Test
    fun opMode_mapsToState() {
        assertEquals(OpState.ALLOWED, OemCompat.opStateForMode(0)) // MODE_ALLOWED
        assertEquals(OpState.DENIED, OemCompat.opStateForMode(1)) // MODE_IGNORED
        assertEquals(OpState.DENIED, OemCompat.opStateForMode(2)) // MODE_ERRORED
        assertEquals(OpState.UNKNOWN, OemCompat.opStateForMode(3)) // MODE_DEFAULT
        assertEquals(OpState.UNKNOWN, OemCompat.opStateForMode(5)) // MIUI "ask"
        assertEquals(OpState.UNKNOWN, OemCompat.opStateForMode(null)) // couldn't read
    }

    @Test
    fun combine_deniedWins_thenAllAllowed_elseUnknown() {
        assertEquals(OpState.DENIED, OemCompat.combine(OpState.ALLOWED, OpState.DENIED))
        assertEquals(OpState.DENIED, OemCompat.combine(OpState.UNKNOWN, OpState.DENIED))
        assertEquals(OpState.ALLOWED, OemCompat.combine(OpState.ALLOWED, OpState.ALLOWED))
        assertEquals(OpState.UNKNOWN, OemCompat.combine(OpState.ALLOWED, OpState.UNKNOWN))
        assertEquals(OpState.UNKNOWN, OemCompat.combine())
    }
}
