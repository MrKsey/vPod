package app.vpod.console.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreEnvelopeTest {

    @Test
    fun successEnvelopeParsed() {
        val raw = """{"v":1,"ok":true,"data":{"core":"0.2.0"},"warnings":["w"],"meta":{"hostApiVersion":"6.7.3","durationMs":42}}"""
        val r = CoreEnvelope.parseSuccess(raw)
        assertEquals("0.2.0", r.data["core"]?.jsonPrimitive?.content)
        assertEquals(listOf("w"), r.warnings)
        assertEquals(42L, r.durationMs)
        assertEquals("6.7.3", r.meta?.hostApiVersion)
        assertEquals(raw.toByteArray(Charsets.UTF_8).size, r.bytes)
    }

    @Test
    fun successEnvelopeWithDefaults() {
        val r = CoreEnvelope.parseSuccess("""{"v":1,"ok":true,"data":{},"warnings":[],"meta":{"durationMs":3}}""")
        assertTrue(r.warnings.isEmpty())
        assertNull(r.meta?.hostApiVersion)
        assertEquals(3L, r.durationMs)
    }

    @Test
    fun errorEnvelopeParsed() {
        val raw = """{"v":1,"ok":false,"error":{"code":"TLS_PIN_MISMATCH","message":"m","hint":"h","retryable":false,"details":{"expected":"AA","got":"BB"}}}"""
        val e = CoreEnvelope.parseError(raw)
        assertTrue(e is AppError.Coded)
        e as AppError.Coded
        assertEquals(ErrorCode.TLS_PIN_MISMATCH, e.code)
        assertEquals("m", e.message)
        assertEquals("h", e.hint)
        assertFalse(e.retryable)
        assertEquals("AA", e.details?.get("expected")?.jsonPrimitive?.content)
    }

    @Test
    fun nonJsonBecomesInternal() {
        val e = CoreEnvelope.parseError("plain java exception text")
        assertTrue(e is AppError.Internal)
        assertEquals(ErrorCode.INTERNAL, e.code)
    }

    @Test
    fun unknownCodeBecomesInternal() {
        val raw = """{"v":1,"ok":false,"error":{"code":"SOMETHING_NEW","message":"m"}}"""
        assertTrue(CoreEnvelope.parseError(raw) is AppError.Internal)
    }

    @Test
    fun nullMessageBecomesInternal() {
        assertTrue(CoreEnvelope.parseError(null) is AppError.Internal)
        assertTrue(CoreEnvelope.parseError("  ") is AppError.Internal)
    }

    @Test
    fun successEnvelopeWithErrorBodyThrowsCoded() {
        val raw = """{"v":1,"ok":false,"error":{"code":"AUTH_FAILED","message":"bad","hint":"","retryable":false,"details":{}}}"""
        try {
            CoreEnvelope.parseSuccess(raw)
            throw AssertionError("ожидалось исключение AppError")
        } catch (e: AppError.Coded) {
            assertEquals(ErrorCode.AUTH_FAILED, e.code)
        }
    }

    @Test
    fun requestEnvelopeShape() {
        val req = CoreEnvelope.buildRequest(
            method = "tls.probe",
            args = buildJsonObject { put("url", "https://192.0.2.10/") },
            hostId = null,
            opId = "op-1",
            timeoutSec = 30,
        )
        val obj = Json.parseToJsonElement(req).jsonObject
        assertEquals(1, obj["v"]?.jsonPrimitive?.int)
        assertEquals("tls.probe", obj["method"]?.jsonPrimitive?.content)
        assertEquals("op-1", obj["opId"]?.jsonPrimitive?.content)
        assertEquals(30, obj["timeoutSec"]?.jsonPrimitive?.int)
        assertNull(obj["hostId"])
        assertEquals(
            "https://192.0.2.10/",
            obj["args"]?.jsonObject?.get("url")?.jsonPrimitive?.content,
        )
    }

    @Test
    fun allClosedErrorCodesRecognized() {
        val codes = listOf(
            "NETWORK_UNREACHABLE", "TLS_UNTRUSTED", "TLS_HANDSHAKE", "TLS_PIN_MISMATCH",
            "AUTH_FAILED", "AUTH_LOCKED", "SESSION_EXPIRED", "NO_PERMISSION",
            "LICENSE_RESTRICTED", "UNSUPPORTED_VERSION", "PROPERTY_NOT_FOUND", "TIMEOUT",
            "CANCELLED", "SSH_DISABLED", "SSH_AUTH_FAILED", "SSH_HOSTKEY_MISMATCH",
            "COMMAND_FAILED", "TASK_FAILED", "NOT_IMPLEMENTED", "INTERNAL",
        )
        codes.forEach { wire ->
            assertEquals(wire, ErrorCode.fromWire(wire)?.wire)
        }
        assertNull(ErrorCode.fromWire("UNKNOWN"))
    }
}
