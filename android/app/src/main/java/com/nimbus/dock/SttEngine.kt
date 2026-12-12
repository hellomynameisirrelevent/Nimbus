package com.nimbus.dock

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File

/**
 * Speech to text on the phone, the same models as Nimbus on PC:
 * Parakeet V3 for English, SenseVoice for Korean. Only one is loaded at a time,
 * and only while it's being used (the service unloads it after 2 minutes idle).
 */
object SttEngine {
    private var rec: OfflineRecognizer? = null
    private var lang = ""

    @JvmStatic
    fun files(lang: String): Array<String> =
        if (lang == "ko") arrayOf("model.int8.onnx", "tokens.txt")
        else arrayOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")

    @JvmStatic
    fun ready(root: File, lang: String): Boolean = files(lang).all { File(File(root, lang), it).length() > 0 }

    @JvmStatic
    @Synchronized
    fun load(root: File, l: String) {
        if (rec != null && lang == l) return
        release()
        val m = File(root, l)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val model = if (l == "ko") {
            OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = File(m, "model.int8.onnx").absolutePath,
                    language = "ko",
                    useInverseTextNormalization = true,
                ),
                tokens = File(m, "tokens.txt").absolutePath,
                numThreads = threads,
                provider = "cpu",
                debug = false,
            )
        } else {
            OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(m, "encoder.int8.onnx").absolutePath,
                    decoder = File(m, "decoder.int8.onnx").absolutePath,
                    joiner = File(m, "joiner.int8.onnx").absolutePath,
                ),
                tokens = File(m, "tokens.txt").absolutePath,
                modelType = "nemo_transducer",
                numThreads = threads,
                provider = "cpu",
                debug = false,
            )
        }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = model,
            decodingMethod = "greedy_search",
        )
        rec = OfflineRecognizer(assetManager = null, config = config)
        lang = l
    }

    @JvmStatic
    @Synchronized
    fun transcribe(root: File, l: String, samples: FloatArray): String {
        load(root, l)
        val r = rec ?: return ""
        val stream = r.createStream()
        stream.acceptWaveform(samples, 16000)
        r.decode(stream)
        val text = r.getResult(stream).text
        stream.release()
        return text.trim()
    }

    @JvmStatic
    @Synchronized
    fun release() {
        rec?.release()
        rec = null
        lang = ""
    }
}
