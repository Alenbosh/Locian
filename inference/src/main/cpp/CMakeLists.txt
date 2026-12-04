# SPDX-License-Identifier: MIT
# Copyright (c) 2026 Aman Kumar. All rights reserved.
# See LICENSE-MIT in the project root for license terms.

cmake_minimum_required(VERSION 3.22.1)
project("locian_inference")

# Ensure dynamic GGML CPU backend MODULE libraries land in Android Gradle's JNI output folder
if (DEFINED CMAKE_LIBRARY_OUTPUT_DIRECTORY AND NOT CMAKE_RUNTIME_OUTPUT_DIRECTORY)
    set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
endif()

if (DEFINED ANDROID_ABI)
    if (ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM")
    elseif (ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86")
    endif()
endif()

add_subdirectory(../../../../external/llama.cpp llama.cpp)
add_subdirectory(../../../../external/cpu_features cpu_features)

set(LLAMA_DIR_RELATIVE "../../../../external/llama.cpp")
get_filename_component(LLAMA_DIR ${LLAMA_DIR_RELATIVE} ABSOLUTE)

set(GGML_DIR ${LLAMA_DIR}/ggml)
set(COMMON_DIR ${LLAMA_DIR}/common)
set(VENDOR_DIR ${LLAMA_DIR}/vendor)

target_compile_options(
    llama
    PRIVATE
    -fvisibility=hidden -fvisibility-inlines-hidden
)
target_compile_options(
    llama
    PUBLIC
    -ffunction-sections -fdata-sections
)
target_link_options(
    llama
    PRIVATE
    -Wl,--gc-sections -flto
    -Wl,--exclude-libs,ALL
)

add_library(
    locian_inference
    SHARED
    LLMInference.cpp
    inference_jni.cpp
)
target_include_directories(
    locian_inference
    PUBLIC
    ${COMMON_DIR}
    ${GGML_DIR}/include
    ${GGML_DIR}/src
    ${GGML_DIR}/src/ggml-cpu
    ${LLAMA_DIR}/include
    ${VENDOR_DIR}
)
target_compile_options(
    locian_inference
    PUBLIC
    -fvisibility=hidden -fvisibility-inlines-hidden
    -ffunction-sections -fdata-sections
    -O3
)
target_link_libraries(
    locian_inference
    android log llama llama-common
)
target_link_options(
    locian_inference
    PRIVATE
    -Wl,--gc-sections -flto
    -Wl,--exclude-libs,ALL
)

# CPU features detection library
add_library(locian_cpu_features SHARED CPUFeatures.cpp)
target_compile_options(
    locian_cpu_features
    PUBLIC
    -fvisibility=hidden -fvisibility-inlines-hidden -ffunction-sections -fdata-sections
)
target_link_libraries(
    locian_cpu_features
    cpu_features android log
)
target_link_options(
    locian_cpu_features
    PRIVATE
    -Wl,--gc-sections -flto
    -Wl,--exclude-libs,ALL
)
