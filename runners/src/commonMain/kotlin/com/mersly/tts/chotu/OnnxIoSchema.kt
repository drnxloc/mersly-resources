package com.mersly.tts.chotu

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Metadata for one ONNX graph input or output tensor parsed from `onnx_io_schema.json` or `config.json`. */
data class TensorSpec(
    val name: String,
    val type: String,
    val shape: List<Long>
) {
    /** Total element count when dynamic dimensions are defaulted to `1`. */
    val elementCount: Int
        get() = shape.fold(1L) { acc, dim -> acc * (if (dim > 0L) dim else 1L) }.toInt()

    val resolvedShape: LongArray
        get() = LongArray(shape.size) { i -> shape[i].let { d -> if (d > 0L) d else 1L } }

    val isInt64: Boolean
        get() = "int64" in type.lowercase()

    val isInt32: Boolean
        get() = "int32" in type.lowercase()

    val isBool: Boolean
        get() = "bool" in type.lowercase()
}

/** Input and output tensor specifications for one ONNX model file. */
data class OnnxIoSchema(
    val inputs: List<TensorSpec>,
    val outputs: List<TensorSpec>
) {
    fun input(name: String): TensorSpec? = inputs.firstOrNull { it.name == name }

    fun output(name: String): TensorSpec? = outputs.firstOrNull { it.name == name }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Reads the [OnnxIoSchema] for [modelFile] from `onnx_io_schema.json` text.
         * Falls back to the first matching basename entry if the exact relative path differs.
         */
        fun parseSchemaFile(schemaJson: String, modelFile: String): OnnxIoSchema? {
            val root = runCatching { json.parseToJsonElement(schemaJson).jsonObject }.getOrNull() ?: return null
            val models = root["models"]?.jsonObject ?: return null
            val baseName = modelFile.substringAfterLast('/')
            val entry = models[modelFile]?.jsonObject
                ?: models.entries.firstOrNull { it.key.substringAfterLast('/') == baseName }?.value?.jsonObject
                ?: return null
            return parseObject(entry)
        }

        /** Reads `io_schema` from an upstream Chotu `config.json`. */
        fun parseFromConfig(configJson: String): OnnxIoSchema? {
            val root = runCatching { json.parseToJsonElement(configJson).jsonObject }.getOrNull() ?: return null
            val ioSchema = root["io_schema"]?.jsonObject ?: return null
            return parseObject(ioSchema)
        }

        private fun parseObject(obj: JsonObject): OnnxIoSchema? {
            val inputs = obj["inputs"]?.jsonArray?.mapNotNull(::parseSpec) ?: return null
            val outputs = obj["outputs"]?.jsonArray?.mapNotNull(::parseSpec) ?: return null
            return OnnxIoSchema(inputs, outputs)
        }

        private fun parseSpec(element: kotlinx.serialization.json.JsonElement): TensorSpec? {
            val obj = element as? JsonObject ?: return null
            val name = obj["name"]?.jsonPrimitive?.content ?: return null
            val type = obj["type"]?.jsonPrimitive?.content ?: "float"
            val dims = (obj["shape"] as? JsonArray).orEmpty().map { dim ->
                if (dim is JsonNull) {
                    1L
                } else {
                    val prim = dim.jsonPrimitive
                    prim.content.toLongOrNull()?.takeIf { it > 0L } ?: 1L
                }
            }
            return TensorSpec(name, type, dims)
        }
    }
}
