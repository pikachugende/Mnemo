# Mnemo BLE protocol v1

All multi-byte integers are little-endian. UUIDs are shown in canonical form.

## GATT service

- Service: `7a1e0000-6d6e-656d-6f2d-6d656d6f7279`
- Control characteristic (write; indications reserved): `7a1e0001-6d6e-656d-6f2d-6d656d6f7279`
- Audio characteristic (notify): `7a1e0002-6d6e-656d-6f2d-6d656d6f7279`
- Status characteristic (read + notify): `7a1e0003-6d6e-656d-6f2d-6d656d6f7279`
- Reply audio characteristic (write): `7a1e0004-6d6e-656d-6f2d-6d656d6f7279`

## Packet envelope

```text
offset size field
0      2    magic = 0x4d4e ("MN")
2      1    protocol_version = 1
3      1    packet_type
4      2    header_length
6      2    payload_length
8      8    device_session_id
16     8    sequence
24     4    payload_crc32
28     N    type header then payload
```

The envelope is 28 bytes. Protocol v1 uses a fixed 176-byte maximum Ogg slice, producing a
244-byte maximum notification value, and the sender waits for an ATT MTU of at least 247. The Ogg
chunk, not the protocol packet, is fragmented. Fragment metadata is carried in the type header and
every packet payload is CRC-checked before that packet is persisted.

## Audio packet type `0x01`

```text
type header (40 bytes)
0      16   chunk_id (UUID bytes)
16      4   fragment_index (starts at zero per chunk)
20      2   flags (bit 0 START, bit 1 END, bit 2 QUESTION, bit 3 BOOKMARK)
22      2   codec/container (1 = Ogg Opus)
24      8   chunk_start_monotonic_us
32      4   complete chunk duration_ms (zero until END)
36      4   reserved, must be zero
payload      the next byte slice of one valid Ogg Opus chunk
```

Each complete chunk is a standalone Ogg Opus stream. Five-second ambient chunks normally contain
250 encoded 20-ms audio frames; a push-to-talk chunk can extend to 30 seconds. Each is split into
BLE-sized protocol fragments. A chunk boundary is also emitted when recording state/kind changes.
Chunk metadata carries monotonic time; Android supplies the UTC anchor and its uncertainty.

## Control and status

Control is CBOR. The checked-in v1 firmware implements `ack` with `op`, `request_id`,
`protocol_version`, and `durable_through_sequence`. `hello`, `resume`, `set_mode`, `bookmark`,
`question_end`, `reply_begin`/`reply_end`, and structured `error` messages are reserved for a later
compatible extension and are not implemented by the current firmware.

The read/notify status characteristic includes the current `session`, `monotonic_now_us`, nullable
`durable_ack`, and `storage_pressure`. Android reads and subscribes to it before enabling audio
notifications; the firmware refreshes it every five seconds. Android pairs the device clock with
UTC to timestamp offline backlog chunks and keeps storage-pressure UI/notification state current.
The resulting uncertainty travels in HTTP metadata; device monotonic time remains the ordering
authority within a boot session. The current reply characteristic accepts
flow-controlled raw 16 kHz mono PCM16 blocks; Android validates and strips the WAV container before
sending.

## Acknowledgement invariant

An Android `ack(N)` means every sequence up to and including `N` is durably stored and CRC-validated. The device may reclaim only chunks whose final sequence is at or below `N`. Server upload acknowledgement never directly changes wearable retention.
The firmware rejects an ACK beyond either the highest sequence notified on that connection or its
next unallocated sequence. Sensitive GATT reads, writes, and audio transmission require an
encrypted link. This bounds accidental or forged forward acknowledgements but does not replace the
planned application-layer authenticated channel.

## Clock handling

The device stores a monotonic microsecond timestamp. Android reads current device monotonic time
before subscribing, calculates UTC with an uncertainty estimate, and persists that boot-session
anchor. The anchor is reused for delayed chunks from the same session. If the phone never observed
a prior boot session, it uses receipt time with ten years of uncertainty; this preserves honest
provenance instead of inventing wall-clock precision. Versioned anchor corrections remain a future
schema extension.

## Compatibility

Android ignores unknown packet types only when the high bit is set (optional extension) and rejects
unknown required types. The status object and packet envelope both expose protocol version 1; a
multi-version negotiation handshake is reserved, not implemented in this MVP.
