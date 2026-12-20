// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

// The part of jni.h that differs on Windows: so any computer's JDK will do to build for it.
#pragma once

#define JNIEXPORT __declspec(dllexport)
#define JNIIMPORT __declspec(dllimport)

typedef long jint;
typedef long long jlong;
typedef signed char jbyte;
