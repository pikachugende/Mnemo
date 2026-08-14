# Security policy

Mnemo processes ambient audio, transcripts, personal relationships, tasks, and inferred facts.
A vulnerability can expose substantially more than an ordinary application account. The project
is an unaudited engineering MVP and must not be exposed directly to the public internet.

## Reporting a vulnerability

Do not open a public issue, discussion, or pull request for a suspected vulnerability. If GitHub's
**Report a vulnerability** option is enabled for this repository, use it to create a private report.
Otherwise contact the maintainer privately through the repository owner's GitHub profile and share
only enough information to establish a secure follow-up channel.

Include affected component/version, impact, prerequisites, reproduction steps using synthetic data,
and any suggested mitigation. Never send real recordings, transcripts, credentials, private keys,
database exports, or model caches.

This is a volunteer MVP and no response SLA is promised. Please allow time for acknowledgement and
coordinated remediation before public disclosure.

## Current security boundary

- BLE transport requires an encrypted bonded link, but the current Just Works pairing mode does not
  provide strong protection against an active pairing-time attacker.
- Android stores audio in app-private storage and wraps tokens with Android Keystore; database/file
  encryption at rest remains a production requirement.
- Backend deployments require TLS, including across a private VPN, scoped tokens, encrypted
  volumes/backups, restricted model endpoints, and rotated bootstrap credentials.
- Model output and transcripts are untrusted. Citation checks reduce prompt-injection and
  hallucination risk, but do not eliminate it.
- Deletion covers online derivatives, but already-created offline backups follow the operator's
  documented retention schedule.

Read [docs/threat-model.md](docs/threat-model.md) before evaluating or deploying the system.
