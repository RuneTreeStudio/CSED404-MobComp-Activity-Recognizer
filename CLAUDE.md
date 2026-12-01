# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

This is the CSED404 Mobile Computing assignments project. It has two parts:
- **Assignment 1:** a sensor collector. It records labelled linear-acceleration, gravity and gyroscope CSVs for 7 activity classes and exports them as a ZIP dataset.
- **Assignment 2:** a real-time activity classifier using hand-crafted features + LibSVM (the "Oldschool" approach). The model is trained offline on a desktop JVM and run live on the phone. The predicted label is spoken through TTS.

It is a Gradle build with three modules:
- **`:app`**: the Android app. It uses Kotlin, AGP 9 with built-in Kotlin, compileSdk/targetSdk 37, minSdk 26 and Java 11. The UI uses **XML layouts + ViewBinding**. Compose is enabled and `ui/theme/` exists from the template, but nothing uses them.
- **`:har-core`**: a pure-Kotlin JVM library with package `com.example.har`, plus LibSVM Java (`tw.edu.ntu.csie:libsvm`). It is shared by `:app` and `:trainer`. All windowing and feature code lives here, so training and on-device features are identical by construction. Never duplicate feature logic elsewhere.
- **`:trainer`**: a desktop JVM `application`. It turns the dataset ZIP into model files and evaluation outputs.

Dependencies are declared in `gradle/libs.versions.toml`, except appcompat and material, which are hard-coded in `app/build.gradle.kts`. Release builds use AGP's `optimization {}` block. R8 keep rules go in `app/src/main/keepRules/rules.keep`.

## Commands

The repo lives on a Windows drive. WSL has no JDK, and `local.properties` points to the Windows SDK. So run Gradle on Windows: either in Android Studio's terminal, or from WSL like this:

```bash
cmd.exe /c "set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr&& gradlew.bat <tasks> --console=plain"
```

| Task | Command |
|---|---|
| Shared-library unit tests (features, scaler, triple buffer) | `gradlew.bat :har-core:test` |
| Run a single test | `gradlew.bat :har-core:test --tests "com.example.har.TripleBufferTest"` |
| Retrain the model | `gradlew.bat :trainer:run --args="C:\Users\rowan\Desktop\Full_dataset_7.zip"` (writes `app/src/main/assets/har_model.txt` + `har_scale.txt` and `trainer/out/*`; about 20 s) |
| Draw the confusion matrix | `python tools/plot_confmat.py`. Use Windows Python, which has matplotlib: `/mnt/c/Users/rowan/AppData/Local/Programs/Python/Python311/python.exe`. WSL Python has no pip. |
| Build the app | `gradlew.bat :app:assembleDebug` |
| Lint the app | `gradlew.bat :app:lintDebug` |
| Package the submission ZIP | `python3 tools/package_submission.py --video <demo.mp4>`. Produces `project/`, `classifier/`, `confmat/`, `video/` and `spec/`. |

If you change `HarConfig`, `FeatureExtractor`, `BinResampler` or the scaler, retrain. Otherwise the shipped model no longer matches the features. Then update the numbers in `spec/spec.md`, which come from `trainer/out/report.md`.

## Architecture

### Assignment 1: collector

The flow is `MainActivity` → `CollectorActivity` → `SensorCollectorService` (bound + foreground) → `SensorCollectorManager`, with `DatasetZipExporter` for export.

- **Recording.** The manager's state machine is `IDLE → DELAYED_START_COUNTDOWN → RECORDING ⇄ PAUSED → IDLE`. Each start or resume opens a sub-segment with its own `HandlerThread` and wake lock.
- **Trimming.** The first and last 10 s of every sub-segment are discarded, based on the sensor event timestamps in µs.
- **Writing.** Samples are written only on **stop**. Files go to `getExternalFilesDir/<studentId>/<classId>/{linear,gravity,gyro}.csv`, one row per sample: `class,timestamp_us,x,y,z` with values in `%.9e` format.
- **Class ids.** 0 Squatting, 1 Walking, 2 Running, 3 Standing, 4 Sitting, 5 Upstairs, 6 Downstairs. Class 0 is the assignment's "Other" slot; the user recorded squatting for it. Keep ids 0–6 as recorded; only the display name of id 0 differs from the assignment's table.
- **Duration bookkeeping.** The accumulated duration per class is stored in the `app_prefs` SharedPreferences under `total_duration_class_<id>`. Starting a new recording for a class deletes that class's existing CSVs.

### Assignment 2: classifier

The flow is `MainActivity` → `DetectorActivity` (UI only) → `ClassifierService` (foreground + partial wake lock, loads the assets off the main thread) → `RealtimeClassifier`.

`RealtimeClassifier` uses three threads:
1. **`HarSensorThread`** (a `HandlerThread`). `onSensorChanged` only calls `TripleBuffer.write`: it converts the timestamp from ns to µs, does no allocation and never blocks.
2. **`HarInferenceThread`** runs `TripleBuffer.consume`. Each window is the previous chunk plus the latest chunk (W = 2 s, stride Δ = 1 s). It goes through `WindowFeaturizer` → `MinMaxScaler` → `SvmClassifier.predict` (`svm_predict_probability`) → `MajoritySmoother`. The smoother is a plain majority vote: a label is reported once 2 of the last 3 predictions agree. There is deliberately no confidence-based shortcut.
3. **The main thread** handles the UI and `SpeechAnnouncer` (TTS, rate 1.2). Speech fires as soon as the label changes, otherwise every 2 s.

**`TripleBuffer`.** There are exactly three preallocated 1-s chunks, passed between the two worker threads through the `ready` and `free` queues.
- If the consumer is behind, the producer **drops the oldest ready chunk** instead of blocking.
- The consumer skips windows whose chunks aren't contiguous, checked by `seq` number and start/end times.
- The detector screen's "slow inference" checkbox exercises this path.

**Feature pipeline.** `BinResampler` averages each sensor's samples into 10-ms bins (a 100 Hz grid of 200 points), interpolates gaps, and rejects a window if any sensor covers less than 50% of its bins. The rate independence matters: the training data is about 100 Hz for linear and gravity but about 500 Hz for the gyroscope. `FeatureExtractor` then produces 81 features:
- 12 channels: x/y/z/|magnitude| for each of the 3 sensors.
- For each channel: mean, std, min, max, spectral entropy, dominant frequency.
- For each sensor: 3 Pearson axis-pair correlations.

**Trainer.**
- The data is split into segments at gaps of more than 100 ms, then into 20-s blocks. Every 5th block of each class is test data, and windows must lie entirely inside one block. This gives a leakage-free 8:2 split.
- The scaler is fitted on training data only.
- Hyperparameters come from a grouped-CV grid search over C and γ for an RBF C-SVC.
- The final model is trained on the training split with `-b 1`, and is the same model the confusion matrix describes.
- At the end, the trainer reloads the asset files and checks that the predictions are unchanged.

**Manifest requirements.** `ClassifierService` is a `specialUse` foreground service. TTS needs the `<queries>` entry for `android.intent.action.TTS_SERVICE`, because targetSdk is 30 or higher.
