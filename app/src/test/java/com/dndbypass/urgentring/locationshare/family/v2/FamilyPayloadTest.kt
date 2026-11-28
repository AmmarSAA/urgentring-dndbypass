package com.dndbypass.urgentring.locationshare.family.v2

import com.dndbypass.urgentring.locationshare.channel.LocationFix
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyPayloadTest {
    private val id = FamilyPayload.newId()

    private fun location(lat: Double = 51.50735, lng: Double = -0.12776) = FamilyPayload(
        kind = FamilyPayload.Kind.LOCATION,
        id = id,
        atMillis = 1_764_590_000_000L,
        from = "+447700900321",
        to = "+447700900123",
        name = "Alex",
        location = LocationFix(lat, lng, 12.5f, 1_764_589_990_000L),
        call = FamilyPayload.CALL_WHATSAPP
    )

    private fun json(payload: FamilyPayload) = JSONObject(String(FamilyPayload.encode(payload), Charsets.UTF_8))

    private fun mutate(payload: FamilyPayload, change: JSONObject.() -> Unit): ByteArray =
        json(payload).apply(change).toString().toByteArray()

    @Test
    fun locationRoundTrip() {
        val decoded = FamilyPayload.decode(FamilyPayload.encode(location()))
        assertEquals(location(), decoded)
    }

    @Test
    fun addRequestAndResponseRoundTrip() {
        val request = FamilyPayload(
            kind = FamilyPayload.Kind.ADD_REQUEST,
            id = id,
            atMillis = 1_000L,
            from = "+15551234567",
            to = "+447700900123",
            name = "Sam",
            req = FamilyPayload.newId(),
            message = "Hi, it's Sam"
        )
        assertEquals(request, FamilyPayload.decode(FamilyPayload.encode(request)))
        val response = FamilyPayload(
            kind = FamilyPayload.Kind.ADD_RESPONSE,
            id = id,
            atMillis = 2_000L,
            from = "+447700900123",
            to = "+15551234567",
            req = "req_abcdefghijklmnop",
            decision = FamilyPayload.DECISION_ACCEPT
        )
        assertEquals(response, FamilyPayload.decode(FamilyPayload.encode(response)))
    }

    @Test
    fun paddedToA256ByteBoundary_soTheKindDoesntShow() {
        val sizes = listOf(
            FamilyPayload.encode(location()).size,
            FamilyPayload.encode(location().copy(kind = FamilyPayload.Kind.ADD_RESPONSE, location = null, call = null, req = "abcdefgh", decision = "accept")).size
        )
        sizes.forEach { assertEquals(0, it % FamilyPayload.PAD_BLOCK) }
        assertEquals(sizes[0], sizes[1])
        // Still valid JSON with the filler field.
        assertTrue(json(location()).has("p"))
    }

    @Test
    fun pad_exactBoundaries() {
        for (length in 2..600) {
            val body = "{\"a\":\"" + "x".repeat(length) + "\"}"
            val padded = FamilyPayload.pad(body)
            assertEquals(0, padded.size % FamilyPayload.PAD_BLOCK)
            assertNotNull(JSONObject(String(padded)))
        }
    }

    @Test
    fun rejectsOutOfRangeCoordinates() {
        assertNull(FamilyPayload.decode(FamilyPayload.encode(location(lat = 91.0))))
        assertNull(FamilyPayload.decode(FamilyPayload.encode(location(lng = -180.5))))
        assertNull(FamilyPayload.decode(mutate(location()) { remove("loc") }))
    }

    @Test
    fun rejectsUnknownVersionKindOrMissingAddresses() {
        assertNull(FamilyPayload.decode(mutate(location()) { put("v", 3) }))
        assertNull(FamilyPayload.decode(mutate(location()) { put("kind", "chat") }))
        assertNull(FamilyPayload.decode(mutate(location()) { remove("to") }))
        assertNull(FamilyPayload.decode(mutate(location()) { put("from", "0044 7700") }))
        assertNull(FamilyPayload.decode(mutate(location()) { put("id", "short") }))
        assertNull(FamilyPayload.decode(mutate(location()) { put("at", -1) }))
    }

    @Test
    fun rejectsOversizedFields() {
        assertNull(FamilyPayload.decode(mutate(location()) { put("name", "n".repeat(FamilyPayload.MAX_NAME_LENGTH + 1)) }))
        assertNull(FamilyPayload.decode(mutate(location()) { put("msg", "m".repeat(FamilyPayload.MAX_MESSAGE_LENGTH + 1)) }))
        assertNull(FamilyPayload.decode(ByteArray(2000) { 'a'.code.toByte() }))
        assertNull(FamilyPayload.decode(ByteArray(0)))
        assertNull(FamilyPayload.decode("not json".toByteArray()))
    }

    @Test
    fun requestsNeedTheirNonce_andResponsesMustAccept() {
        val request = location().copy(kind = FamilyPayload.Kind.ADD_REQUEST, location = null, call = null, req = "abcdefgh")
        assertNull(FamilyPayload.decode(mutate(request) { remove("req") }))
        val response = request.copy(kind = FamilyPayload.Kind.ADD_RESPONSE, decision = "accept")
        assertNotNull(FamilyPayload.decode(FamilyPayload.encode(response)))
        assertNull(FamilyPayload.decode(mutate(response) { put("decision", "decline") }))
    }

    @Test
    fun noteIsPlainTextOnly() {
        assertEquals("line one line two", FamilyPayload.sanitizeMessage("line one\nline two"))
        assertEquals(FamilyPayload.MAX_MESSAGE_LENGTH, FamilyPayload.sanitizeMessage("x".repeat(200)).length)
    }
}
