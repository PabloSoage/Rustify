// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/Friends.kt
package com.varuna.rustify.bridge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// The wire of `core_engine/src/friends`.

/** [key] is the person: whoever has it is them. */
@Serializable
data class FriendsConfig(val key: String, val name: String, val relays: List<String>)

/** What another opens, and the same for a camera ([drawn], a row of ones and zeros a line). */
@Serializable
data class FriendsLink(val link: String, val drawn: List<String> = emptyList())

@Serializable
enum class Standing {
    @SerialName("asked") ASKED,
    @SerialName("asking") ASKING,
    @SerialName("friend") FRIEND,
    @SerialName("gone") GONE,
    @SerialName("blocked") BLOCKED,
}

@Serializable
data class Contact(val id: String = "", val name: String = "")

/** Somebody, with what they show of themselves. All of it was written by them. */
@Serializable
data class Friend(
    val id: String,
    val name: String = "",
    val alias: String = "",
    val standing: Standing = Standing.ASKED,
    val sharesTop: Boolean = false,
    val sharesNow: Boolean = false,
    val top: JsonObject? = null,
    val unread: Int = 0,
    val last: ChatMessage? = null,
    val now: JsonObject? = null,
) {
    /** Never empty: a key has at least its beginning. */
    val shown: String get() = alias.ifBlank { name }.ifBlank { id.take(8) }
}

@Serializable
data class ChatMessage(
    val id: String = "",
    val mine: Boolean = false,
    /** In seconds. */
    val at: Long = 0,
    val text: String = "",
    val body: JsonObject? = null,
    val replyTo: String = "",
    val myReaction: String = "",
    val theirReaction: String = "",
    /** No relay has it yet. */
    val waiting: Boolean = false,
)

@Serializable
data class FriendsState(val open: Int = 0, val friends: List<Friend> = emptyList())

@Serializable
data class FriendsNews(
    val type: String,
    val open: Int = 0,
    val id: String = "",
    val name: String = "",
    val text: String = "",
    val body: JsonObject? = null,
)
