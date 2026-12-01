# Assignment 2: Real-time Activity Classifier (implementation spec)

The approach is **Oldschool**: hand-crafted window features fed to a support vector machine. Training runs offline on a desktop JVM; inference runs live on the phone.

All numbers below come from `trainer/out/report.md`, which the trainer writes. Re-run the trainer and update this file if the dataset or parameters change.

## 1. Classifier and library

| Item | Choice |
|---|---|
| Classifier | SVM, C-SVC, **RBF kernel**, one-vs-one multi-class (7 classes) |
| Classes | 0 **Squatting**, 1 Walking, 2 Running, 3 Standing, 4 Sitting, 5 Upstairs, 6 Downstairs. Class 0 is the assignment's "Other" slot; the activity recorded for it was squatting. |
| Library | **LibSVM 3.35, Java** (https://github.com/cjlin1/libsvm, Maven `tw.edu.ntu.csie:libsvm:3.35`), used in **API mode** |
| Training | `svm_train()` in the desktop trainer (`:trainer` module) |
| Runtime | `svm_load_model()` reads the model from APK assets; `svm_predict_probability()` runs on the phone (`:app`) |
| Model files | `har_model.txt` (LibSVM model, 313 support vectors, with probability info) and `har_scale.txt` (svm-scale range file) |

Feature extraction lives in one shared Kotlin module, `:har-core`. Both the trainer and the app use the same code, so features computed at training time and on the phone are identical by construction. The trainer checks this by reloading the shipped asset files and predicting the test set again: 0 of 879 predictions changed.

## 2. Features (81 per window)

Before features are computed, each sensor is resampled onto the same grid. Each sensor's raw samples in the window go into 10-ms bins, which gives a uniform 100 Hz grid of N = 200 points. Each bin holds the mean of its samples. Empty bins are filled by linear interpolation between neighbours and held flat at the window edges.

Because every feature is computed on this fixed grid, its scale does not depend on how many raw samples fall in the window. The rates differ a lot (about 100 Hz for linear and gravity, about 500 Hz for the gyroscope). A window is discarded if any sensor fills fewer than 50% of its bins.

**Channels (12).** Each of the three sensors (linear acceleration, gravity, gyroscope) contributes four channels: x, y, z and the magnitude |s| = √(x² + y² + z²).

**Per channel (6 × 12 = 72).** For a channel series x[n], n = 0..N−1:

| Feature | Definition |
|---|---|
| mean (DC) | x̄ = (1/N) Σ x[n] |
| std | σ = √((1/N) Σ (x[n] − x̄)²) |
| min, max | min x[n], max x[n] |
| spectral entropy | Take X[k] = DFT(x − x̄) and P[k] = \|X[k]\|² for k = 1..N/2. Let p[k] = P[k] / Σ P. The feature is H = −Σ p[k] ln p[k] / ln(N/2), which lies in [0, 1]. It is 0 if Σ P ≈ 0. |
| dominant frequency | The bin k with the largest P[k], converted to Hz: k · (100 Hz / N), giving 0.5 Hz resolution |

Bao and Intille's "total energy" feature, (1/N) Σ \|X[k]\|², is not stored separately. By Parseval's theorem it equals x̄² + σ², so mean and std together already contain it.

**Per sensor (3 × 3 = 9).** The Pearson correlation r_xy of each axis pair (x, y), (x, z) and (y, z). It is 0 if either axis is constant.

The full index-to-name list is in `trainer/out/report.md`, for example `1 = lin_x_mean` and `81 = gyro_corr_yz`.

**Normalisation.** Each feature is scaled to [−1, +1] with f̂ᵢ = aᵢ fᵢ + bᵢ. The coefficients aᵢ and bᵢ come from the min and max of the **training split only**. They are saved in `har_scale.txt` and applied unchanged at runtime, where values can fall slightly outside [−1, 1].

## 3. Hyperparameters

| Parameter | Value |
|---|---|
| Window length W | 2.0 s |
| Stride Δ (window advance) | 1.0 s (50 % overlap) |
| Resampling grid | 100 Hz (200 bins of 10 ms per window) |
| Minimum bin coverage per sensor | 50 % |
| SVM type / kernel | C-SVC / RBF, K(u,v) = exp(−γ‖u−v‖²) |
| C | 2^0.5 ≈ 1.414 |
| γ (gamma) | 2^−3.5 ≈ 0.0884 |
| Probability estimates | on (`-b 1`; Platt scaling, pairwise coupling) |
| Other LibSVM parameters | eps = 0.001, shrinking = 1, cache = 200 MB |
| Model selection | Grouped 5-fold cross-validation over training blocks. Coarse grid: log₂C ∈ [−1, 11] and log₂γ ∈ [−11, 1] in steps of 2. Then a fine grid of ±1 in steps of 0.5 around the best cell. CV accuracy = 0.998 |
| Runtime smoothing | Majority vote: a label is reported once 2 of the last 3 window predictions agree |
| Speech output | Speaks the label as soon as it changes, and repeats it every 2 s otherwise. TextToSpeech rate 1.2, `QUEUE_FLUSH` |

## 4. Train/test split and confusion matrix (`confmat/`)

The split is 8:2, and the model **never sees test data**:

1. Each class's recording is cut into segments wherever there is a gap of more than 100 ms. This happens at pause/resume points, and gives 34 segments.
2. Each segment is cut into 20-s blocks, 238 in total. Every 5th block of each class (offset by the class id) is a test block; the rest are training blocks.
3. A window must lie entirely inside one block. The 50% window overlap therefore never crosses between train and test.
4. The scaler, the hyperparameter search and the final model all use only the training windows (3,342). The test windows (879) are used once, for the confusion matrix.

**Held-out results:** accuracy **99.66 %**, macro-F1 0.997. True labels are on the vertical axis and predicted labels on the horizontal axis. See `confmat/confusion_matrix.png`; the counts are in `confusion_matrix.csv`.

## 5. Runtime architecture (Android)

```
 HarSensorThread (HandlerThread)        HarInferenceThread                    Main thread
 onSensorChanged(): ts ns→µs,   chunk  window = prev + latest chunk (2 s)    UI update
 append to the monitoring  ───────────▶ resample → 81 features → scale  ───▶ TextToSpeech
 chunk (O(1), no allocation)  (queue)   → svm_predict_probability → vote      notification
```

- **Sensors.** `TYPE_LINEAR_ACCELERATION`, `TYPE_GRAVITY` and `TYPE_GYROSCOPE` at `SENSOR_DELAY_FASTEST`, the same setting the Assignment 1 collector used for the training data. They run inside a foreground service (`ClassifierService`) with a partial wake lock, so classification continues with the screen off and the phone in a pocket.
- **Multi-threading.** `onSensorChanged()` runs only on `HarSensorThread`. Feature extraction and prediction run only on `HarInferenceThread`. The main thread does nothing except UI and speech. Sampling therefore never pauses while a classification is running.
- **Triple buffering (bonus).** There are three preallocated 1-s chunk buffers. In steady state the sensor thread fills one (*monitoring*) while the inference thread processes the 2-s window made of the other two (*processing*). Each completed chunk advances the window by Δ = 1 s.
  - Chunks move between threads only through two `ArrayBlockingQueue`s (`ready`, `free`), so each chunk has exactly one owner at a time.
  - If inference falls behind and no chunk is free at a chunk boundary, the sensor thread **drops the oldest unprocessed chunk instead of blocking** (frame drop). The consumer sees the gap through chunk sequence numbers and timestamps, and skips that window.
  - The detector screen shows the live sampling rates, inference time, and processed/skipped windows and dropped chunks. It also has a test switch that adds 1.5 s of latency to each inference. With it on, the dropped-chunk counter rises while the sampling rates stay at about 100/100/500 Hz.
- **Code.** `har-core/…/TripleBuffer.kt`, `WindowFeaturizer.kt`, `FeatureExtractor.kt`, `SvmClassifier.kt` and `app/…/RealtimeClassifier.kt`, `ClassifierService.kt`, `DetectorActivity.kt`, `SpeechAnnouncer.kt`.

## 6. Reproducing the results

```
gradlew :har-core:test                                   # unit tests (features, scaler, triple buffer)
gradlew :trainer:run --args="<path>\Full_dataset_7.zip"  # trains, writes assets + trainer/out/*
python tools/plot_confmat.py                             # confusion_matrix.png
gradlew :app:assembleDebug                               # app with the new model
```
