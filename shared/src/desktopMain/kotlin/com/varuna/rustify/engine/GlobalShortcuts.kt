package com.varuna.rustify.engine

import com.varuna.rustify.bridge.NativeLibrary
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Keys that work with the window hidden (`core_engine/src/hotkeys.rs`, feature `hotkeys`). Off until Settings turns them on. */
object GlobalShortcuts {
    enum class Action(val wire: String, val usual: String) {
        PLAY("play", "Control+Alt+Space"),
        NEXT("next", "Control+Alt+ArrowRight"),
        PREVIOUS("previous", "Control+Alt+ArrowLeft"),
        LOUDER("louder", "Control+Alt+ArrowUp"),
        QUIETER("quieter", "Control+Alt+ArrowDown"),
        LIKE("like", "Control+Alt+KeyL"),
        SHOW("show", "Control+Alt+KeyR"),
    }

    /** `hotkeys::Started`: [refused] are taken by another program; [bySystem], the desktop asks the user which keys. */
    @Serializable
    data class State(val refused: List<String> = emptyList(), val bySystem: Boolean = false, val on: Boolean = false, val error: String? = null)

    const val ENABLED = "global_shortcuts"
    private const val KEY = "global_shortcut_"
    private const val TAG = "GlobalShortcuts"

    private external fun holdNative(keysJson: String): String
    private external fun pollNative(timeoutMs: Int): String

    private val now = MutableStateFlow(State())
    val state: StateFlow<State> = now
    private val oneAtATime = Mutex()

    /** Empty for an action with no keys. */
    fun keysOf(prefs: KeyValueStore, action: Action): String = prefs.getString(KEY + action.wire) ?: action.usual

    fun setKeys(prefs: KeyValueStore, action: Action, keys: String) = prefs.putString(KEY + action.wire, keys)

    /** Takes the keys Settings says, or lets go of them all. Waits for the user where it is the desktop that asks. */
    suspend fun apply(prefs: KeyValueStore) = hold(
        if (!prefs.getBoolean(ENABLED, false)) emptyMap()
        else Action.entries.associate { it.wire to keysOf(prefs, it) }.filterValues { it.isNotEmpty() },
    )

    /** Lets go of them for a moment: to hear which ones the user presses. */
    suspend fun rest() = hold(emptyMap())

    private suspend fun hold(keys: Map<String, String>) = oneAtATime.withLock {
        if (keys.isEmpty() && !now.value.on) return@withLock
        now.value = withContext(Dispatchers.IO) {
            runCatching {
                NativeLibrary.load()
                val answer = holdNative(JsonObject(keys.mapValues { JsonPrimitive(it.value) }).toString())
                val said = EngineJson.parseToJsonElement(answer) as JsonObject
                (said["error"] as? JsonPrimitive)?.let { State(error = it.content) }
                    ?: EngineJson.decodeFromString(State.serializer(), answer).copy(on = keys.isNotEmpty())
            }.getOrElse {
                Log.w(TAG, "no global shortcuts", it)
                State(error = it.message.orEmpty())
            }
        }
    }

    /** What is pressed, for as long as it is collected. */
    val pressed: Flow<Action> = flow {
        while (currentCoroutineContext().isActive) {
            if (!now.value.on) {
                kotlinx.coroutines.delay(500)
                continue
            }
            val said = runCatching { pollNative(1_000) }.getOrDefault("")
            Action.entries.firstOrNull { it.wire == said }?.let { emit(it) }
        }
    }.flowOn(Dispatchers.IO)
}
