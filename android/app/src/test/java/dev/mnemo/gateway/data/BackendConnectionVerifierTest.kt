package dev.mnemo.gateway.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendConnectionVerifierTest {
    private val config = GatewayConfig(
        backendUrl = "https://mnemo.example",
        deviceId = "device 1",
    )

    @Test
    fun verifiesHealthUploadAndMemoryAccess() {
        val requests = mutableListOf<Pair<String, String?>>()
        val verifier = BackendConnectionVerifier { url, token ->
            requests += url to token
            when {
                url.endsWith("/health") -> ProbeResponse(200, "{\"status\":\"ok\"}")
                url.contains("/ingest/devices/") -> ProbeResponse(200, "{}")
                else -> ProbeResponse(200, "[]")
            }
        }

        assertEquals(
            BackendVerificationResult.Success,
            verifier.verify(config, "upload-secret", "memory-secret"),
        )
        assertEquals(3, requests.size)
        assertEquals(null, requests[0].second)
        assertEquals("upload-secret", requests[1].second)
        assertEquals("memory-secret", requests[2].second)
        assertTrue(requests[1].first.contains("device+1"))
    }

    @Test
    fun reportsDegradedServerBeforeUsingTokens() {
        var callCount = 0
        val verifier = BackendConnectionVerifier { _, _ ->
            callCount += 1
            ProbeResponse(200, "{\"status\":\"degraded\"}")
        }

        val result = verifier.verify(config, "upload-secret", "memory-secret")

        assertTrue(result is BackendVerificationResult.Failure)
        assertTrue((result as BackendVerificationResult.Failure).message.contains("eingeschränkten"))
        assertEquals(1, callCount)
    }

    @Test
    fun namesRejectedUploadCredentials() {
        val verifier = BackendConnectionVerifier { url, _ ->
            when {
                url.endsWith("/health") -> ProbeResponse(200, "{\"status\": \"ok\"}")
                else -> ProbeResponse(403, "forbidden")
            }
        }

        val result = verifier.verify(config, "bad-upload", "memory-secret")

        assertTrue(result is BackendVerificationResult.Failure)
        assertTrue((result as BackendVerificationResult.Failure).message.contains("Upload-Token"))
    }

    @Test
    fun rejectsHttpBeforeNetworkAccess() {
        var called = false
        val verifier = BackendConnectionVerifier { _, _ ->
            called = true
            ProbeResponse(200, "{}")
        }

        val result = verifier.verify(
            config.copy(backendUrl = "http://mnemo.example"),
            "upload-secret",
            "memory-secret",
        )

        assertTrue(result is BackendVerificationResult.Failure)
        assertEquals(false, called)
    }
}
