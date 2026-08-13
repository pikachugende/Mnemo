# Wearable hardware and firmware

## Reference bill of materials

- Seeed Studio XIAO ESP32-S3 Sense (8 MB PSRAM/8 MB flash, PDM microphone, microSD)
- FAT32 microSD, up to the 32 GB size documented by Seeed
- MAX98357A-compatible I2S class-D amplifier and 8-ohm, 0.5 to 1 W speaker
- normally-open momentary push button
- latching slide switch rated for the battery current
- external indicator LED plus 1 kΩ resistor
- protected 3.7 V LiPo; choose capacity only after measuring the finished build
- enclosure with an unobstructed microphone port and isolated speaker cavity

## Wiring used by `mnemo_config.h`

| Function | XIAO signal | GPIO | Wiring |
|---|---:|---:|---|
| PDM microphone data | Sense internal | 41 | already routed on Sense board |
| PDM microphone clock | Sense internal | 42 | already routed on Sense board |
| microSD CS | Sense internal | 21 | already routed on Sense board |
| microSD SCK/MISO/MOSI | Sense internal | 7/8/9 | already routed on Sense board |
| question/bookmark button | D0 | 1 | button to GND; internal pull-up enabled |
| optional software privacy input | D1 | 2 | switch to GND pauses capture; open records |
| recording LED | D2 | 3 | GPIO → 1 kΩ → LED → GND |
| amplifier shutdown | D3 | 4 | MAX98357A SD/EN |
| amplifier BCLK | D4 | 5 | MAX98357A BCLK |
| amplifier LRCLK | D5 | 6 | MAX98357A LRC |
| amplifier data | D6 | 43 | MAX98357A DIN |

Connect amplifier and XIAO grounds. Power the amplifier within the exact module's rated range;
do not assume every MAX98357A breakout accepts the same wiring or gain strapping.

## Privacy switch

The integrated Sense microphone is powered through the expansion board, so a GPIO switch is a
software pause, not a galvanic microphone cutoff. For an unambiguous physical privacy control,
use the latching switch as a master power cutoff. If recording must remain impossible while USB
is attached, use an external PDM microphone whose VDD is physically switched (and update the two
mic pins), or build an interposer that physically interrupts the Sense microphone clock/supply.
Do not label a software-only input as a hardware privacy switch.

## Build and flash

Install ESP-IDF 5.4 to 6.0 and then run:

```bash
idf.py set-target esp32s3
idf.py build
idf.py -p /dev/ttyACM0 flash monitor
```

The managed `esp_audio_codec` dependency supplies the Opus encoder. Format the microSD as FAT32
before first boot. The device commits a recovery sidecar every second. After an unclean shutdown,
complete Ogg pages are repaired with an EOS page and re-indexed; at most the audio since the last
one-second checkpoint can be absent.

A short press bookmarks the current moment. Hold for at least 300 ms, wait for the short prompt
tone, and speak; release to submit the question. A single question turn is capped at 30 seconds.
After that cap, or if privacy/storage/speaker playback interrupts the question, capture stays
latched off until the button is released.
