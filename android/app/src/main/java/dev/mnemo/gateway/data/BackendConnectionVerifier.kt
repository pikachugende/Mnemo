package dev.mnemo.gateway.data

import java.net.HttpURLConnection
import java.net.IDN
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class ProbeResponse(
    val statusCode: Int,
    val body: String,
    val responseUrl: String? = null,
)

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
        val base = try {
            parseBackendBase(config.backendUrl)
        } catch (error: IllegalArgumentException) {
            return BackendVerificationResult.Failure(error.message ?: INVALID_URL)
        }
        val validationError = validateBackendCredentials(config, deviceToken, memoryToken)
        if (validationError != null) return BackendVerificationResult.Failure(validationError)
        if (deviceToken == memoryToken) {
            return BackendVerificationResult.Failure(
                "Upload-Token und Memory-Token müssen getrennte Zugangsdaten sein.",
            )
        }

        return try {
            val health = checkedGet(base, "/health", null)
            if (health.statusCode !in 200..299) {
                return BackendVerificationResult.Failure(
                    "Der Server ist erreichbar, aber der Statuscheck antwortet mit HTTP ${health.statusCode}.",
                )
            }
            val healthJson = health.body.asJsonObject("Der Statuscheck enthält kein gültiges JSON.")
            if (healthJson.opt("status") != "ok" ||
                healthJson.opt("database") != true ||
                healthJson.opt("object_store") != true
            ) {
                return BackendVerificationResult.Failure(
                    "Der Server meldet einen eingeschränkten Zustand. Prüfe Datenbank und Audiospeicher.",
                )
            }

            val encodedDeviceId = URLEncoder.encode(config.deviceId, Charsets.UTF_8.name())
                .replace("+", "%20")
            val ingestPath = "/v1/ingest/devices/$encodedDeviceId/state"
            val ingest = checkedGet(
                base,
                ingestPath,
                deviceToken,
            )
            val ingestError = requireSuccess(ingest, "Upload-Zugang")
                ?: validateIngestState(ingest.body, config.deviceId)
            if (ingestError != null) return BackendVerificationResult.Failure(ingestError)

            val deviceMemory = checkedGet(base, "/v1/events?limit=1", deviceToken)
            val deviceScopeError = requireForbidden(
                deviceMemory,
                "Der Upload-Token ist zu weit berechtigt und darf keine Erinnerungen lesen.",
                "Upload-Token",
            )
            if (deviceScopeError != null) return BackendVerificationResult.Failure(deviceScopeError)

            val memory = checkedGet(base, "/v1/events?limit=1", memoryToken)
            val memoryError = requireSuccess(memory, "Memory-Zugang")
                ?: validateEventList(memory.body)
            if (memoryError != null) return BackendVerificationResult.Failure(memoryError)

            val memoryDevice = checkedGet(base, ingestPath, memoryToken)
            val memoryScopeError = requireForbidden(
                memoryDevice,
                "Der Memory-Token ist zu weit berechtigt und darf keinen Geräte-Status lesen.",
                "Memory-Token",
            )
            if (memoryScopeError != null) return BackendVerificationResult.Failure(memoryScopeError)

            BackendVerificationResult.Success
        } catch (_: UnknownHostException) {
            BackendVerificationResult.Failure("Der Servername wurde nicht gefunden. Prüfe die Backend-URL.")
        } catch (error: ConnectTimeoutException) {
            BackendVerificationResult.Failure(
                "Keine Antwort von ${error.host} auf Port ${error.port}. Der Name wurde aufgelöst, " +
                    "aber es kam keine Verbindung zustande. Teste dasselbe in einem Browser auf " +
                    "diesem Telefon. Im eigenen WLAN scheitert oft der Zugriff auf die öffentliche " +
                    "Adresse des Servers; probiere es dann über Mobilfunk.",
            )
        } catch (error: SSLException) {
            BackendVerificationResult.Failure(tlsFailureMessage(error))
        } catch (_: SocketTimeoutException) {
            BackendVerificationResult.Failure(
                "Die Verbindung kam zustande, aber der Server hat nicht rechtzeitig geantwortet.",
            )
        } catch (_: ResponseTooLargeException) {
            BackendVerificationResult.Failure("Die Serverantwort ist unerwartet groß.")
        } catch (error: Exception) {
            BackendVerificationResult.Failure(
                error.message?.takeIf { it.isNotBlank() }
                    ?: "Die Verbindung konnte nicht geprüft werden.",
            )
        }
    }

    private fun checkedGet(base: BackendBase, path: String, token: String?): ProbeResponse {
        val requestUri = URI(base.url + path)
        check(sameOrigin(base.uri, requestUri)) { "Die Prüfadresse verlässt das konfigurierte Backend." }
        val response = probe.get(requestUri.toASCIIString(), token)
        response.responseUrl?.let { returnedUrl ->
            val responseUri = runCatching { URI(returnedUrl) }.getOrNull()
                ?: error("Der Server hat eine ungültige Zieladresse gemeldet.")
            check(sameOrigin(base.uri, responseUri)) {
                "Der Server hat die Prüfung an eine andere Adresse umgeleitet."
            }
        }
        return response
    }

    private fun requireSuccess(response: ProbeResponse, label: String): String? = when {
        response.statusCode in 300..399 ->
            "$label wurde umgeleitet. Prüfe die HTTPS-Proxy-Konfiguration."
        response.statusCode == 401 || response.statusCode == 403 ->
            "$label wurde vom Server abgelehnt."
        response.statusCode !in 200..299 ->
            "$label antwortet mit HTTP ${response.statusCode}."
        else -> null
    }

    private fun requireForbidden(
        response: ProbeResponse,
        overprivilegedMessage: String,
        label: String,
    ): String? = when {
        response.statusCode == 403 -> null
        response.statusCode in 200..299 -> overprivilegedMessage
        response.statusCode in 300..399 ->
            "$label wurde umgeleitet. Prüfe die HTTPS-Proxy-Konfiguration."
        response.statusCode == 401 -> "$label wurde vom Server abgelehnt."
        else -> "$label liefert beim Berechtigungscheck HTTP ${response.statusCode}."
    }

    private fun validateIngestState(body: String, expectedDeviceId: String): String? {
        val json = body.asJsonObject("Der Upload-Zugang enthält kein gültiges JSON.")
        val highestSequence = json.opt("highest_contiguous_sequence")
        return if (json.opt("device_id") == expectedDeviceId &&
            (highestSequence == JSONObject.NULL || highestSequence is Number) &&
            json.optJSONArray("recent_chunk_ids") != null
        ) {
            null
        } else {
            "Der Upload-Zugang liefert keinen passenden Geräte-Status."
        }
    }

    private fun validateEventList(body: String): String? = try {
        JSONArray(body)
        null
    } catch (_: JSONException) {
        "Der Memory-Zugang liefert keine gültige Ereignisliste."
    }
}

/**
 * TLS failures are the most common self-hosting problem and the hardest to diagnose from the phone,
 * because a browser on the same device can succeed where the app fails: browsers ship their own root
 * store, while [HttpURLConnection] validates against the Android system store. Name the likely cause
 * and keep the underlying reason instead of collapsing every failure into one sentence.
 */
internal fun tlsFailureMessage(error: SSLException): String {
    val hint = when (error) {
        is SSLPeerUnverifiedException ->
            "Das Zertifikat gehört nicht zu diesem Servernamen."
        is SSLHandshakeException ->
            "Android vertraut der Zertifikatskette dieses Servers nicht. Browser bringen eigene " +
                "Stammzertifikate mit und melden deshalb oft kein Problem. Prüfe, ob die Kette zu " +
                "einer Wurzel führt, die diese Android-Version kennt."
        else ->
            "Die TLS-Verbindung ist fehlgeschlagen. Prüfe Protokollversionen und Proxy-Einstellungen."
    }
    val reason = generateSequence(error as Throwable) { it.cause }
        .mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
        .firstOrNull()
        ?.take(MAX_TLS_REASON_CHARS)
    return if (reason == null) hint else "$hint ($reason)"
}

/**
 * A timeout while opening the socket and a timeout while waiting for a reply are different faults
 * with different fixes, and [SocketTimeoutException] alone cannot tell them apart. Separating them
 * keeps "the phone cannot reach this host on this network" from reading as "the server is slow".
 */
internal class ConnectTimeoutException(
    val host: String,
    val port: Int,
    cause: Throwable,
) : java.io.IOException(cause)

private class UrlConnectionHttpProbe : HttpProbe {
    override fun get(url: String, token: String?): ProbeResponse {
        val target = URL(url)
        val connection = target.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                connection.setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                connection.connect()
            } catch (error: SocketTimeoutException) {
                throw ConnectTimeoutException(
                    target.host,
                    if (target.port == -1) target.defaultPort else target.port,
                    error,
                )
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return ProbeResponse(
                statusCode = code,
                body = stream?.use(::readBoundedBody).orEmpty(),
                responseUrl = connection.url.toString(),
            )
        } finally {
            connection.disconnect()
        }
    }
}

private data class BackendBase(val url: String, val uri: URI)

private fun parseBackendBase(value: String): BackendBase {
    val raw = normalizeBackendUrl(value)
    val uri = runCatching { URI(raw) }.getOrElse { throw IllegalArgumentException(INVALID_URL) }
    if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true)) {
        throw IllegalArgumentException("Die Backend-URL muss mit https:// beginnen.")
    }
    if (uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null) {
        throw IllegalArgumentException("Die Backend-URL darf keine Zugangsdaten, Abfrage oder Sprungmarke enthalten.")
    }
    val host = uri.host?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Die Backend-URL braucht einen gültigen Servernamen.")
    if (!host.contains(':')) {
        val asciiHost = runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) }
            .getOrElse {
                throw IllegalArgumentException("Die Backend-URL braucht einen gültigen Servernamen.")
            }
        if (asciiHost.length > 253 || asciiHost.split('.').any { it.isBlank() || it.length > 63 }) {
            throw IllegalArgumentException("Die Backend-URL braucht einen gültigen Servernamen.")
        }
    }
    if (uri.port !in setOf(-1) && uri.port !in 1..65535) {
        throw IllegalArgumentException("Die Backend-URL enthält einen ungültigen Port.")
    }
    val decodedSegments = uri.path.orEmpty().split('/')
    if (uri.rawPath.orEmpty().contains("//") ||
        uri.normalize().rawPath != uri.rawPath ||
        decodedSegments.any { it == "." || it == ".." }
    ) {
        throw IllegalArgumentException("Die Backend-URL darf keine relativen Pfadsegmente enthalten.")
    }
    return BackendBase(raw, uri)
}

internal fun normalizeBackendUrl(value: String): String {
    val trimmed = value.trim().trimEnd('/')
    return if (trimmed.startsWith("https://", ignoreCase = true)) {
        "https://" + trimmed.substring("https://".length)
    } else {
        trimmed
    }
}

private fun sameOrigin(expected: URI, actual: URI): Boolean =
    expected.scheme.equals(actual.scheme, ignoreCase = true) &&
        expected.host.equals(actual.host, ignoreCase = true) &&
        effectivePort(expected) == effectivePort(actual)

private fun effectivePort(uri: URI): Int = if (uri.port == -1) 443 else uri.port

private fun String.asJsonObject(errorMessage: String): JSONObject = try {
    JSONObject(this)
} catch (_: JSONException) {
    throw IllegalArgumentException(errorMessage)
}

private fun readBoundedBody(stream: java.io.InputStream): String {
    val bytes = ByteArray(MAX_RESPONSE_BYTES + 1)
    var total = 0
    while (total < bytes.size) {
        val read = stream.read(bytes, total, bytes.size - total)
        if (read < 0) break
        total += read
    }
    if (total > MAX_RESPONSE_BYTES) throw ResponseTooLargeException()
    return String(bytes, 0, total, Charsets.UTF_8)
}

private class ResponseTooLargeException : RuntimeException()

private const val MAX_RESPONSE_BYTES = 64 * 1024
private const val MAX_TLS_REASON_CHARS = 180
private const val INVALID_URL = "Die Backend-URL ist ungültig."

fun validateBackendCredentials(
    config: GatewayConfig,
    deviceToken: String,
    memoryToken: String,
): String? {
    val urlError = runCatching { parseBackendBase(config.backendUrl) }.exceptionOrNull()?.message
    return when {
        urlError != null -> urlError
        config.deviceId.isBlank() -> "Die Geräte-ID fehlt."
        deviceToken.isBlank() -> "Der Upload-Token fehlt."
        memoryToken.isBlank() -> "Der Memory-Token fehlt."
        else -> null
    }
}
