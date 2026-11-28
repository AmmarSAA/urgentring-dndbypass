package com.dndbypass.urgentring.locationshare

import com.dndbypass.urgentring.screening.CallSource
import com.dndbypass.urgentring.screening.MissKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoLocationWorkerInputTest {

    private val whatsApp = AutoLocationWorker.Input(
        callKey = "wa:+923001234567@1700000000000",
        normalizedNumber = "+923001234567",
        replyNumber = "+923001234567",
        subscriptionId = null,
        kind = MissKind.MISSED,
        ringMillis = 21_000L,
        missedAtMillis = 1_700_000_030_000L,
        source = CallSource.WHATSAPP
    )

    @Test
    fun roundTrip_keepsEveryField_includingSource() {
        assertEquals(whatsApp, AutoLocationWorker.Input.fromValues(whatsApp.toValues()))
        val sim = whatsApp.copy(callKey = "+923001234567@1", subscriptionId = 2, source = CallSource.SIM, kind = MissKind.UNCERTAIN_WAITING_CALL)
        assertEquals(sim, AutoLocationWorker.Input.fromValues(sim.toValues()))
    }

    @Test
    fun workQueuedByAnOlderBuild_withoutSource_isAPhoneCall() {
        val old = whatsApp.toValues() - "source"
        assertEquals(CallSource.SIM, AutoLocationWorker.Input.fromValues(old)?.source)
    }

    @Test
    fun unknownSource_fallsBackToPhoneCall() {
        val odd = whatsApp.toValues() + ("source" to "CARRIER_PIGEON")
        assertEquals(CallSource.SIM, AutoLocationWorker.Input.fromValues(odd)?.source)
    }

    @Test
    fun missingCallKeyOrKind_isRejected() {
        assertNull(AutoLocationWorker.Input.fromValues(whatsApp.toValues() - "call_key"))
        assertNull(AutoLocationWorker.Input.fromValues(whatsApp.toValues() + ("kind" to "NOPE")))
    }
}
