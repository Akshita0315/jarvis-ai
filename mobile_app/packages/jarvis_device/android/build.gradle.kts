group = "com.jarvis.jarvis_device"
version = "1.0-SNAPSHOT"

buildscript {
    val kotlinVersion = "2.4.20"
    repositories {
        google()
        mavenCentral()
    }

    dependencies {
        classpath("com.android.tools.build:gradle:9.3.1")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
    }
}

plugins {
    id("com.android.library")
}

android {
    namespace = "com.jarvis.jarvis_device"

    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/kotlin")
        }
    }

    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    // Runs the wake word models.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // Brings commands from the user's laptop, and scans its code once. Both are part of
    // Google Play services. They are only used after the user linked a laptop.
    implementation("com.google.firebase:firebase-messaging:26.0.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Newer versions crash on Windows with the C++ library that JDKs still include.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.17.3")
    testImplementation("junit:junit:4.13.2")
    // Android's own copy is only a stub outside a phone.
    testImplementation("org.json:json:20240303")
}

// Its classes would hide those of the PC version, which the tests use instead.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

