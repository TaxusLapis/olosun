#!/usr/bin/env bash
# Builds engine_test and runs it on the connected tablet. Run from the project folder.
set -euo pipefail
SDK=${ANDROID_HOME:-/c/Android/Sdk}
ADB=$SDK/platform-tools/adb.exe
export JAVA_HOME=${JAVA_HOME:-'C:\Program Files\Android\Android Studio\jbr'}
export MSYS_NO_PATHCONV=1   # keep /data/... paths as they are in Git Bash
./gradlew --console=plain -q assembleDebug
build=$(dirname "$(ls -t app/.cxx/Debug/*/arm64-v8a/build.ninja | head -1)")
"$SDK/cmake/4.1.2/bin/cmake.exe" --build "$build" --target engine_test synth_test fx_test
exe=$(ls -t app/build/intermediates/cxx/Debug/*/obj/arm64-v8a/engine_test | head -1)
stl=$SDK/ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so
dir=/data/local/tmp/olosun
"$ADB" shell mkdir -p $dir/cache $dir/polysynth
"$ADB" push "$exe" $dir/engine_test >/dev/null
"$ADB" push "$(cygpath -m "$stl")" $dir/ >/dev/null
# as a folder with module.wasm, the way the app keeps plugins
"$ADB" push app/src/main/assets/clack_plugin_polysynth.wasm $dir/polysynth/module.wasm >/dev/null
"$ADB" shell "cd $dir && chmod 755 engine_test && LD_LIBRARY_PATH=. ./engine_test $dir/polysynth $dir/cache"
synth=$(ls -t app/build/intermediates/cxx/Debug/*/obj/arm64-v8a/synth_test | head -1)
"$ADB" push "$synth" $dir/synth_test >/dev/null
"$ADB" shell "cd $dir && chmod 755 synth_test && LD_LIBRARY_PATH=. ./synth_test"
fx=$(ls -t app/build/intermediates/cxx/Debug/*/obj/arm64-v8a/fx_test | head -1)
"$ADB" push "$fx" $dir/fx_test >/dev/null
"$ADB" shell "cd $dir && chmod 755 fx_test && LD_LIBRARY_PATH=. ./fx_test"
