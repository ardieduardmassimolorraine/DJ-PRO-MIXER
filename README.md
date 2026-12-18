# DJ PRO MIXER

Two-deck Android DJ app with Pioneer DDJ-SB3 support over USB MIDI.

## Features

- Two decks: load any audio file, play/pause, CDJ-style cue, seek bar
- Tempo fader with selectable range (8, 16, 50 percent) and key lock
- Channel volume faders, 3-band EQ per deck, crossfader
- Pioneer DDJ-SB3 mapped over Android's MIDI API (plug in with a USB-C OTG cable)
- The top bar shows the last raw MIDI message, so you can remap anything

## Build

Open the folder in Android Studio and run, or push to GitHub: the workflow in
`.github/workflows/build-apk.yml` builds `app-debug.apk` and attaches it to the run
(Actions tab, open the latest run, Artifacts).

## DDJ-SB3 mapping

Edit the constants at the bottom of `MidiMapper.kt`.

| Control | MIDI |
| --- | --- |
| Play | note 0x0B, channel 1 or 2 |
| Cue | note 0x0C, channel 1 or 2 |
| Tempo slider | CC 0x00 (+0x20 LSB), channel 1 or 2 |
| Channel fader | CC 0x13 (+0x20 LSB), channel 1 or 2 |
| EQ high / mid / low | CC 0x07 / 0x0B / 0x0F (+0x20 LSB), channel 1 or 2 |
| Crossfader | CC 0x1F (+0x20 LSB), channel 7 |
| Load A / B | note 0x46 / 0x47, channel 7 |

## Limits

- No BPM detection, sync, loops, hot cues, jog wheels or effects yet
- The EQ uses the phone's system equalizer, so its cut depth depends on the phone
- Audio plays through the phone's normal output; the controller's own sound card is only used if Android routes to it
