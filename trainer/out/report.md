# Activity classifier: training report

Dataset: `Full_dataset_7.zip`

| Class | Segments | Duration (s) | Rate lin / grav / gyro (Hz) |
|---|---|---|---|
| 0 Squatting | 15 | 632.1 | 100.0 / 100.0 / 500.2 |
| 1 Walking | 1 | 608.1 | 100.0 / 100.0 / 500.1 |
| 2 Running | 1 | 607.6 | 100.0 / 100.0 / 500.1 |
| 3 Standing | 1 | 644.3 | 100.0 / 100.0 / 500.1 |
| 4 Sitting | 1 | 646.5 | 100.0 / 100.0 / 500.1 |
| 5 Upstairs | 7 | 665.8 | 100.0 / 100.0 / 500.1 |
| 6 Downstairs | 8 | 670.0 | 100.0 / 100.0 / 500.1 |

## Windowing and split
- Window W = 2.0 s, stride Δ = 1.0 s (50 % overlap)
- Each sensor resampled to a 100 Hz grid (200 bins of 10 ms, bin-averaged, gaps linearly interpolated); windows with < 50 % bin coverage on any sensor rejected
- Recordings split at gaps > 100 ms into 34 segments, then into 20 s blocks (238 blocks)
- Every 5th block per class is TEST (≈ 20 %); windows lie entirely inside one block, so train and test never share samples
- Windows: train 3342, test 879 (rejected for coverage: 0)

## Features (81)
12 channels: lin x/y/z/|lin|, grav x/y/z/|grav|, gyro x/y/z/|gyro|. Per channel: mean, std, min, max, spectral entropy (normalised Shannon entropy of the DFT power spectrum, bins 1..N/2), dominant frequency (0.5 Hz resolution). Per sensor: Pearson correlation of (x,y), (x,z), (y,z). Each feature min-max scaled to [-1, 1] with training-split ranges (`har_scale.txt`).

<details><summary>Feature index → name</summary>

1. `lin_x_mean`
2. `lin_x_std`
3. `lin_x_min`
4. `lin_x_max`
5. `lin_x_spec_entropy`
6. `lin_x_dom_freq_hz`
7. `lin_y_mean`
8. `lin_y_std`
9. `lin_y_min`
10. `lin_y_max`
11. `lin_y_spec_entropy`
12. `lin_y_dom_freq_hz`
13. `lin_z_mean`
14. `lin_z_std`
15. `lin_z_min`
16. `lin_z_max`
17. `lin_z_spec_entropy`
18. `lin_z_dom_freq_hz`
19. `lin_mag_mean`
20. `lin_mag_std`
21. `lin_mag_min`
22. `lin_mag_max`
23. `lin_mag_spec_entropy`
24. `lin_mag_dom_freq_hz`
25. `grav_x_mean`
26. `grav_x_std`
27. `grav_x_min`
28. `grav_x_max`
29. `grav_x_spec_entropy`
30. `grav_x_dom_freq_hz`
31. `grav_y_mean`
32. `grav_y_std`
33. `grav_y_min`
34. `grav_y_max`
35. `grav_y_spec_entropy`
36. `grav_y_dom_freq_hz`
37. `grav_z_mean`
38. `grav_z_std`
39. `grav_z_min`
40. `grav_z_max`
41. `grav_z_spec_entropy`
42. `grav_z_dom_freq_hz`
43. `grav_mag_mean`
44. `grav_mag_std`
45. `grav_mag_min`
46. `grav_mag_max`
47. `grav_mag_spec_entropy`
48. `grav_mag_dom_freq_hz`
49. `gyro_x_mean`
50. `gyro_x_std`
51. `gyro_x_min`
52. `gyro_x_max`
53. `gyro_x_spec_entropy`
54. `gyro_x_dom_freq_hz`
55. `gyro_y_mean`
56. `gyro_y_std`
57. `gyro_y_min`
58. `gyro_y_max`
59. `gyro_y_spec_entropy`
60. `gyro_y_dom_freq_hz`
61. `gyro_z_mean`
62. `gyro_z_std`
63. `gyro_z_min`
64. `gyro_z_max`
65. `gyro_z_spec_entropy`
66. `gyro_z_dom_freq_hz`
67. `gyro_mag_mean`
68. `gyro_mag_std`
69. `gyro_mag_min`
70. `gyro_mag_max`
71. `gyro_mag_spec_entropy`
72. `gyro_mag_dom_freq_hz`
73. `lin_corr_xy`
74. `lin_corr_xz`
75. `lin_corr_yz`
76. `grav_corr_xy`
77. `grav_corr_xz`
78. `grav_corr_yz`
79. `gyro_corr_xy`
80. `gyro_corr_xz`
81. `gyro_corr_yz`

</details>

## Classifier
- LibSVM 3.35 Java (https://github.com/cjlin1/libsvm), API mode: `svm_train` offline, `svm_predict_probability` on the phone
- C-SVC, RBF kernel, one-vs-one multi-class, probability estimates (`-b 1`)
- C = 2^0.5 = 1.4142, gamma = 2^-3.5 = 0.088388
- Selected by grouped 5-fold CV over training blocks (coarse grid log2C ∈ [-1, 11], log2γ ∈ [-11, 1] step 2, then a ±1 grid at step 0.5); CV accuracy = 0.998 over 73 cells
- Support vectors: 313 (per class: 24, 64, 34, 30, 27, 74, 60)

## Held-out test results
- Accuracy = **0.997**, macro-F1 = 0.997
- Self-check: reloading the shipped `har_model.txt` + `har_scale.txt` changed 0 / 879 predictions
- Desktop cost per window: features 0.30 ms, scale + predict 0.05 ms

| Class | Precision | Recall | F1 | Support |
|---|---|---|---|---|
| Squatting | 1.000 | 1.000 | 1.000 | 135 |
| Walking | 1.000 | 0.991 | 0.996 | 114 |
| Running | 1.000 | 1.000 | 1.000 | 114 |
| Standing | 1.000 | 1.000 | 1.000 | 117 |
| Sitting | 1.000 | 1.000 | 1.000 | 133 |
| Upstairs | 1.000 | 0.985 | 0.992 | 133 |
| Downstairs | 0.978 | 1.000 | 0.989 | 133 |

Confusion matrix (rows = true label, columns = predicted label):

| true \ pred | Squatting | Walking | Running | Standing | Sitting | Upstairs | Downstairs |
|---|---|---|---|---|---|---|---|
| **Squatting** | 135 | 0 | 0 | 0 | 0 | 0 | 0 |
| **Walking** | 0 | 113 | 0 | 0 | 0 | 0 | 1 |
| **Running** | 0 | 0 | 114 | 0 | 0 | 0 | 0 |
| **Standing** | 0 | 0 | 0 | 117 | 0 | 0 | 0 |
| **Sitting** | 0 | 0 | 0 | 0 | 133 | 0 | 0 |
| **Upstairs** | 0 | 0 | 0 | 0 | 0 | 131 | 2 |
| **Downstairs** | 0 | 0 | 0 | 0 | 0 | 0 | 133 |
