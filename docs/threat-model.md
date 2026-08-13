# Threat model

Mnemo stores exceptionally sensitive data. The expected adversaries include a lost device or phone, another nearby BLE central, a malicious device on the LAN, a compromised model service, accidental public exposure, over-broad logs/backups, and an authorized user requesting deletion that derived data fails to honor.

## Required controls before real-world use

- Hardware microphone cutoff plus non-disableable recording indicator.
- BLE link encryption is enforced in the MVP. Before real-world use, add authenticated pairing beyond Just Works where the enclosure permits it, key rotation, and application-layer authenticated encryption with replay protection.
- The MVP keeps audio in app-private storage and wraps tokens with Android Keystore. Before
  real-world use, add Keystore-wrapped database/file encryption keys as well.
- TLS to the backend even on a private LAN; short-lived scoped device tokens.
- Content hashes, idempotency keys, audit log, rate limits, and request size limits.
- Backend volume encryption, encrypted backups, secret rotation, and no transcript/audio in application logs.
- Provider allowlist: sending data to an external model must be an explicit opt-in.
- Retention and deletion jobs that cover audio, transcripts, events, facts, embeddings, caches, exports, and backups according to documented policy.
- Prompt-injection resistance: transcript text is untrusted data, never tool instructions.

The MVP scaffolds these boundaries but is not security-audited. Do not expose it directly to the public internet.
