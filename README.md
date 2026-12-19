# DJ PRO MIXER

Two-deck Android DJ app with Pioneer DDJ-SB3 support over USB.

## Features

- Scrolling waveforms with beat grid, cues and loops; drag to scrub, tap the strip to jump
- Library from your phone's music with search and a BPM column; ANALYZE ALL fills in every BPM
- Automatic BPM and beat-grid detection, SYNC (tempo plus beat alignment)
- Tempo fader (8, 16 or 50 percent) with key lock
- Per channel: trim, 3-band EQ, DJ filter, reverb, volume fader, level meter
- Crossfader and master level
- Loops (in, out, reloop, halve, double, auto loops from 1/8 to 16 beats)
- 8 hot cues, beat jump, 8 built-in sampler sounds
- DDJ-SB3 over USB MIDI, with a direct-USB fallback and an INFO screen
- OUT button to pick where the sound goes

## Build

Push to `main`: the workflow in `.github/workflows/build-apk.yml` builds the APK and
publishes it under Releases. Or open the folder in Android Studio and run.

## DDJ-SB3 mapping

Edit the constants at the bottom of `MidiMapper.kt`. The top bar shows the last raw MIDI message.

## Not included

- Headphone cue / split output (Android cannot send one app to two outputs at once)
- Scratching, slicer, beat FX other than reverb, 4-deck mode, microphone input, recording
