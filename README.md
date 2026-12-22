# Olushun

A free, open-source DAW for Android with plugin support, in early development. The design is in [SPEC.md](SPEC.md).

So far: timeline, piano roll and mixer; a built-in synthesizer, sampler and drum sampler with EQ, compressor,
delay, reverb and a limiter; a playing area with tone lattice, keyboard, fretboard and pads, chord path, step
sequencer and scale designer; recording with count-in and quantize; USB MIDI keyboards; WAV export; WebCLAP
instruments from a `.wasm` file or a `.tar.gz` bundle, with plain knobs.

A plugin that brings its own page (CLAP webview) shows it in the app; plugin timers are not supported yet.
Plugins tried on a tablet are listed in [catalog.json](catalog.json); the app reads that list from GitHub when the
catalog is opened and only accepts the listed bytes.

Instruments of other installed apps (AAP, Audio Plugins For Android) are listed in the same place, with their
own view or plain knobs. What a plugin remembers beyond its knobs is kept with the song. `scripts/aap-test.sh` plays one on the connected device.

## Build

Needs Android SDK 36, NDK 29.0.14206865, CMake 4.1.2 and a JDK (Android Studio's works). arm64 devices, Android 11 or newer.

```bash
git clone --recursive https://github.com/TaxusLapis/olosun.git
cd olosun
./gradlew assembleDebug           # app
cmd /c scripts\host-test.bat      # synth, drum and effect tests on the PC (MSVC, no device)
bash scripts/device-test.sh       # engine test on a connected device (Git Bash on Windows)
```

## License

GPL-3.0, see [LICENSE](LICENSE). Bundled and linked third-party parts keep their own licenses:

- [wclap-bridge](https://github.com/WebCLAP/wclap-bridge) (BSL-1.0, submodule)
- [Wasmtime](https://wasmtime.dev/) (Apache-2.0 with LLVM exception, downloaded at build time)
- [Oboe](https://github.com/google/oboe) (Apache-2.0)
- Test synth `clack_plugin_polysynth.wasm` from [Clack](https://github.com/prokopyl/clack) (MIT,
  [license](app/src/main/assets/clack-LICENSE-MIT.txt))
