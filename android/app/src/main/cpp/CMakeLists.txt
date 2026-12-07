cmake_minimum_required(VERSION 3.22.1)
project(hopline_audio C)

# libopus is fetched once per checkout, verified against the SHA-256 published in
# https://downloads.xiph.org/releases/opus/SHA256SUMS.txt, and shared by every ABI build.
set(OPUS_VERSION 1.6.1)
set(OPUS_SHA256 6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1)
set(OPUS_URL "https://downloads.xiph.org/releases/opus/opus-${OPUS_VERSION}.tar.gz")

get_filename_component(HOPLINE_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../../.." ABSOLUTE)
set(OPUS_CACHE "${HOPLINE_ROOT}/build/third_party")
set(OPUS_TARBALL "${OPUS_CACHE}/opus-${OPUS_VERSION}.tar.gz")
set(OPUS_SOURCE "${OPUS_CACHE}/opus-${OPUS_VERSION}")

file(MAKE_DIRECTORY "${OPUS_CACHE}")
file(LOCK "${OPUS_CACHE}/opus.lock" GUARD FILE TIMEOUT 600)
if(NOT EXISTS "${OPUS_SOURCE}/CMakeLists.txt")
    file(DOWNLOAD "${OPUS_URL}" "${OPUS_TARBALL}"
        EXPECTED_HASH SHA256=${OPUS_SHA256}
        TLS_VERIFY ON
        STATUS OPUS_DOWNLOAD_STATUS)
    list(GET OPUS_DOWNLOAD_STATUS 0 OPUS_DOWNLOAD_CODE)
    if(NOT OPUS_DOWNLOAD_CODE EQUAL 0)
        message(FATAL_ERROR "Downloading ${OPUS_URL} failed: ${OPUS_DOWNLOAD_STATUS}")
    endif()
    file(ARCHIVE_EXTRACT INPUT "${OPUS_TARBALL}" DESTINATION "${OPUS_CACHE}")
endif()
file(LOCK "${OPUS_CACHE}/opus.lock" RELEASE)

# Classic Opus only: no neural PLC/DRED/OSCE (no model blobs), no tools, static library.
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_DRED OFF CACHE BOOL "" FORCE)
set(OPUS_OSCE OFF CACHE BOOL "" FORCE)
set(OPUS_DEEP_PLC OFF CACHE BOOL "" FORCE)
add_subdirectory("${OPUS_SOURCE}" "${CMAKE_CURRENT_BINARY_DIR}/opus" EXCLUDE_FROM_ALL)

# RNNoise (noise reduction) from its GitHub release. Xiph publishes no checksum for it, so the
# SHA-256 below was taken from the first download (trust on first use) and pins that tarball.
# The tarball ships its trained model as C source (src/rnnoise_data.c); nothing else is fetched.
set(RNNOISE_VERSION 0.2)
set(RNNOISE_SHA256 90fce4b00b9ff24c08dbfe31b82ffd43bae383d85c5535676d28b0a2b11c0d37)
set(RNNOISE_URL "https://github.com/xiph/rnnoise/releases/download/v${RNNOISE_VERSION}/rnnoise-${RNNOISE_VERSION}.tar.gz")
set(RNNOISE_TARBALL "${OPUS_CACHE}/rnnoise-${RNNOISE_VERSION}.tar.gz")
set(RNNOISE_SOURCE "${OPUS_CACHE}/rnnoise-${RNNOISE_VERSION}")

file(LOCK "${OPUS_CACHE}/rnnoise.lock" GUARD FILE TIMEOUT 600)
if(NOT EXISTS "${RNNOISE_SOURCE}/src/denoise.c")
    file(DOWNLOAD "${RNNOISE_URL}" "${RNNOISE_TARBALL}"
        EXPECTED_HASH SHA256=${RNNOISE_SHA256}
        TLS_VERIFY ON
        STATUS RNNOISE_DOWNLOAD_STATUS)
    list(GET RNNOISE_DOWNLOAD_STATUS 0 RNNOISE_DOWNLOAD_CODE)
    if(NOT RNNOISE_DOWNLOAD_CODE EQUAL 0)
        message(FATAL_ERROR "Downloading ${RNNOISE_URL} failed: ${RNNOISE_DOWNLOAD_STATUS}")
    endif()
    file(ARCHIVE_EXTRACT INPUT "${RNNOISE_TARBALL}" DESTINATION "${OPUS_CACHE}")
endif()
file(LOCK "${OPUS_CACHE}/rnnoise.lock" RELEASE)

# The library sources from RNNoise's Makefile.am, without the x86 run-time CPU detection (which
# needs per-file SIMD flags): arm64 uses its NEON path, other ABIs the portable C path.
add_library(rnnoise STATIC
    "${RNNOISE_SOURCE}/src/denoise.c"
    "${RNNOISE_SOURCE}/src/rnn.c"
    "${RNNOISE_SOURCE}/src/pitch.c"
    "${RNNOISE_SOURCE}/src/kiss_fft.c"
    "${RNNOISE_SOURCE}/src/celt_lpc.c"
    "${RNNOISE_SOURCE}/src/nnet.c"
    "${RNNOISE_SOURCE}/src/nnet_default.c"
    "${RNNOISE_SOURCE}/src/parse_lpcnet_weights.c"
    "${RNNOISE_SOURCE}/src/rnnoise_data.c"
    "${RNNOISE_SOURCE}/src/rnnoise_tables.c")
# rnnoise_compat supplies os_support.h, which the 0.2 release includes but does not ship.
target_include_directories(rnnoise
    PUBLIC "${RNNOISE_SOURCE}/include"
    PRIVATE "${RNNOISE_SOURCE}/src" "${CMAKE_CURRENT_LIST_DIR}/rnnoise_compat")
target_compile_options(rnnoise PRIVATE -O3 -w)

add_library(hopline_audio SHARED opus_jni.c denoise_jni.c)
target_link_libraries(hopline_audio PRIVATE opus rnnoise m)
target_compile_options(hopline_audio PRIVATE -Wall -Wextra -Werror)
