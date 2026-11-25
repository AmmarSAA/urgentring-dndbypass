package com.dndbypass.urgentring.locationshare

import com.dndbypass.urgentring.locationshare.SmsDeliveryStatus.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class SmsDeliveryStatusTest {
    @Test
    fun completed_0x00to0x1F_isDelivered() {
        assertEquals(Result.DELIVERED, SmsDeliveryStatus.classify("3gpp", 0x00))
        assertEquals(Result.DELIVERED, SmsDeliveryStatus.classify("3gpp", 0x02))
        assertEquals(Result.DELIVERED, SmsDeliveryStatus.classify("3gpp", 0x1F))
    }

    @Test
    fun temporaryErrorStillTrying_0x20to0x3F_isPending() {
        assertEquals(Result.PENDING, SmsDeliveryStatus.classify("3gpp", 0x20))
        assertEquals(Result.PENDING, SmsDeliveryStatus.classify("3gpp", 0x25))
        assertEquals(Result.PENDING, SmsDeliveryStatus.classify("3gpp", 0x3F))
    }

    @Test
    fun permanentOrGivenUp_0x40andAbove_isFailed() {
        assertEquals(Result.FAILED, SmsDeliveryStatus.classify("3gpp", 0x40))
        assertEquals(Result.FAILED, SmsDeliveryStatus.classify("3gpp", 0x60))
        assertEquals(Result.FAILED, SmsDeliveryStatus.classify("3gpp", 0x7F))
    }

    @Test
    fun otherFormats_countAsDelivered() {
        assertEquals(Result.DELIVERED, SmsDeliveryStatus.classify("3gpp2", 0x40))
        assertEquals(Result.DELIVERED, SmsDeliveryStatus.classify(null, 0x40))
    }
}
