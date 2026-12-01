import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure-Kotlin JVM library shared by the Android app (:app) and the offline trainer (:trainer).
// Keeping windowing, resampling, feature extraction and scaling in ONE place guarantees the
// features computed at training time are bit-for-bit the ones computed on the phone.
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

dependencies {
    // LibSVM (Java, API mode): https://github.com/cjlin1/libsvm
    api(libs.libsvm)
    testImplementation(libs.junit)
}
