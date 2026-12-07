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

add_library(hopline_audio SHARED opus_jni.c)
target_link_libraries(hopline_audio PRIVATE opus)
target_compile_options(hopline_audio PRIVATE -Wall -Wextra -Werror)
