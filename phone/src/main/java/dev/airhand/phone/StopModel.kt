package dev.airhand.phone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** The small recogniser for [StopEar] in ONNX Runtime, on one processor core: tools/stop_ear/README.md says where it comes from. Loaded once per session. */
internal class StopModel(context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val pieces = context.assets.open("stop/tokens.txt").bufferedReader().useLines { all -> all.map { it.substringBeforeLast(' ') }.toList() }
    private val loaded = ArrayList<OrtSession>()
    init {
        try {
            for (name in listOf("encoder", "decoder", "joiner", "head")) OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                loaded += environment.createSession(context.assets.open("stop/$name.onnx").use { it.readBytes() }, options)
            }
        } catch (e: Throwable) {
            free()
            throw e
        }
    }
    private val encoder = loaded[0]
    private val decoder = loaded[1]
    private val joiner = loaded[2]
    private val head = loaded[3]
    private val states = encoder.inputInfo.entries.filter { it.key != "x" }.map { it.key to it.value.info as TensorInfo }
    private val outputs = encoder.outputNames.toList()

    @Volatile private var closed = false
    private var open = 0

    /** Null once the session has ended. */
    @Synchronized fun stream(): StopSounds? = if (closed) null else Stream().also { open++ }
    @Synchronized private fun done() { if (--open == 0 && closed) free() }
    /** A stream still at work keeps the model until it ends. */
    @Synchronized override fun close() { if (!closed) { closed = true; if (open == 0) free() } }
    private fun free() = loaded.forEach { runCatching { it.close() } }

    private fun floats(values: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)

    private inner class Stream : StopSounds {
        private var state: Map<String, OnnxTensor> = states.associate { (name, info) ->
            val shape = LongArray(info.shape.size) { if (info.shape[it] < 0) 1 else info.shape[it] }
            val n = shape.fold(1L) { a, b -> a * b }.toInt()
            name to if (info.type == OnnxJavaType.INT64) OnnxTensor.createTensor(environment, LongBuffer.wrap(LongArray(n)), shape) else floats(FloatArray(n), *shape)
        }
        private var held: OrtSession.Result? = null
        private val said = longArrayOf(0, 0)
        private var predicted = predict()
        // The part that knows the word looks back over [BACK] frames.
        private val back = Array(BACK) { FloatArray(WIDTH) }
        private var frame = 0
        private var over = false

        private fun predict(): FloatArray = OnnxTensor.createTensor(environment, LongBuffer.wrap(said.copyOf()), longArrayOf(1, 2)).use { y ->
            decoder.run(mapOf("y" to y)).use { FloatArray(WIDTH).also { to -> (it[0] as OnnxTensor).floatBuffer.get(to) } }
        }

        override fun next(frames: Array<FloatArray>): StopSounds.Heard {
            val sound = FloatArray(frames.size * SoundBands.BANDS)
            for ((i, one) in frames.withIndex()) one.copyInto(sound, i * SoundBands.BANDS)
            val out = floats(sound, 1, frames.size.toLong(), SoundBands.BANDS.toLong()).use { encoder.run(state + ("x" to it)) }
            val old = held
            val first = state
            held = out
            state = states.indices.associate { states[it].first to out[outputs[it + 1]].get() as OnnxTensor }
            if (old != null) old.close() else first.values.forEach { it.close() }
            val encoded = (out[0] as OnnxTensor).floatBuffer
            val steps = Array(encoded.remaining() / WIDTH) { FloatArray(WIDTH).also(encoded::get) }
            val pieces = ArrayList<StopSounds.Piece>()
            for (step in steps) {
                val best = floats(step, 1, WIDTH.toLong()).use { a -> floats(predicted, 1, WIDTH.toLong()).use { b ->
                    joiner.run(mapOf("encoder_out" to a, "decoder_out" to b)).use { result ->
                        val scores = (result[0] as OnnxTensor).floatBuffer
                        (0 until scores.remaining()).maxBy { scores[it] }
                    }
                } }
                if (best != 0 && best != UNKNOWN) {
                    pieces += StopSounds.Piece(this@StopModel.pieces[best], frame)
                    said[0] = said[1]; said[1] = best.toLong()
                    predicted = predict()
                }
                frame++
            }
            val all = FloatArray((BACK + steps.size) * WIDTH)
            for ((i, one) in (back.asList() + steps).withIndex()) one.copyInto(all, i * WIDTH)
            val sure = floats(all, 1, (BACK + steps.size).toLong(), WIDTH.toLong()).use { x -> head.run(mapOf("x" to x)).use { result ->
                val odds = (result[0] as OnnxTensor).floatBuffer
                List(steps.size) { i -> val stop = odds[i * 3 + 1]; val cancel = odds[i * 3 + 2]; if (stop >= cancel) "stop" to stop else "cancel" to cancel }
            } }
            val last = (back.asList() + steps).takeLast(BACK)
            for (i in 0 until BACK) back[i] = last[i]
            return StopSounds.Heard(pieces, sure)
        }

        override fun close() {
            if (over) return
            over = true
            held?.close() ?: state.values.forEach { it.close() }
            done()
        }
    }

    private companion object {
        const val WIDTH = 320
        const val BACK = 6
        const val UNKNOWN = 2
    }
}
