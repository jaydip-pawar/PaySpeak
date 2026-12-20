cmake_minimum_required(VERSION 3.22.1)
project(payspeak_opus LANGUAGES C)

# Vendor BSD-3-Clause libopus (v1.5.2) as static library
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_DISABLE_INTRINSICS ON CACHE BOOL "" FORCE)
set(OPUS_FIXED_POINT ON CACHE BOOL "" FORCE)
set(OPUS_ENABLE_FLOAT_API OFF CACHE BOOL "" FORCE)

add_subdirectory(third_party/opus ${CMAKE_CURRENT_BINARY_DIR}/opus EXCLUDE_FROM_ALL)
target_compile_options(opus PRIVATE -O3)

# JNI bridge combining libopus (BSD-3-Clause) + Sonic (Apache-2.0)
add_library(payspeak_opus SHARED
    payspeak_opus_jni.c
    third_party/sonic/sonic.c
)

target_include_directories(payspeak_opus PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/opus/include
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/sonic
)

target_link_libraries(payspeak_opus PRIVATE opus m log)

target_compile_options(payspeak_opus PRIVATE -O3 -fvisibility=hidden)

# Android 15/16 16 KB ELF page alignment requirement
target_link_options(payspeak_opus PRIVATE "-Wl,-z,max-page-size=16384")
