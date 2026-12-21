package com.jerreader.android.library.photoscan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import com.jerreader.shared.scan.FlattenModel
import com.jerreader.shared.scan.UVDoc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The page-flattening model (UVDoc, ONNX) behind the scan core's [FlattenModel] (2.10.0 R5).
 *
 * The model file is assets/scan/uvdoc_grid2d.onnx: input `image` float32 [1, 3, 712, 488] (RGB, 0–1, CHW),
 * output `grid2d` float32 [1, 2, 45, 31] (all of x, then all of y; row-major; align_corners). The session is made on
 * the first call and kept until [close]. Any failure (no native library for this ABI, out of memory, a bad model)
 * returns null, and the core falls back to its local flattening.
 */
internal class OnnxFlattenModel(private val context: Context) : FlattenModel, AutoCloseable {
    private val lock = Any()
    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputBuffer: java.nio.FloatBuffer? = null
    private var broken = false

    override suspend fun infer(input: FloatArray): FloatArray? = withContext(Dispatchers.Default) {
        try {
            // An inference owns the reusable native buffer and the session
            // until both tensor handles have closed. close() uses the same lock.
            synchronized(lock) { run(input) }
        } catch (error: Throwable) {
            Log.w(LOG_TAG, "UVDoc inference failed; the page is flattened locally", error)
            if (error is OutOfMemoryError || error is UnsatisfiedLinkError) synchronized(lock) { broken = true }
            null
        }
    }

    private fun run(input: FloatArray): FloatArray? {
        if (input.size != 3 * UVDoc.inputH * UVDoc.inputW) return null
        val (env, ort) = ensureSession() ?: return null
        val buffer = inputBuffer ?: ByteBuffer.allocateDirect(input.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().also { inputBuffer = it }
        buffer.clear()
        buffer.put(input)
        buffer.rewind()
        val shape = longArrayOf(1, 3, UVDoc.inputH.toLong(), UVDoc.inputW.toLong())
        OnnxTensor.createTensor(env, buffer, shape).use { tensor ->
            ort.run(mapOf(INPUT_NAME to tensor)).use { result ->
                val value = result.get(OUTPUT_NAME).orElse(null) ?: result.get(0)
                val output = value as? OnnxTensor ?: return null
                val dims = output.info.shape
                val raw = output.floatBuffer
                val values = FloatArray(raw.remaining())
                raw.get(values)
                if (values.size != 2 * UVDoc.gridW * UVDoc.gridH) return null
                // [1, 45, 31, 2] (channels last) is rearranged to the [1, 2, 45, 31] order the core expects.
                return if (dims.size == 4 && dims[3] == 2L) toChannelsFirst(values) else values
            }
        }
    }

    private fun toChannelsFirst(values: FloatArray): FloatArray {
        val n = UVDoc.gridW * UVDoc.gridH
        val out = FloatArray(2 * n)
        for (i in 0 until n) {
            out[i] = values[2 * i]
            out[n + i] = values[2 * i + 1]
        }
        return out
    }

    private fun ensureSession(): Pair<OrtEnvironment, OrtSession>? = synchronized(lock) {
        if (broken) return null
        val existing = session
        val env = environment
        if (existing != null && env != null) return Pair(env, existing)
        val created = OrtEnvironment.getEnvironment()
        val bytes = context.assets.open(ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(THREADS)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val made = options.use { created.createSession(bytes, it) }
        environment = created
        session = made
        Pair(created, made)
    }

    override fun close() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
            inputBuffer = null
            // The environment is shared by the process; it stays.
            environment = null
        }
    }

    private companion object {
        const val LOG_TAG = "OnnxFlattenModel"
        const val ASSET = "scan/uvdoc_grid2d.onnx"
        const val INPUT_NAME = "image"
        const val OUTPUT_NAME = "grid2d"
        const val THREADS = 4
    }
}
