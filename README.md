# Olóṣun

A free, open-source DAW for Android with plugin support. Early development: so far a single WebCLAP
synthesizer plays one note on a tablet. The design is in [SPEC.md](SPEC.md).

## Build

Needs Android SDK 36, NDK 29.0.14206865, CMake 4.1.2 and a JDK (Android Studio's works). arm64 devices, Android 11 or newer.

```bash
git clone --recursive https://github.com/TaxusLapis/olosun.git
cd olosun
./gradlew assembleDebug           # app
bash scripts/device-test.sh       # plugin host test on a connected device (Git Bash on Windows)
```

## License

GPL-3.0, see [LICENSE](LICENSE). Bundled and linked third-party parts keep their own licenses:

- [wclap-bridge](https://github.com/WebCLAP/wclap-bridge) (BSL-1.0, submodule)
- [Wasmtime](https://wasmtime.dev/) (Apache-2.0 with LLVM exception, downloaded at build time)
- [Oboe](https://github.com/google/oboe) (Apache-2.0)
- Test synth `clack_plugin_polysynth.wasm` from [Clack](https://github.com/prokopyl/clack) (MIT,
  [license](app/src/main/assets/clack-LICENSE-MIT.txt))
