package com.example.har.trainer

import com.example.har.ActivityClass
import com.example.har.FeatureExtractor
import com.example.har.HarConfig
import com.example.har.MinMaxScaler
import com.example.har.SvmClassifier
import libsvm.svm
import libsvm.svm_model
import libsvm.svm_node
import libsvm.svm_parameter
import libsvm.svm_problem
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.pow

/**
 * Offline training pipeline (desktop JVM). Usage:
 *   gradlew :trainer:run --args="<dataset.zip | dataset dir> [--assets DIR] [--out DIR] [--folds K] [--coarse-only]"
 */
fun main(args: Array<String>) {
    val opts = Options.parse(args)
    svm.svm_set_print_string_function { }
    val t0 = System.nanoTime()

    // ---------------------------------------------------------------- 1. dataset
    println("Reading dataset: ${opts.dataset.absolutePath}")
    val data = DatasetReader.read(opts.dataset)
    val datasetLines = mutableListOf<String>()
    for ((c, cd) in data) {
        val segs = Windowing.segments(cd.sensors[HarConfig.SENSOR_LINEAR].ts)
        val durS = segs.sumOf { (a, b) -> b - a } / 1e6
        val rates = cd.sensors.map { it.size / durS }
        val line = String.format(
            Locale.US, "| %d %s | %d | %.1f | %.1f / %.1f / %.1f |",
            c, ActivityClass.fromId(c).label, segs.size, durS, rates[0], rates[1], rates[2],
        )
        datasetLines += line
        println("  class $c ${ActivityClass.fromId(c).label}: ${segs.size} segment(s), ${"%.1f".format(Locale.US, durS)} s, " +
            "rates lin/grav/gyro = ${rates.joinToString("/") { "%.1f".format(Locale.US, it) }} Hz")
    }

    // ---------------------------------------------------------------- 2. windows + split
    val wstats = WindowingStats()
    val windows = Windowing.build(data, wstats)
    val train = windows.filter { !it.isTest }
    val test = windows.filter { it.isTest }
    println("Windows: ${windows.size} (train ${train.size}, test ${test.size}); segments ${wstats.segments}, " +
        "blocks ${wstats.blocks}, rejected for low coverage ${wstats.rejectedLowCoverage}")
    val classes = data.keys.sorted()
    for (c in classes) println("  class $c: train ${train.count { it.label == c }}, test ${test.count { it.label == c }}")

    // ---------------------------------------------------------------- 3. scaling (train only)
    val scaler = MinMaxScaler.fit(train.map { it.features })
    val trainX = train.map { SvmClassifier.toNodes(scaler.transform(it.features)) }.toTypedArray()
    val trainY = DoubleArray(train.size) { train[it].label.toDouble() }
    val testScaled = test.map { scaler.transform(it.features) }

    // ---------------------------------------------------------------- 4. grouped-CV grid search
    val fold = assignFolds(train, opts.folds)
    val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors())
    val evaluated = LinkedHashMap<Pair<Double, Double>, Double>()
    fun runGrid(cells: List<Pair<Double, Double>>, title: String) {
        val todo = cells.filter { it !in evaluated }
        println("$title: ${todo.size} (C, gamma) cells x ${opts.folds} folds ...")
        val t = System.nanoTime()
        val futures: List<Pair<Pair<Double, Double>, List<Future<Int>>>> = todo.map { cell ->
            cell to (0 until opts.folds).map { k ->
                pool.submit<Int> { foldCorrect(trainX, trainY, fold, k, 2.0.pow(cell.first), 2.0.pow(cell.second)) }
            }
        }
        for ((cell, fs) in futures) evaluated[cell] = fs.sumOf { it.get() }.toDouble() / train.size
        println("  done in ${"%.1f".format(Locale.US, (System.nanoTime() - t) / 1e9)} s")
    }
    val coarse = (-1..11 step 2).flatMap { lc -> (-11..1 step 2).map { lg -> lc.toDouble() to lg.toDouble() } }
    runGrid(coarse, "Coarse grid")
    var best = bestCell(evaluated)
    if (!opts.coarseOnly) {
        val steps = listOf(-1.0, -0.5, 0.0, 0.5, 1.0)
        runGrid(steps.flatMap { dc -> steps.map { dg -> (best.first + dc) to (best.second + dg) } }, "Fine grid")
        best = bestCell(evaluated)
    }
    pool.shutdown()
    val bestC = 2.0.pow(best.first)
    val bestGamma = 2.0.pow(best.second)
    val bestCv = evaluated.getValue(best)
    println(String.format(Locale.US, "Best: C = 2^%.1f = %.4g, gamma = 2^%.1f = %.4g, grouped %d-fold CV accuracy = %.4f",
        best.first, bestC, best.second, bestGamma, opts.folds, bestCv))

    // ---------------------------------------------------------------- 5. final model (train split, probabilities)
    svm.rand.setSeed(404L) // deterministic Platt-scaling folds
    val finalModel = svm.svm_train(problem(trainX, trainY, trainX.indices.toList()), params(bestC, bestGamma, probability = true))
    val inMemory = SvmClassifier(finalModel)
    val predicted = testScaled.map { inMemory.predict(it).label }

    // ---------------------------------------------------------------- 6. outputs
    opts.assets.mkdirs(); opts.out.mkdirs()
    val modelFile = File(opts.assets, "har_model.txt")
    val scaleFile = File(opts.assets, "har_scale.txt")
    svm.svm_save_model(modelFile.path, finalModel)
    scaleFile.writer().use { scaler.write(it) }
    writeLibsvm(File(opts.out, "train.libsvm"), train.map { it.label }, train.map { scaler.transform(it.features) })
    writeLibsvm(File(opts.out, "test.libsvm"), test.map { it.label }, testScaled)
    File(opts.out, "cv_grid.csv").printWriter().use { w ->
        w.println("log2C,log2gamma,C,gamma,cv_accuracy")
        for ((cell, acc) in evaluated) w.println(String.format(Locale.US, "%.1f,%.1f,%.6g,%.6g,%.5f", cell.first, cell.second, 2.0.pow(cell.first), 2.0.pow(cell.second), acc))
    }

    // ---------------------------------------------------------------- 7. self-check: reload shipped files
    val reloaded = modelFile.reader().use { SvmClassifier.load(it) }
    val reScaler = scaleFile.reader().use { MinMaxScaler.read(it, FeatureExtractor.FEATURE_COUNT) }
    require(reloaded.maxFeatureIndex <= FeatureExtractor.FEATURE_COUNT) { "model uses feature index > ${FeatureExtractor.FEATURE_COUNT}" }
    val mismatches = test.indices.count { reloaded.predict(reScaler.transform(test[it].features)).label != predicted[it] }
    println("Self-check (reloaded asset files vs in-memory model): $mismatches / ${test.size} prediction mismatches")

    // ---------------------------------------------------------------- 8. evaluation on held-out test split
    val k = classes.size
    val cm = Array(k) { IntArray(k) }
    for (i in test.indices) cm[classes.indexOf(test[i].label)][classes.indexOf(predicted[i])]++
    val accuracy = test.indices.count { predicted[it] == test[it].label }.toDouble() / test.size
    val names = classes.map { ActivityClass.fromId(it).label }
    File(opts.out, "confusion_matrix.csv").printWriter().use { w ->
        w.println("true\\predicted," + names.joinToString(","))
        for (r in 0 until k) w.println(names[r] + "," + cm[r].joinToString(","))
    }
    val perClass = (0 until k).map { c ->
        val tp = cm[c][c].toDouble()
        val support = cm[c].sum()
        val predCount = (0 until k).sumOf { cm[it][c] }
        val p = if (predCount == 0) 0.0 else tp / predCount
        val r = if (support == 0) 0.0 else tp / support
        val f1 = if (p + r == 0.0) 0.0 else 2 * p * r / (p + r)
        doubleArrayOf(p, r, f1, support.toDouble())
    }
    val macroF1 = perClass.map { it[2] }.average()

    println(String.format(Locale.US, "TEST accuracy = %.4f, macro-F1 = %.4f (n = %d)", accuracy, macroF1, test.size))
    println("Confusion matrix (rows = true, cols = predicted):")
    println("            " + names.joinToString("") { it.take(9).padStart(10) })
    for (r in 0 until k) println(names[r].padEnd(12) + cm[r].joinToString("") { it.toString().padStart(10) })

    // Rough desktop cost of one runtime step (featurize + scale + predict), for the spec document.
    val timing = timePerWindow(data, reScaler, reloaded)

    writeReport(
        File(opts.out, "report.md"), opts, datasetLines, wstats, train.size, test.size, best, bestCv,
        finalModel, accuracy, macroF1, names, cm, perClass, mismatches, timing, evaluated,
    )
    println("Wrote ${modelFile.path} (${finalModel.l} SVs), ${scaleFile.path}, and ${opts.out.path}/{report.md, confusion_matrix.csv, cv_grid.csv, train.libsvm, test.libsvm}")
    println("Total time ${"%.1f".format(Locale.US, (System.nanoTime() - t0) / 1e9)} s")
}

private class Options(val dataset: File, val assets: File, val out: File, val folds: Int, val coarseOnly: Boolean) {
    companion object {
        fun parse(args: Array<String>): Options {
            var dataset: String? = null
            var assets = "app/src/main/assets"
            var out = "trainer/out"
            var folds = 5
            var coarseOnly = false
            var i = 0
            while (i < args.size) {
                when (val a = args[i]) {
                    "--assets" -> assets = args[++i]
                    "--out" -> out = args[++i]
                    "--folds" -> folds = args[++i].toInt()
                    "--coarse-only" -> coarseOnly = true
                    else -> if (a.startsWith("--")) error("unknown option $a") else dataset = a
                }
                i++
            }
            requireNotNull(dataset) { "usage: trainer <dataset.zip|dir> [--assets DIR] [--out DIR] [--folds K] [--coarse-only]" }
            return Options(File(dataset), File(assets), File(out), folds, coarseOnly)
        }
    }
}

/** Grouped folds: whole 20-s blocks go to one fold, assigned round-robin per class (balanced, no leakage). */
private fun assignFolds(train: List<LabeledWindow>, k: Int): IntArray {
    val blockFold = HashMap<Int, Int>()
    for (c in train.map { it.label }.distinct()) {
        train.filter { it.label == c }.map { it.block }.distinct().sorted()
            .forEachIndexed { rank, block -> blockFold[block] = rank % k }
    }
    return IntArray(train.size) { blockFold.getValue(train[it].block) }
}

private fun bestCell(evaluated: Map<Pair<Double, Double>, Double>): Pair<Double, Double> =
    evaluated.entries.sortedWith(
        compareByDescending<Map.Entry<Pair<Double, Double>, Double>> { it.value }
            .thenBy { it.key.first }   // prefer smaller C (simpler model) on ties
            .thenBy { it.key.second }, // then smaller gamma (smoother boundary)
    ).first().key

private fun params(c: Double, gamma: Double, probability: Boolean) = svm_parameter().apply {
    svm_type = svm_parameter.C_SVC
    kernel_type = svm_parameter.RBF
    degree = 3
    this.gamma = gamma
    coef0 = 0.0
    nu = 0.5
    cache_size = 200.0
    C = c
    eps = 1e-3
    p = 0.1
    shrinking = 1
    this.probability = if (probability) 1 else 0
    nr_weight = 0
    weight_label = IntArray(0)
    weight = DoubleArray(0)
}

private fun problem(x: Array<Array<svm_node>>, y: DoubleArray, idx: List<Int>) = svm_problem().apply {
    l = idx.size
    this.x = Array(idx.size) { x[idx[it]] }
    this.y = DoubleArray(idx.size) { y[idx[it]] }
}

/** Trains on all folds except [k] and returns the number of correct predictions on fold [k]. */
private fun foldCorrect(x: Array<Array<svm_node>>, y: DoubleArray, fold: IntArray, k: Int, c: Double, gamma: Double): Int {
    val trainIdx = fold.indices.filter { fold[it] != k }
    val model: svm_model = svm.svm_train(problem(x, y, trainIdx), params(c, gamma, probability = false))
    return fold.indices.count { fold[it] == k && svm.svm_predict(model, x[it]) == y[it] }
}

private fun writeLibsvm(file: File, labels: List<Int>, rows: List<DoubleArray>) {
    file.printWriter().use { w ->
        for (i in rows.indices) {
            val sb = StringBuilder().append(labels[i])
            rows[i].forEachIndexed { j, v -> sb.append(' ').append(j + 1).append(':').append(v) }
            w.println(sb)
        }
    }
}

private class Timing(val featureMs: Double, val predictMs: Double)

private fun timePerWindow(data: Map<Int, ClassData>, scaler: MinMaxScaler, clf: SvmClassifier): Timing {
    val cd = data.values.first()
    val f = com.example.har.WindowFeaturizer()
    val start = cd.sensors[0].ts[0]
    var featNs = 0L; var predNs = 0L; var n = 0
    repeat(200) { r ->
        val ws = start + (r % 100) * HarConfig.STRIDE_US
        val t0 = System.nanoTime()
        f.begin(ws)
        for (s in 0 until HarConfig.SENSOR_COUNT) {
            val st = cd.sensors[s]
            for (i in st.lowerBound(ws) until st.lowerBound(ws + HarConfig.WINDOW_US)) f.add(s, st.ts[i], st.x[i], st.y[i], st.z[i])
        }
        val feats = f.features() ?: return@repeat
        val t1 = System.nanoTime()
        clf.predict(scaler.transform(feats))
        val t2 = System.nanoTime()
        if (r >= 100) { featNs += t1 - t0; predNs += t2 - t1; n++ } // first 100 = JIT warm-up
    }
    return Timing(featNs / 1e6 / maxOf(n, 1), predNs / 1e6 / maxOf(n, 1))
}

private fun writeReport(
    file: File, opts: Options, datasetLines: List<String>, ws: WindowingStats, nTrain: Int, nTest: Int,
    best: Pair<Double, Double>, bestCv: Double, model: svm_model, accuracy: Double, macroF1: Double,
    names: List<String>, cm: Array<IntArray>, perClass: List<DoubleArray>, mismatches: Int, timing: Timing,
    evaluated: Map<Pair<Double, Double>, Double>,
) {
    val f = { v: Double -> String.format(Locale.US, "%.3f", v) }
    val sb = StringBuilder()
    sb.appendLine("# Activity classifier: training report").appendLine()
    sb.appendLine("Dataset: `${opts.dataset.name}`").appendLine()
    sb.appendLine("| Class | Segments | Duration (s) | Rate lin / grav / gyro (Hz) |")
    sb.appendLine("|---|---|---|---|")
    datasetLines.forEach { sb.appendLine(it) }
    sb.appendLine()
    sb.appendLine("## Windowing and split")
    sb.appendLine("- Window W = ${HarConfig.WINDOW_US / 1e6} s, stride Δ = ${HarConfig.STRIDE_US / 1e6} s (50 % overlap)")
    sb.appendLine("- Each sensor resampled to a ${HarConfig.GRID_HZ.toInt()} Hz grid (${HarConfig.BINS} bins of ${HarConfig.BIN_US / 1000} ms, bin-averaged, gaps linearly interpolated); windows with < ${(HarConfig.MIN_BIN_COVERAGE * 100).toInt()} % bin coverage on any sensor rejected")
    sb.appendLine("- Recordings split at gaps > ${Windowing.MAX_GAP_US / 1000} ms into ${ws.segments} segments, then into ${Windowing.BLOCK_US / 1_000_000} s blocks (${ws.blocks} blocks)")
    sb.appendLine("- Every ${Windowing.TEST_EVERY}th block per class is TEST (≈ 20 %); windows lie entirely inside one block, so train and test never share samples")
    sb.appendLine("- Windows: train $nTrain, test $nTest (rejected for coverage: ${ws.rejectedLowCoverage})").appendLine()
    sb.appendLine("## Features (${FeatureExtractor.FEATURE_COUNT})")
    sb.appendLine("12 channels: lin x/y/z/|lin|, grav x/y/z/|grav|, gyro x/y/z/|gyro|. Per channel: mean, std, min, max, " +
        "spectral entropy (normalised Shannon entropy of the DFT power spectrum, bins 1..N/2), dominant frequency (0.5 Hz resolution). " +
        "Per sensor: Pearson correlation of (x,y), (x,z), (y,z). Each feature min-max scaled to [-1, 1] with training-split ranges (`har_scale.txt`).").appendLine()
    sb.appendLine("<details><summary>Feature index → name</summary>").appendLine()
    FeatureExtractor.featureNames.forEachIndexed { i, n -> sb.appendLine("${i + 1}. `$n`") }
    sb.appendLine().appendLine("</details>").appendLine()
    sb.appendLine("## Classifier")
    sb.appendLine("- LibSVM ${svm.LIBSVM_VERSION / 100}.${svm.LIBSVM_VERSION % 100} Java (https://github.com/cjlin1/libsvm), API mode: `svm_train` offline, `svm_predict_probability` on the phone")
    sb.appendLine("- C-SVC, RBF kernel, one-vs-one multi-class, probability estimates (`-b 1`)")
    sb.appendLine(String.format(Locale.US, "- C = 2^%.1f = %.5g, gamma = 2^%.1f = %.5g", best.first, 2.0.pow(best.first), best.second, 2.0.pow(best.second)))
    sb.appendLine("- Selected by grouped ${opts.folds}-fold CV over training blocks (coarse grid log2C ∈ [-1, 11], log2γ ∈ [-11, 1] step 2, then a ±1 grid at step 0.5); CV accuracy = ${f(bestCv)} over ${evaluated.size} cells")
    sb.appendLine("- Support vectors: ${model.l} (per class: ${model.nSV.joinToString(", ")})").appendLine()
    sb.appendLine("## Held-out test results")
    sb.appendLine("- Accuracy = **${f(accuracy)}**, macro-F1 = ${f(macroF1)}")
    sb.appendLine("- Self-check: reloading the shipped `har_model.txt` + `har_scale.txt` changed $mismatches / $nTest predictions")
    sb.appendLine(String.format(Locale.US, "- Desktop cost per window: features %.2f ms, scale + predict %.2f ms", timing.featureMs, timing.predictMs)).appendLine()
    sb.appendLine("| Class | Precision | Recall | F1 | Support |")
    sb.appendLine("|---|---|---|---|---|")
    perClass.forEachIndexed { i, m -> sb.appendLine("| ${names[i]} | ${f(m[0])} | ${f(m[1])} | ${f(m[2])} | ${m[3].toInt()} |") }
    sb.appendLine().appendLine("Confusion matrix (rows = true label, columns = predicted label):").appendLine()
    sb.appendLine("| true \\ pred | " + names.joinToString(" | ") + " |")
    sb.appendLine("|---|" + names.joinToString("") { "---|" })
    cm.forEachIndexed { r, row -> sb.appendLine("| **${names[r]}** | " + row.joinToString(" | ") + " |") }
    file.writeText(sb.toString())
}
