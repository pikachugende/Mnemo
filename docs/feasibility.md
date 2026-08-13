# Feasibility and engineering constraints

## Audio and storage budget

Raw 16 kHz, mono, 16-bit PCM is 32,000 bytes/s, about 2.76 GB/day. It is unsuitable for continuous BLE transfer and quickly fills storage. Opus at 16 to 24 kbit/s is about 173 to 259 MB/day before framing. A 32 GB card therefore has a theoretical multi-month buffer; filesystem overhead, reserve space, and wear policy reduce that.

The reference firmware currently uses 20 kbit/s VBR Opus for ambient and push-to-talk audio. Speech recognition quality must be compared at 12, 16, 20, and 24 kbit/s with the selected microphone and German test material before tuning this default.

## Battery reality

The board vendor lists active BLE current on the order of tens of milliamps and roughly 102 mA for the Sense expansion-board configuration. Actual current depends on CPU frequency, codec load, radio interval, SD writes, amplifier shutdown, and regulator losses. A small wearable cell should not be assumed to last 24 hours.

The product design calls for two capture policies:

- `CONTINUOUS`: always encode and journal;
- `VOICE_ACTIVITY`: keep a short pre-roll and store/transfer only speech regions.

The checked-in firmware implements `CONTINUOUS`; `VOICE_ACTIVITY` with pre-roll remains a measured follow-up because a weak VAD can silently lose speech. Voice activity mode is expected to be the practical daily default. The product target is an always-ready device that preserves speech around detected activity, not necessarily silence all day. A real power profile must be measured with a power analyzer.

## BLE budget

At 20 kbit/s, payload averages about 2.5 kB/s, well within a healthy BLE connection. The protocol does not rely on ideal throughput: Android requests a 247-byte MTU and high connection priority, the wearable retains chunks until acknowledged, and it can catch up later.

## Speaker and echo

The XIAO has no speaker power stage. The reference build assumes a MAX98357A-class I2S amplifier, a small 8-ohm speaker, an amplifier shutdown pin, and separate attention to supply noise. Push-to-talk is half-duplex in the MVP: microphone capture pauses while synthesized speech plays. Full-duplex acoustic echo cancellation is deferred.

## Speaker identification

Whisper does not identify speakers. The compatible transcription adapter preserves speaker labels when a server returns them, so segmentation can use those labels. Built-in diarization and “which voice is mine?” enrollment are not implemented in this MVP; they require enough clean speech, an enrolled voice sample, and explicit confidence handling. A future implementation must retain `speaker_0`, `speaker_1`, etc. when identity is uncertain and must never silently assign a person based only on an LLM guess.

## Legal and social constraint

The software cannot determine whether recording is lawful or appropriate. Production hardware must include a physical microphone cutoff and unambiguous indicator. The backend implements configurable raw-audio retention and deletion propagation; an export UI is still a production requirement. Users are responsible for notice/consent and local requirements.

## Hardware validation gates

Before calling the wearable daily-ready, measure:

1. 24-hour current trace for both capture modes;
2. no-loss recovery after 100 forced BLE disconnects;
3. SD wear and corruption behavior under brownout;
4. enclosure temperature and RF range against the body;
5. German WER across indoor, outdoor, car, and multi-speaker samples;
6. microphone/speaker interference and button debounce;
7. 72-hour Android background survival on at least Pixel, Samsung, and one aggressively managed OEM device.
