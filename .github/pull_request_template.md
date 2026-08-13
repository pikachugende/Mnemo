## What changed

<!-- Describe the problem and the focused solution. -->

## Privacy and security

<!-- Note any effect on capture, consent, credentials, storage, providers, retention, or deletion. -->

- [ ] No real recordings, transcripts, secrets, device identifiers, or private network details are included.
- [ ] External network/model behavior remains explicit opt-in, or the change does not add any.
- [ ] Protocol or data-model compatibility and migration effects are documented, or are not applicable.

## Verification

<!-- List exact commands and hardware checks. Mark target-only checks as pending. -->

- [ ] `make backend-lint` (if Python changed)
- [ ] `make backend-test` (if backend or protocol behavior changed)
- [ ] `make firmware-host-test` (if portable firmware/protocol code changed)
- [ ] `cd android && ./gradlew testDebugUnitTest` (if Android changed)
- [ ] Documentation reflects any remaining validation boundary.
