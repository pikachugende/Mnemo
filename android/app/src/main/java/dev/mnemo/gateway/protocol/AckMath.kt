package dev.mnemo.gateway.protocol

object AckMath {
    fun highestContiguous(startingAt: Long, orderedSequences: List<Long>): Long {
        var durable = startingAt
        for (sequence in orderedSequences) {
            if (sequence <= durable) continue
            if (sequence != durable + 1) break
            durable = sequence
        }
        return durable
    }
}
