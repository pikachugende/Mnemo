package dev.mnemo.gateway.data

internal fun phoneRecordingChunk(
    id: String,
    sessionId: Long,
    startedAtEpochMs: Long,
    monotonicStartUs: Long,
    durationMs: Long,
    sampleRate: Int,
    channels: Int,
    contentPath: String,
    sha256Hex: String,
    byteSize: Long,
): LocalAudioChunk {
    require(durationMs in 1..60_000)
    require(sampleRate in 8000..48000)
    require(channels == 1)
    require(sha256Hex.length == 64)
    return LocalAudioChunk(
        id = id,
        sessionId = sessionId,
        firstSequence = 0,
        finalSequence = 0,
        startedAtEpochMs = startedAtEpochMs,
        endedAtEpochMs = startedAtEpochMs + durationMs,
        monotonicStartUs = monotonicStartUs,
        clockUncertaintyMs = 1_000,
        durationMs = durationMs,
        recordingKind = "ambient",
        codec = "wav",
        contentType = "audio/wav",
        sampleRate = sampleRate,
        channels = channels,
        contentPath = contentPath,
        sha256Hex = sha256Hex,
        byteSize = byteSize,
        state = ChunkState.READY.name,
    )
}
