# Copyright (C) 2026 Christian Kierdorf
# SPDX-License-Identifier: GPL-3.0-or-later
#
# libfindapage_ncnn: the reduced NCNN, linked statically, and the JNI bridge
# behind de.schliweb.findapage.core.ocr.NcnnNet. Built by scripts/build_ncnn.sh
# for the phone (one .so per ABI) and for this computer (the desktop app).

cmake_minimum_required(VERSION 3.22)
project(findapage_ncnn CXX)

if(NOT DEFINED NCNN_SOURCE_DIR)
    set(NCNN_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../external/ncnn")
endif()
include("${CMAKE_CURRENT_SOURCE_DIR}/ncnn_config.cmake")
add_subdirectory("${NCNN_SOURCE_DIR}" ncnn EXCLUDE_FROM_ALL)

add_library(findapage_ncnn SHARED ncnn_jni.cpp)
target_compile_options(findapage_ncnn PRIVATE -fno-rtti -fno-exceptions -fvisibility=hidden
                                          -ffunction-sections -fdata-sections)
if(ANDROID)
    target_link_libraries(findapage_ncnn PRIVATE ncnn android log)
    target_link_options(findapage_ncnn PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL
                                           -Wl,--build-id=none -Wl,-z,max-page-size=16384)
else()
    # Only the headers: jni.h needs no library, and AWT is not used.
    if(WIN32)
        set(_jni_system "${CMAKE_CURRENT_SOURCE_DIR}/windows/jni_md.h")
    else()
        file(GLOB _jni_system "$ENV{JAVA_HOME}/include/*/jni_md.h")
    endif()
    get_filename_component(_jni_system "${_jni_system}" DIRECTORY)
    target_include_directories(findapage_ncnn PRIVATE "$ENV{JAVA_HOME}/include" "${_jni_system}")
    target_link_libraries(findapage_ncnn PRIVATE ncnn)
    if(APPLE)
        target_link_options(findapage_ncnn PRIVATE -Wl,-dead_strip)
    elseif(WIN32)
        # The C++ library goes inside, the C library is part of Windows.
        set_target_properties(findapage_ncnn PROPERTIES PREFIX "")
        target_link_options(findapage_ncnn PRIVATE -static -Wl,--gc-sections -Wl,--no-insert-timestamp)
    else()
        target_link_options(findapage_ncnn PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -static-libstdc++ -static-libgcc)
    endif()
endif()
