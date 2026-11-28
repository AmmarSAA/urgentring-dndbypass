package com.dndbypass.urgentring.locationshare.family.v2

import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.AUTO_SMS
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.FAMILY_PUSH
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.TAP_TO_SEND
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType.WHATSAPP_SERVER
import org.junit.Assert.assertEquals
import org.junit.Test

class FamilyMembersTest {
    @Test
    fun defaults_appUserInApp_elseWhatsAppIfThePlanHasIt_elseTap() {
        assertEquals(setOf(FAMILY_PUSH), FamilyMembers.defaultChannels(isAppUser = true, whatsAppUsable = true))
        assertEquals(setOf(FAMILY_PUSH), FamilyMembers.defaultChannels(isAppUser = true, whatsAppUsable = false))
        assertEquals(setOf(WHATSAPP_SERVER), FamilyMembers.defaultChannels(isAppUser = false, whatsAppUsable = true))
        assertEquals(setOf(TAP_TO_SEND), FamilyMembers.defaultChannels(isAppUser = false, whatsAppUsable = false))
    }

    @Test
    fun merging_keepsWhatTheyHad() {
        assertEquals(setOf(FAMILY_PUSH), FamilyMembers.mergedChannels(null, setOf(FAMILY_PUSH)))
        assertEquals(setOf(AUTO_SMS, FAMILY_PUSH), FamilyMembers.mergedChannels(setOf(AUTO_SMS), setOf(FAMILY_PUSH)))
        // A tap-only default doesn't add a prompt next to an automatic way they already have.
        assertEquals(setOf(AUTO_SMS), FamilyMembers.mergedChannels(setOf(AUTO_SMS), setOf(TAP_TO_SEND)))
        assertEquals(setOf(TAP_TO_SEND), FamilyMembers.mergedChannels(setOf(TAP_TO_SEND), setOf(TAP_TO_SEND)))
    }

    @Test
    fun acceptingARequest_addsInApp_andKeepsTheRest() {
        assertEquals(setOf(FAMILY_PUSH), FamilyMembers.acceptedChannels(null))
        assertEquals(setOf(TAP_TO_SEND, FAMILY_PUSH), FamilyMembers.acceptedChannels(setOf(TAP_TO_SEND)))
        assertEquals(setOf(WHATSAPP_SERVER, FAMILY_PUSH), FamilyMembers.acceptedChannels(setOf(WHATSAPP_SERVER)))
    }

    @Test
    fun status_qrWins_thenDirectory() {
        assertEquals(FamilyMembers.MemberStatus.QR_PAIRED, FamilyMembers.status(qrPaired = true, lookedUp = true, isAppUser = false))
        assertEquals(FamilyMembers.MemberStatus.APP_USER, FamilyMembers.status(qrPaired = false, lookedUp = true, isAppUser = true))
        assertEquals(FamilyMembers.MemberStatus.NOT_APP_USER, FamilyMembers.status(qrPaired = false, lookedUp = true, isAppUser = false))
        assertEquals(FamilyMembers.MemberStatus.UNKNOWN, FamilyMembers.status(qrPaired = false, lookedUp = false, isAppUser = false))
    }
}
