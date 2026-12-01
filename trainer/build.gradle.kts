import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Offline (desktop JVM) training pipeline:
//   dataset zip -> windows -> features -> 8:2 block split -> scaling -> grid-searched SVM
//   -> app/src/main/assets/{har_model.txt, har_scale.txt} + trainer/out/{confusion matrix, report}
// Run:  gradlew :trainer:run --args="C:\path\to\Full_dataset_7.zip"
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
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

application {
    mainClass.set("com.example.har.trainer.TrainerKt")
}

dependencies {
    implementation(project(":har-core"))
}

tasks.named<JavaExec>("run") {
    // Resolve default relative paths (app/src/main/assets, trainer/out) against the repo root.
    workingDir = rootDir
    maxHeapSize = "3g"
}
