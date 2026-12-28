// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/CoreDispatch.kt
package com.varuna.rustify.bridge

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/**
 * What the app's strings of JSON become on their way into the core's dispatcher, and the few answers that
 * are not an object or a list on their way back.
 */
internal object CoreDispatch {
    /**
     * A string of JSON as the value the dispatcher expects in its place.
     *
     * Text that does not parse becomes `null`, which the core then refuses or defaults: a failure
     * answer, not a throw.
     */
    fun value(json: String): JsonElement =
        runCatching { Json.parseToJsonElement(json) }.getOrDefault(JsonNull)

    /**
     * The same for JSON this app has just written, put in as it is. A library is a megabyte of it, and
     * [value] would read it all into a tree only to write it out again. Never for text from outside: what
     * is not JSON here spoils the whole call.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun ours(json: String): JsonElement = if (json.isBlank()) JsonNull else JsonUnquotedLiteral(json)

    /**
     * A bare string (`wrapLink`, `unwrapLink`, `resolveYouTubeId`,
     * `getAlternativeTrack`), answered as a JSON string. Anything else — a
     * failure envelope included — reads as `""`, nothing.
     */
    fun string(answer: String): String =
        runCatching { (Json.parseToJsonElement(answer) as? JsonPrimitive)?.takeIf { it.isString }?.content }
            .getOrNull() ?: ""

    /** What a failure envelope says went wrong; null when [answer] is not one. */
    fun failure(answer: String): String? =
        (value(answer) as? JsonObject)?.takeIf { (it["success"] as? JsonPrimitive)?.content == "false" }
            ?.let { (it["error"] as? JsonPrimitive)?.content }

    /** A JSON number; [default] if not one. */
    fun long(answer: String, default: Long): Long = answer.trim().toLongOrNull() ?: default

    /** `true` or `false`. */
    fun boolean(answer: String): Boolean = answer.trim() == "true"
}
