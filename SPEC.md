# Olushun: design

Agreed in the design interview, 2026-12-20.

## Product

- Android DAW for MIDI tracks, instruments and effects. Free, open source, GPL.
- All code is written by Claude Code, which also makes the technical choices.
- Test device: OnePlus Pad 3 (Android 17), over USB. Landscape tablet first.
- Languages: German and English.
- The interface is always dark (design brief under `.impeccable/surfaces`).
- GitHub repository: private until it plays a note on the tablet, then public.

## Version 1

- Timeline where clips are placed and repeated left to right. No clip launcher.
- Clips hold piano-roll notes. Drums are edited in the piano roll with drum names as rows (Ableton style).
- One tempo per song, undo, project saving, mixer, WAV export, USB MIDI keyboard.
- Built in: synth, sampler, drum sampler, EQ, delay, reverb, limiter, compressor.
- The sampler takes Ableton Live's Sampler as its model (added 2026-12-21; own implementation and look): zones over
  keys and velocities, root key and tuning, start, end, loop (forward or back and forth, with crossfade), reverse,
  and the synth's filters, envelopes, LFOs, unison and arpeggiator. No warping or slicing.
- Each track has a fixed chain: EQ, compressor, delay, reverb. The limiter sits on the sum.
- The synth takes the Access Virus as its model (own implementation: no ROM emulation, no Access name, logo or presets).

### Plugins

- WebAssembly plugins (WebCLAP) and AAP (Audio Plugins For Android).
- Added from an online catalog (a list in the GitHub repository, only plugins tested on the tablet)
  or from a file outside the catalog.
- A plugin shows its own screen; plain sliders are the fallback.

### Play input

- The whole Tonnetz plugin, rebuilt natively (source: `C:\LLM Artefakte\Plugins Audio\Tonnetz`):
  lattice, keyboard, fretboard, key and scale selection, notes, intervals, triads, hold, chord path,
  step sequencer, scale designer. Its custom scale files still load.
- Switch between lattice, keyboard, fretboard and drum pads; the panel can be hidden.
- Taps can be recorded into the piano roll: metronome, one-bar count-in, optional quantize.
- The step sequencer creates a clip on the selected track.

## Not in version 1

Audio recording, automation, MIDI file import and export, clip launcher.

## Technical choices

- Kotlin and Jetpack Compose for the interface; own C++ audio engine on Oboe.
- The engine treats every plugin as CLAP. WebCLAP runs through
  [wclap-bridge](https://github.com/WebCLAP/wclap-bridge) on Wasmtime.
- Package name: `io.github.taxuslapis.olosun`.

## Unproven (checked by step 1 where possible)

- wclap-bridge has only been properly tested on macOS.
- Plugin web screens inside Android WebView are untried.
- AAP's host API is not stable, and AAP audio can glitch.

## Build order

Each step is tested on the tablet.

1. One WebCLAP plugin plays a note.
2. Tracks, timeline, piano roll, mixer, saving.
3. Built-in instruments and effects.
4. Tonnetz input and recording.
5. AAP, online catalog, WAV export, USB keyboard.

## Synthesizer (step 3, answers of 2026-12-20)

Own implementation, oriented on the Access Virus (no ROM emulation, no Access name, logo or presets).

- Two to three oscillators plus sub-oscillator.
- HyperSaw-style stacked saws and unison, wavetables and FM.
- Two filters with saturation, serial or parallel.
- Modulation matrix with several LFOs and envelopes.
- Built in: arpeggiator (synced to the song tempo), distortion, chorus and phaser.
- Own presets for plucks, trance leads, pads, basses, acid and sequences.
- Interface: one tab per section with large, finger-sized knobs.
- Each oscillator draws its waveform large.
- Own waveforms can be loaded from a WAV file (single cycle, or a wavetable of 2048-sample frames with a position control) and are stored with the project.
