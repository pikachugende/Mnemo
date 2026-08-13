package dev.mnemo.gateway.data

import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

data class ProbeResponse(val statusCode: Int, val body: String)

fun interface HttpProbe {
    fun get(url: String, token: String?): ProbeResponse
}

sealed interface BackendVerificationResult {
    data object Success : BackendVerificationResult
    data class Failure(val message: String) : BackendVerificationResult
}

class BackendConnectionVerifier(
    private val probe: HttpProbe = UrlConnectionHttpProbe(),
) {
    fun verify(
        config: GatewayConfig,
        deviceToken: String,
        memoryToken: String,
    ): BackendVerificationResult {
        val validationError = validateBackendCredentials(config, deviceToken, memoryToken)
        if (validationError != null) return BackendVerificationResult.Failure(validationError)

        return try {
            val health = probe.get("${config.backendUrl}/health", null)
            if (health.statusCode !in 200..299) {
                return BackendVerificationResult.Failure(
                    "Der Server ist erreichbar, aber der Statuscheck antwortet mit HTTP ${health.statusCode}.",
                )
            }
            if (!HEALTHY_STATUS.containsMatchIn(health.body)) {
                return BackendVerificationResult.Failure(
                    "Der Server meldet einen eingeschränkten Zustand. Prüfe Datenbank und Audiospeicher.",
                )
            }

            val deviceId = URLEncoder.encode(config.deviceId, Charsets.UTF_8.name())
            val ingest = probe.get(
                "${config.backendUrl}/v1/ingest/devices/$deviceId/state",
                deviceToken,
            )
            if (ingest.statusCode == 401 || ingest.statusCode == 403) {
                return BackendVerificationResult.Failure(
                    "Geräte-ID oder Upload-Token wurde vom Server abgelehnt.",
                )
            }
            if (ingest.statusCode !in 200..299) {
                return BackendVerificationResult.Failure(
                    "Der Upload-Zugang antwortet mit HTTP ${ingest.statusCode}.",
                )
            }

            val memory = probe.get("${config.backendUrl}/v1/events?limit=1", memoryToken)
            if (memory.statusCode == 401 || memory.statusCode == 403) {
                return BackendVerificationResult.Failure(
                    "Der Memory-Token wurde vom Server abgelehnt.",
                )
            }
            if (memory.statusCode !in 200..299) {
                return BackendVerificationResult.Failure(
                    "Der Memory-Zugang antwortet mit HTTP ${memory.statusCode}.",
                )
            }
            BackendVerificationResult.Success
        } catch (_: UnknownHostException) {
            BackendVerificationResult.Failure("Der Servername wurde nicht gefunden. Prüfe die Backend-URL.")
        } catch (_: SSLException) {
            BackendVerificationResult.Failure("Die HTTPS-Verbindung ist nicht vertrauenswürdig.")
        } catch (_: SocketTimeoutException) {
            BackendVerificationResult.Failure("Der Server antwortet nicht. Versuche es erneut.")
        } catch (error: Exception) {
            BackendVerificationResult.Failure(
                error.message?.takeIf { it.isNotBlank() }
                    ?: "Die Verbindung konnte nicht geprüft werden.",
            )
        }
    }

    companion object {
        private val HEALTHY_STATUS = Regex("\\\"status\\\"\\s*:\\s*\\\"ok\\\"")
    }
}

private class UrlConnectionHttpProbe : HttpProbe {
    override fun get(url: String, token: String?): ProbeResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                connection.setRequestProperty("Authorization", "Bearer $token")
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return ProbeResponse(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}

fun validateBackendCredentials(
    config: GatewayConfig,
    deviceToken: String,
    memoryToken: String,
): String? = when {
    !config.backendUrl.startsWith("https://") -> "Die Backend-URL muss mit https:// beginnen."
    config.deviceId.isBlank() -> "Die Geräte-ID fehlt."
    deviceToken.isBlank() -> "Der Upload-Token fehlt."
    memoryToken.isBlank() -> "Der Memory-Token fehlt."
    else -> null
}
