package dev.mnemo.gateway.data

import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendConnectionVerifierTest {
    private val config = GatewayConfig(
        backendUrl = "https://mnemo.example",
        deviceId = "device 1",
        syncMode = SyncMode.ALWAYS,
    )

    @Test
    fun verifiesMatchingDeviceStateAndLeastPrivilegeBoundaries() {
        val requests = mutableListOf<Pair<String, String?>>()
        val verifier = BackendConnectionVerifier { url, token ->
            requests += url to token
            validResponse(url, token)
        }

        assertEquals(
            BackendVerificationResult.Success,
            verifier.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
        )
        assertEquals(5, requests.size)
        assertEquals(null, requests[0].second)
        assertTrue(requests[1].first.contains("device%201"))
        assertEquals(DEVICE_TOKEN, requests[1].second)
        assertEquals(DEVICE_TOKEN, requests[2].second)
        assertEquals(MEMORY_TOKEN, requests[3].second)
        assertEquals(MEMORY_TOKEN, requests[4].second)
    }

    @Test
    fun rejectsAdminTokenInEitherCredentialSlot() {
        val verifier = BackendConnectionVerifier { url, token ->
            when {
                url.endsWith("/health") -> healthy()
                token == ADMIN_TOKEN && url.contains("/ingest/devices/") -> validDeviceState()
                token == ADMIN_TOKEN && url.contains("/v1/events") -> ProbeResponse(200, "[]")
                else -> validResponse(url, token)
            }
        }

        assertFailureContains(
            verifier.verify(config, ADMIN_TOKEN, MEMORY_TOKEN),
            "zu weit berechtigt",
        )
        assertFailureContains(
            verifier.verify(config, DEVICE_TOKEN, ADMIN_TOKEN),
            "zu weit berechtigt",
        )
    }

    @Test
    fun rejectsSwappedOrRepeatedTokens() {
        val verifier = BackendConnectionVerifier(::validResponse)

        assertFailureContains(
            verifier.verify(config, MEMORY_TOKEN, DEVICE_TOKEN),
            "Upload-Zugang",
        )
        assertFailureContains(
            verifier.verify(config, DEVICE_TOKEN, DEVICE_TOKEN),
            "getrennte",
        )
    }

    @Test
    fun rejectsMissingOrOverbroadEndpointScopes() {
        val missingDeviceScope = BackendConnectionVerifier { url, token ->
            if (token == DEVICE_TOKEN && url.contains("/ingest/devices/")) {
                ProbeResponse(403, "forbidden")
            } else {
                validResponse(url, token)
            }
        }
        val overbroadDevice = BackendConnectionVerifier { url, token ->
            if (token == DEVICE_TOKEN && url.contains("/v1/events")) {
                ProbeResponse(200, "[]")
            } else {
                validResponse(url, token)
            }
        }
        val missingMemoryScope = BackendConnectionVerifier { url, token ->
            if (token == MEMORY_TOKEN && url.contains("/v1/events")) {
                ProbeResponse(403, "forbidden")
            } else {
                validResponse(url, token)
            }
        }
        val overbroadMemory = BackendConnectionVerifier { url, token ->
            if (token == MEMORY_TOKEN && url.contains("/ingest/devices/")) {
                validDeviceState()
            } else {
                validResponse(url, token)
            }
        }

        assertFailureContains(
            missingDeviceScope.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "Upload-Zugang",
        )
        assertFailureContains(
            overbroadDevice.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "zu weit berechtigt",
        )
        assertFailureContains(
            missingMemoryScope.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "Memory-Zugang",
        )
        assertFailureContains(
            overbroadMemory.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "zu weit berechtigt",
        )
    }

    @Test
    fun rejectsWrongDeviceBindingAndMalformedAuthenticatedBodies() {
        val wrongDevice = BackendConnectionVerifier { url, token ->
            if (token == DEVICE_TOKEN && url.contains("/ingest/devices/")) {
                validDeviceState("another-device")
            } else {
                validResponse(url, token)
            }
        }
        val malformedState = BackendConnectionVerifier { url, token ->
            if (token == DEVICE_TOKEN && url.contains("/ingest/devices/")) {
                ProbeResponse(200, "<html>login</html>")
            } else {
                validResponse(url, token)
            }
        }
        val malformedEvents = BackendConnectionVerifier { url, token ->
            if (token == MEMORY_TOKEN && url.contains("/v1/events")) {
                ProbeResponse(200, "{}")
            } else {
                validResponse(url, token)
            }
        }

        assertFailureContains(
            wrongDevice.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "passenden Geräte-Status",
        )
        assertFailureContains(
            malformedState.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "kein gültiges JSON",
        )
        assertFailureContains(
            malformedEvents.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "Ereignisliste",
        )
    }

    @Test
    fun rejectsRedirectStatusAndCrossOriginResponse() {
        val redirect = BackendConnectionVerifier { url, token ->
            if (token == DEVICE_TOKEN && url.contains("/ingest/devices/")) {
                ProbeResponse(302, "", "https://mnemo.example/sign-in")
            } else {
                validResponse(url, token)
            }
        }
        val changedOrigin = BackendConnectionVerifier { url, token ->
            validResponse(url, token).copy(responseUrl = "https://attacker.example/result")
        }

        assertFailureContains(
            redirect.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "umgeleitet",
        )
        assertFailureContains(
            changedOrigin.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "andere Adresse",
        )
    }

    @Test
    fun rejectsDegradedOrMalformedHealthBeforeUsingTokens() {
        var callCount = 0
        val degraded = BackendConnectionVerifier { _, _ ->
            callCount += 1
            ProbeResponse(200, """{"status":"degraded","database":true,"object_store":true}""")
        }

        assertFailureContains(
            degraded.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "eingeschränkten",
        )
        assertEquals(1, callCount)

        val malformed = BackendConnectionVerifier { _, _ -> ProbeResponse(200, "not-json") }
        assertFailureContains(
            malformed.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "kein gültiges JSON",
        )
    }

    @Test
    fun validatesAndNormalizesOnlySafeHttpsBaseUrls() {
        val invalid = listOf(
            "http://mnemo.example",
            "https://user:secret@mnemo.example",
            "https://mnemo.example?next=other",
            "https://mnemo.example/#fragment",
            "https:///missing-host",
            "https://mnemo.example/a/../admin",
            "https://mnemo.example/a/%2e%2e/admin",
            "https://mnemo.example/base//nested",
            "https://bad_host.example",
            "https://mnemo.example:0",
        )
        invalid.forEach { url ->
            assertTrue(
                "expected rejection for $url",
                validateBackendCredentials(
                    config.copy(backendUrl = url),
                    DEVICE_TOKEN,
                    MEMORY_TOKEN,
                ) != null,
            )
        }

        val requested = mutableListOf<String>()
        val verifier = BackendConnectionVerifier { url, token ->
            requested += url
            validResponse(url, token)
        }
        assertEquals(
            BackendVerificationResult.Success,
            verifier.verify(
                config.copy(backendUrl = "  https://mnemo.example/base///  "),
                DEVICE_TOKEN,
                MEMORY_TOKEN,
            ),
        )
        assertTrue(requested.all { it.startsWith("https://mnemo.example/base/") })

        requested.clear()
        assertEquals(
            BackendVerificationResult.Success,
            verifier.verify(
                config.copy(backendUrl = "HTTPS://mnemo.example/base"),
                DEVICE_TOKEN,
                MEMORY_TOKEN,
            ),
        )
        assertTrue(requested.all { it.startsWith("https://mnemo.example/base/") })
        assertEquals(
            "https://mnemo.example/base",
            normalizeBackendUrl("HTTPS://mnemo.example/base/"),
        )
    }

    @Test
    fun keepsTheReasonWhenTlsFails() {
        val untrusted = BackendConnectionVerifier { _, _ ->
            throw SSLHandshakeException(
                "java.security.cert.CertPathValidatorException: " +
                    "Trust anchor for certification path not found.",
            )
        }
        val untrustedResult = untrusted.verify(config, DEVICE_TOKEN, MEMORY_TOKEN)
        // The underlying reason is what distinguishes a missing trust anchor from a protocol
        // mismatch, and it is the only clue the user can act on or report.
        assertFailureContains(untrustedResult, "Trust anchor for certification path not found")
        assertFailureContains(untrustedResult, "Browser bringen eigene")

        val wrongHost = BackendConnectionVerifier { _, _ ->
            throw SSLPeerUnverifiedException("Hostname mnemo.example not verified")
        }
        assertFailureContains(
            wrongHost.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "gehört nicht zu diesem Servernamen",
        )

        val protocolFailure = BackendConnectionVerifier { _, _ -> throw SSLException("boom") }
        assertFailureContains(
            protocolFailure.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "Prüfe Protokollversionen",
        )
    }

    @Test
    fun separatesAnUnreachableHostFromASlowServer() {
        val unreachable = BackendConnectionVerifier { _, _ ->
            throw ConnectTimeoutException(
                "mnemo.example",
                443,
                java.net.SocketTimeoutException("connect timed out"),
            )
        }
        val unreachableResult = unreachable.verify(config, DEVICE_TOKEN, MEMORY_TOKEN)
        assertFailureContains(unreachableResult, "mnemo.example")
        assertFailureContains(unreachableResult, "Port 443")
        assertFailureContains(unreachableResult, "Mobilfunk")

        val slow = BackendConnectionVerifier { _, _ ->
            throw java.net.SocketTimeoutException("read timed out")
        }
        assertFailureContains(
            slow.verify(config, DEVICE_TOKEN, MEMORY_TOKEN),
            "nicht rechtzeitig geantwortet",
        )
    }

    private fun validResponse(url: String, token: String?): ProbeResponse = when {
        url.endsWith("/health") -> healthy()
        url.contains("/ingest/devices/") && token == DEVICE_TOKEN -> validDeviceState()
        url.contains("/v1/events") && token == DEVICE_TOKEN -> ProbeResponse(403, "forbidden")
        url.contains("/v1/events") && token == MEMORY_TOKEN -> ProbeResponse(200, "[]")
        url.contains("/ingest/devices/") && token == MEMORY_TOKEN ->
            ProbeResponse(403, "forbidden")
        else -> ProbeResponse(403, "forbidden")
    }

    private fun healthy() = ProbeResponse(
        200,
        """{"status":"ok","database":true,"object_store":true,"version":"0.1.0"}""",
    )

    private fun validDeviceState(deviceId: String = config.deviceId) = ProbeResponse(
        200,
        """{"device_id":"$deviceId","highest_contiguous_sequence":null,"recent_chunk_ids":[]}""",
    )

    private fun assertFailureContains(result: BackendVerificationResult, expected: String) {
        assertTrue(result is BackendVerificationResult.Failure)
        assertTrue(
            "${(result as BackendVerificationResult.Failure).message} did not contain $expected",
            result.message.contains(expected),
        )
    }

    private companion object {
        const val DEVICE_TOKEN = "device-secret"
        const val MEMORY_TOKEN = "memory-secret"
        const val ADMIN_TOKEN = "admin-secret"
    }
}
