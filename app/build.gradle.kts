// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

import java.util.Properties

plugins {
    id("com.android.application")
}
android {
    namespace = "com.melies.tv"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.melies.tv"
        minSdk = 26 // READ_TV_LISTINGS exists from Android 8
        targetSdk = 35
        versionCode = 9
        versionName = "0.6.3"
    }
    // One build per TV (src/tcl, src/sony): each keeps only its own TV's code paths.
    flavorDimensions += "tv"
    productFlavors {
        create("tcl") {
            dimension = "tv"
            versionNameSuffix = "-tcl"
        }
        create("sony") {
            dimension = "tv"
            versionNameSuffix = "-sony"
        }
    }
    // The release key: keystore.properties (not in git) names the keystore and its passwords.
    val keystoreProps = rootProject.file("keystore.properties")
    if (keystoreProps.exists()) {
        val p = Properties().apply { keystoreProps.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = rootProject.file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Without keystore.properties (a fresh clone) the build still works, signed with the debug key.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
}
