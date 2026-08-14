# Roadmap

Planned work beyond the current MVP. Each entry has a tracking issue; this file exists so the
direction is versioned with the code rather than living only in the tracker.

Nothing here is scheduled or promised. `docs/mvp-scope.md` remains the authority on what the first
hardware build does and does not do, and several items below are listed there as non-goals *for
that build*. Being on this roadmap does not move an item into the MVP.

## Near term

| Feature | Issue | Why it is next |
|---|---|---|
| English UI and localizable strings | [#4](https://github.com/pikachugende/Mnemo/issues/4) | The app is German on every device today. The longer new screens ship with hardcoded literals, the larger the extraction gets. |
| Speaker identification | [#5](https://github.com/pikachugende/Mnemo/issues/5) | Transcription providers already carry an optional speaker label that nothing consumes, so the groundwork exists. |
| Proactive reminders and insights | [#6](https://github.com/pikachugende/Mnemo/issues/6) | Tasks and reminders are extracted but never surfaced unprompted; the worker already has an idle path to hang analysis on. |

## Later

| Feature | Issue | Notes |
|---|---|---|
| Calendar, mail, and desktop sources | [#7](https://github.com/pikachugende/Mnemo/issues/7) | `MemoryEvent.source_type` and `source_refs` were designed for exactly this. Each source needs its own retention and deletion story. |
| Wake word or voice-triggered Ask | [#8](https://github.com/pikachugende/Mnemo/issues/8) | Always-on keyword spotting changes both the power budget and the privacy story. Measure before committing. |
| Configurable assistant persona | [#9](https://github.com/pikachugende/Mnemo/issues/9) | Tone and naming only. Persona must never loosen the citation and evidence rules. |

## Far future

| Feature | Issue | Notes |
|---|---|---|
| iOS gateway app | [#10](https://github.com/pikachugende/Mnemo/issues/10) | The BLE and HTTP contracts are versioned, so a second gateway needs no firmware or backend change. iOS background BLE decides whether the durability invariant holds. |
| Desktop app for macOS and Windows | [#11](https://github.com/pikachugende/Mnemo/issues/11) | A viewer over the existing `/v1` API needs no backend work. Whether it also captures is the open question. |

## Constraints that apply to all of it

These are the properties the current design is built around. A feature that cannot hold them needs
an explicit decision to change the design, not a quiet exception.

- **Acknowledge only after the next layer has committed.** Any new capture source or gateway
  inherits this. See `docs/architecture.md`.
- **Model output stays untrusted.** Facts and tasks need an evidence quote that appears in the
  transcript; answers cite event IDs or are marked as inference. `backend/tests/test_llm_safety.py`
  enforces this.
- **Local-first stays the default.** Any external provider or telemetry is an explicit, documented
  opt-in, and the system stays useful with no LLM endpoint configured.
- **Deletion keeps working.** New record types need tombstone and scrub behaviour, or deleting a
  memory silently leaves copies behind.
- **Wire changes are versioned.** A protocol change means a version bump plus matching updates in
  both implementations and the `protocol/*.md` contract.
