# Copyright (C) 2026 Christian Kierdorf
# SPDX-License-Identifier: GPL-3.0-or-later
#
# How the bundled NCNN is built: CPU only, and only the layers in
# layers.config. Included before add_subdirectory(<ncnn>);
# NCNN_SOURCE_DIR points to the NCNN checkout.

function(findapage_ncnn_set name value)
    set(${name} ${value} CACHE BOOL "" FORCE)
endfunction()

findapage_ncnn_set(NCNN_SHARED_LIB OFF)
findapage_ncnn_set(NCNN_INSTALL_SDK OFF)
findapage_ncnn_set(NCNN_BUILD_TOOLS OFF)
findapage_ncnn_set(NCNN_BUILD_EXAMPLES OFF)
findapage_ncnn_set(NCNN_BUILD_BENCHMARK OFF)
findapage_ncnn_set(NCNN_BUILD_TESTS OFF)
findapage_ncnn_set(NCNN_PYTHON OFF)
findapage_ncnn_set(NCNN_C_API OFF)
findapage_ncnn_set(NCNN_VULKAN OFF)
findapage_ncnn_set(NCNN_BENCHMARK OFF)
if(NOT ANDROID)
    # Each net runs with one thread there, the app has its own; and OpenMP
    # would be one more library that a Linux must have.
    findapage_ncnn_set(NCNN_OPENMP OFF)
endif()

# FindAPage hands over float tensors; NCNN never touches pixels.
findapage_ncnn_set(NCNN_PIXEL OFF)
findapage_ncnn_set(NCNN_PIXEL_ROTATE OFF)
findapage_ncnn_set(NCNN_PIXEL_AFFINE OFF)
findapage_ncnn_set(NCNN_PIXEL_DRAWING OFF)
findapage_ncnn_set(NCNN_SIMPLEOCV OFF)

# Single and half precision (ARM82), see newNet in ncnn_jni.cpp. Leaving the
# other reduced-precision code out keeps the library small.
findapage_ncnn_set(NCNN_INT8 OFF)
findapage_ncnn_set(NCNN_BF16 OFF)
findapage_ncnn_set(NCNN_WEIGHT_QUANT OFF)
# For 64 bit only: with it NCNN does not compile for armeabi-v7a.
if(ANDROID_ABI STREQUAL "arm64-v8a" OR (NOT ANDROID AND CMAKE_SYSTEM_PROCESSOR MATCHES "arm64|aarch64"))
    findapage_ncnn_set(NCNN_ARM82 ON)
else()
    findapage_ncnn_set(NCNN_ARM82 OFF)
endif()
findapage_ncnn_set(NCNN_ARM82DOT OFF)
findapage_ncnn_set(NCNN_ARM82FP16FML OFF)
findapage_ncnn_set(NCNN_ARM84BF16 OFF)
findapage_ncnn_set(NCNN_ARM84I8MM OFF)
findapage_ncnn_set(NCNN_ARM86SVE OFF)
findapage_ncnn_set(NCNN_ARM86SVE2 OFF)
findapage_ncnn_set(NCNN_ARM86SVEBF16 OFF)
findapage_ncnn_set(NCNN_ARM86SVEI8MM OFF)
findapage_ncnn_set(NCNN_ARM86SVEF32MM OFF)

# The common x86 instruction sets, chosen when it runs, not the rare
# and large ones.
findapage_ncnn_set(NCNN_AVX512 OFF)
findapage_ncnn_set(NCNN_AVXVNNI OFF)
findapage_ncnn_set(NCNN_AVXVNNIINT8 OFF)
findapage_ncnn_set(NCNN_AVXVNNIINT16 OFF)
findapage_ncnn_set(NCNN_AVXNECONVERT OFF)
findapage_ncnn_set(NCNN_XOP OFF)
findapage_ncnn_set(NCNN_FMA4 OFF)

file(STRINGS "${CMAKE_CURRENT_LIST_DIR}/layers.config" _wanted REGEX "^[A-Za-z]")

# The list of all layers comes from NCNN itself, so a newer NCNN with more
# layers stays reduced without a change here.
file(STRINGS "${NCNN_SOURCE_DIR}/src/CMakeLists.txt" _ncnn_layer_lines REGEX "^ncnn_add_layer\\(")
set(_kept "")
foreach(_line IN LISTS _ncnn_layer_lines)
    string(REGEX REPLACE "^ncnn_add_layer\\(([A-Za-z0-9_]+).*" "\\1" _layer "${_line}")
    string(TOLOWER "${_layer}" _lower)
    if(_layer IN_LIST _wanted)
        findapage_ncnn_set(WITH_LAYER_${_lower} ON)
        list(APPEND _kept ${_layer})
    else()
        findapage_ncnn_set(WITH_LAYER_${_lower} OFF)
    endif()
endforeach()
foreach(_layer IN LISTS _wanted)
    if(NOT _layer IN_LIST _kept)
        message(FATAL_ERROR "NCNN has no layer named ${_layer}; check native/layers.config")
    endif()
endforeach()
