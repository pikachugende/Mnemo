# HTTP ingest API v1

## Authentication

Android upload uses a scoped bearer token created during device enrollment. That token is bound to
a `device_id` and may only ingest/read its own synchronization state. UI-memory and administrator
tokens are separate.

After one-time bootstrap, an administrator creates scoped memory/UI tokens with
`POST /v1/admin/tokens` and can revoke them with `DELETE /v1/admin/tokens/{token_id}`. Raw tokens
are shown once and only their SHA-256 digests are stored.

## Upload a chunk

`PUT /v1/ingest/chunks/{chunk_id}`

Headers:

- `Authorization: Bearer ...`
- `Idempotency-Key: <chunk UUID>`
- `Digest: sha-256=<base64 digest>`
- `Content-Type: audio/ogg; codecs=opus` for wearable audio, or `audio/wav` for an explicit phone capture
- `X-Mnemo-Metadata: <base64url canonical JSON>`

The metadata contains device/session IDs, first/final source sequence, monotonic/UTC timing,
duration, codec parameters, recording kind, and clock uncertainty.
Phone capture uses a standalone PCM16 WAV chunk with `codec=wav`, its actual 16 kHz or 48 kHz
sample rate, one channel, a unique session ID, sequence zero, and `recording_kind=ambient`.

Responses:

- `201`: object committed and processing job created;
- `200`: exact object already committed;
- `403`: token/device identity mismatch;
- `409`: same chunk ID with different digest or immutable metadata;
- `410`: the chunk ID is tombstoned and must not be recreated;
- `422`: non-canonical chunk UUID, invalid metadata, or content digest mismatch;
- `507`: storage safety threshold reached.

The API fsyncs the object and commits its database record before returning `200/201`.

## Resume state

`GET /v1/ingest/devices/{device_id}/state` returns accepted chunk IDs and the highest contiguous source sequence. The phone still retains local files according to its own retention policy; this endpoint repairs acknowledgement loss.
Deleted/tombstoned chunk rows still count toward this sequence cursor, so a privacy deletion cannot
make synchronization history move backwards or cause the phone to recreate deleted evidence.

## Query surfaces

- `GET /v1/events?from=&to=&person=&topic=&q=`
- `GET /v1/facts?subject=&predicate=&at=&current_only=`
- `GET /v1/events/{event_id}`
- `GET /v1/search?q=&from=&to=&person=&topic=`
- `POST /v1/chat`
- `GET /v1/tasks?state=open`
- `GET /v1/summaries/{period}`
- `DELETE /v1/events/{event_id}`

Chat answers contain `citations[]` with event ID, evidence quote, start/end timestamp, and score. A generated sentence that cannot be traced to retrieved evidence must be marked as an inference or omitted.
