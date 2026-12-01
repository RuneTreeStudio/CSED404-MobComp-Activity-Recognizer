package com.example.har

import libsvm.svm
import libsvm.svm_model
import libsvm.svm_node
import java.io.BufferedReader
import java.io.Reader

/**
 * Thin wrapper over LibSVM's Java API (API mode, not the CLI tools):
 * svm_load_model -> svm_predict_probability / svm_predict.
 */
class SvmClassifier(val model: svm_model) {

    /** Model labels in LibSVM's internal order (probability estimates follow this order). */
    val labels: IntArray = IntArray(svm.svm_get_nr_class(model)).also { svm.svm_get_labels(model, it) }

    val hasProbability: Boolean = svm.svm_check_probability_model(model) == 1

    val supportVectorCount: Int get() = model.l

    /** Largest feature index used by any support vector (must not exceed the extractor's feature count). */
    val maxFeatureIndex: Int = model.SV.maxOfOrNull { sv -> sv.maxOfOrNull { it.index } ?: 0 } ?: 0

    class Prediction(
        /** Predicted class id (ActivityClass.id). */
        val label: Int,
        /** Probability per class id (index = ActivityClass.id), or null if the model has no probability info. */
        val probabilityByClass: DoubleArray?,
    ) {
        val confidence: Double get() = probabilityByClass?.getOrNull(label) ?: Double.NaN
    }

    /** Predicts one SCALED feature vector. Thread-safe (LibSVM prediction keeps no shared mutable state). */
    fun predict(scaledFeatures: DoubleArray): Prediction {
        val nodes = toNodes(scaledFeatures)
        if (!hasProbability) return Prediction(svm.svm_predict(model, nodes).toInt(), null)
        val probs = DoubleArray(labels.size)
        val label = svm.svm_predict_probability(model, nodes, probs).toInt()
        val byClass = DoubleArray((labels.maxOrNull() ?: 0) + 1)
        for (i in labels.indices) byClass[labels[i]] = probs[i]
        return Prediction(label, byClass)
    }

    companion object {
        init {
            // Silence LibSVM's console output (training progress dots etc.).
            svm.svm_set_print_string_function { }
        }

        /** Dense LibSVM representation (indices 1..n). Training and prediction both use this. */
        fun toNodes(features: DoubleArray): Array<svm_node> = Array(features.size) { i ->
            svm_node().apply { index = i + 1; value = features[i] }
        }

        fun load(reader: Reader): SvmClassifier {
            val br = if (reader is BufferedReader) reader else BufferedReader(reader)
            val model = svm.svm_load_model(br) ?: throw IllegalStateException("LibSVM could not parse the model")
            return SvmClassifier(model)
        }
    }
}
