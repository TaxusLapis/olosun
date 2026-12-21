cmake_minimum_required(VERSION 3.28)
project(olosun LANGUAGES C CXX)

# audio code misses its deadline without optimisation, so debug builds get it too
add_compile_options(-O2)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)
cmake_policy(SET CMP0135 NEW)
FetchContent_Declare(wasmtime
    URL https://github.com/bytecodealliance/wasmtime/releases/download/v51.0.2/wasmtime-v51.0.2-aarch64-android-c-api.tar.xz
    URL_HASH SHA256=8784568a571ac71b7222bd3c0227f8dbb38569f7bdf9c3f1662d475aedcef1e8)
FetchContent_MakeAvailable(wasmtime)

# wclap-bridge's own CMakeLists rejects Android, so its sources are built here. It was written for Wasmtime 39;
# the differences up to 51 are patched into a copy, so the submodule stays untouched.
set(BRIDGE ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/wclap-bridge)
set(PORT ${CMAKE_CURRENT_BINARY_DIR}/bridge/source)
file(COPY ${BRIDGE}/source DESTINATION ${CMAKE_CURRENT_BINARY_DIR}/bridge)

function(port file old new)
    file(READ ${PORT}/${file} code)
    string(FIND "${code}" "${old}" at)
    if(at EQUAL -1)
        message(FATAL_ERROR "wclap-bridge changed: '${old}' not found in ${file}")
    endif()
    string(REPLACE "${old}" "${new}" code "${code}")
    file(WRITE ${PORT}/${file} "${code}")
endfunction()

set(W wclap-instance-wasmtime/wclap-instance-wasmtime)
port(${W}.cpp "WASMTIME_WASI_DIR_PERMS_READ|WASMTIME_WASI_DIR_PERMS_WRITE, WASMTIME_WASI_FILE_PERMS_READ|WASMTIME_WASI_FILE_PERMS_WRITE" "true")
port(${W}.cpp "WASMTIME_WASI_DIR_PERMS_READ, WASMTIME_WASI_FILE_PERMS_READ" "false")
port(${W}.cpp "continueChecker(wasmtime_context_t *context" "continueChecker(const wasmtime_context_t *context")
port(${W}.h "continueChecker(wasmtime_context_t *context" "continueChecker(const wasmtime_context_t *context")

# Wasmtime 51 checks this buffer length; the bridge always passed 1.
port(${W}.h "argsAndResults, 1, &trap" "argsAndResults, argN, &trap")

add_library(plugin_host STATIC plugin_host.cpp engine.cpp synth.cpp wavetable.cpp drums.cpp fx.cpp webview_stub.cpp ${PORT}/wclap-bridge.cpp ${PORT}/${W}.cpp)
target_include_directories(plugin_host PUBLIC
    ${BRIDGE}/include
    ${BRIDGE}/modules/clap/include)
target_include_directories(plugin_host PRIVATE
    ${BRIDGE}/modules/wclap-cpp/include
    ${BRIDGE}/modules/webview-gui/include
    ${BRIDGE}/modules/choc
    ${wasmtime_SOURCE_DIR}/include)
target_link_libraries(plugin_host PUBLIC ${wasmtime_SOURCE_DIR}/lib/libwasmtime.a log dl m)

find_package(oboe REQUIRED CONFIG)
add_library(olosun SHARED native.cpp)
target_link_libraries(olosun PRIVATE plugin_host oboe::oboe)

add_executable(engine_test EXCLUDE_FROM_ALL engine_test.cpp)
target_link_libraries(engine_test PRIVATE plugin_host)
add_executable(synth_test EXCLUDE_FROM_ALL synth_test.cpp synth.cpp wavetable.cpp)
add_executable(fx_test EXCLUDE_FROM_ALL fx_test.cpp fx.cpp drums.cpp)
