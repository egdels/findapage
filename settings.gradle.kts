// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "FindAPage"
include(":core")
// The apps for computers are built without an Android SDK.
if (System.getenv("ANDROID_HOME") != null || file("local.properties").exists()) include(":app")
include(":samples")
include(":desktop")
