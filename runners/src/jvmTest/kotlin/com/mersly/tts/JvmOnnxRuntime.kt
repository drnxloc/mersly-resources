package com.mersly.tts

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer

/** Real JVM [ModelRuntime] backed by `com.microsoft.onnxruntime:onnxruntime` for integration tests. */
class JvmOnnxRuntime(private val intraOpThreads: Int = 2) : ModelRuntime {
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    override fun available(): Boolean = true

    override suspend fun open(path: String): ModelSession {
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(intraOpThreads)
            options.setInterOpNumThreads(1)
            env.createSession(path, options)
        }
        return JvmModelSession(env, session)
    }
}

private class JvmModelSession(
    private val env: OrtEnvironment,
    private val session: OrtSession
) : ModelSession {
    override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
        val created = mutableListOf<OnnxTensor>()
        return try {
            val feed = inputs.mapValues { (_, tensor) -> tensor.toOnnx(env).also { created += it } }
            session.run(feed, outputs.toSet()).use { result ->
                outputs.associateWith { name ->
                    (result.get(name).get() as OnnxTensor).toTensor()
                }
            }
        } finally {
            created.forEach { it.close() }
        }
    }

    override fun close() = session.close()
}

private fun Tensor.toOnnx(env: OrtEnvironment): OnnxTensor = when {
    floats != null -> OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), shape)
    longs != null -> OnnxTensor.createTensor(env, LongBuffer.wrap(longs), shape)
    ints != null -> OnnxTensor.createTensor(env, IntBuffer.wrap(ints), shape)
    bools != null -> {
        val buf = ByteBuffer.allocateDirect(bools.size).order(ByteOrder.nativeOrder())
        bools.forEach { buf.put(if (it) 1 else 0) }
        buf.rewind()
        OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.BOOL)
    }
    else -> error("empty tensor")
}

private fun OnnxTensor.toTensor(): Tensor {
    val dims = info.shape
    val count = info.numElements.toInt()
    return when (info.type) {
        OnnxJavaType.FLOAT -> Tensor(dims, floats = FloatArray(count).also { floatBuffer.get(it) })
        OnnxJavaType.INT64 -> Tensor(dims, longs = LongArray(count).also { longBuffer.get(it) })
        OnnxJavaType.INT32 -> Tensor(dims, ints = IntArray(count).also { intBuffer.get(it) })
        OnnxJavaType.BOOL -> {
            val src = byteBuffer.duplicate()
            Tensor(dims, bools = BooleanArray(count) { src.get(it) != 0.toByte() })
        }
        else -> error("unsupported tensor type ${info.type}")
    }
}
