package com.dndbypass.urgentring.backend

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BackendClientTest {

    private class MemoryTokens(var value: DeviceRegistration? = null) : TokenStore {
        override fun load() = value
        override fun save(registration: DeviceRegistration) { value = registration }
        override fun clear() { value = null }
    }

    private class FakeTransport(private val handler: (HttpRequest) -> HttpResponse) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return handler(request)
        }
    }

    private val meBody = """{"deviceId":"dev1","tier":"basic","channels":{}}"""

    private fun client(tokens: TokenStore, transport: HttpTransport, base: String = "https://api.test/") =
        BackendClient(baseUrl = { base }, tokens = tokens, transport = transport, appVersion = "0.3.0", isConfigured = {
            BackendConfig.isUsableBaseUrl(it, allowHttp = false)
        })

    @Test
    fun registersOnFirstCall_thenSendsBearerToken() = runBlocking {
        val tokens = MemoryTokens()
        val transport = FakeTransport { request ->
            when (request.url) {
                "https://api.test/v1/devices" -> HttpResponse(201, """{"deviceId":"dev1","token":"tok1"}""")
                "https://api.test/v1/me" -> HttpResponse(200, meBody)
                else -> HttpResponse(404, null)
            }
        }
        val result = client(tokens, transport).me()

        assertEquals(Tier.BASIC, (result as ApiResult.Success).value.tier)
        assertEquals(DeviceRegistration("dev1", "tok1"), tokens.value)
        val (register, me) = transport.requests
        assertEquals("POST", register.method)
        assertNull(register.headers["Authorization"])
        assertEquals("android", JSONObject(register.body!!).getString("platform"))
        assertEquals("GET", me.method)
        assertEquals("Bearer tok1", me.headers["Authorization"])
    }

    @Test
    fun unauthorized_registersAgainOnceAndRetries() = runBlocking {
        val tokens = MemoryTokens(DeviceRegistration("old", "revoked"))
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/v1/devices") -> HttpResponse(201, """{"deviceId":"new","token":"fresh"}""")
                request.headers["Authorization"] == "Bearer revoked" ->
                    HttpResponse(401, """{"error":{"code":"unauthorized","message":"no"}}""")
                else -> HttpResponse(200, meBody)
            }
        }
        val client = client(tokens, transport)
        val reported = mutableListOf<String>()
        client.onReRegistered = { reported += it }
        val result = client.me()

        assertTrue(result is ApiResult.Success)
        assertEquals("fresh", tokens.value?.token)
        assertEquals(3, transport.requests.size)
        // The app is told which device id the plan was left behind on.
        assertEquals(listOf("old"), reported)
    }

    @Test
    fun networkFailure_isMappedNotThrown() = runBlocking {
        val tokens = MemoryTokens(DeviceRegistration("d", "t"))
        val transport = FakeTransport { throw IOException("offline") }
        val result = client(tokens, transport).me()
        assertEquals(ApiErrorKind.NETWORK, (result as ApiResult.Failure).error.kind)
    }

    @Test
    fun placeholderUrl_neverTouchesTheNetwork() = runBlocking {
        val transport = FakeTransport { error("must not be called") }
        val result = client(MemoryTokens(), transport, base = "https://api.example.invalid").me()
        assertEquals(ApiErrorKind.NOT_CONFIGURED, (result as ApiResult.Failure).error.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun badJsonOn200_isBadResponse() = runBlocking {
        val tokens = MemoryTokens(DeviceRegistration("d", "t"))
        val result = client(tokens, FakeTransport { HttpResponse(200, "not json") }).me()
        assertEquals(ApiErrorKind.BAD_RESPONSE, (result as ApiResult.Failure).error.kind)
    }

    @Test
    fun verify_postsBodyAndMapsPurchaseInUse() = runBlocking {
        val tokens = MemoryTokens(DeviceRegistration("d", "t"))
        val transport = FakeTransport {
            HttpResponse(409, """{"error":{"code":"purchase_in_use","message":"busy","retryAfterSec":300}}""")
        }
        val result = client(tokens, transport).verifyPurchase("urgentring_basic_monthly", "ptok", restore = true)
        val error = (result as ApiResult.Failure).error
        assertEquals(ApiErrorKind.PURCHASE_IN_USE, error.kind)
        assertEquals(300, error.retryAfterSec)
        val request = transport.requests.single()
        assertEquals("https://api.test/v1/billing/verify", request.url)
        assertTrue(JSONObject(request.body!!).getBoolean("restore"))
    }

    @Test
    fun sendStatus_encodesIdAndDeleteLinkReturnsUnit() = runBlocking {
        val tokens = MemoryTokens(DeviceRegistration("d", "t"))
        val transport = FakeTransport { request ->
            if (request.method == "DELETE") HttpResponse(204, null)
            else HttpResponse(200, """{"sendId":"a b","channel":"whatsapp","status":"sent"}""")
        }
        val c = client(tokens, transport)
        assertTrue(c.sendStatus("a b") is ApiResult.Success)
        assertEquals("https://api.test/v1/sends/a%20b", transport.requests.last().url)
        assertEquals(ApiResult.Success(Unit), c.deleteWhatsAppLink())
        assertEquals("https://api.test/v1/whatsapp/link", transport.requests.last().url)
    }

    @Test
    fun deleteDevice_forgetsTokenEvenIfServerAlreadyForgot() = runBlocking {
        val tokens = MemoryTokens(DeviceRegistration("d", "t"))
        val transport = FakeTransport { HttpResponse(401, """{"error":{"code":"unauthorized"}}""") }
        assertEquals(ApiResult.Success(Unit), client(tokens, transport).deleteDevice())
        assertNull(tokens.value)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun baseUrlRules() {
        assertTrue(BackendConfig.isUsableBaseUrl("https://api.urgentring.app", allowHttp = false))
        assertTrue(BackendConfig.isUsableBaseUrl("http://10.0.2.2:8080/", allowHttp = true))
        assertTrue(!BackendConfig.isUsableBaseUrl("http://10.0.2.2:8080", allowHttp = false))
        assertTrue(!BackendConfig.isUsableBaseUrl("https://api.example.invalid", allowHttp = true))
        assertTrue(!BackendConfig.isUsableBaseUrl("ftp://x", allowHttp = true))
        assertEquals("https://a.b", BackendConfig.normalizeBaseUrl(" https://a.b/ "))
    }
}
