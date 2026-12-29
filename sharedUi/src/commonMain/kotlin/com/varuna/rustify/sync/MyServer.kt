// sharedUi/src/commonMain/kotlin/com/varuna/rustify/sync/MyServer.kt
package com.varuna.rustify.sync

import com.varuna.rustify.bridge.RustifyJson
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.AppPlatform
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The person's own `rustify-server`, once this app is let into it: it can hear songs for it ([com.varuna.rustify.player.FarEars]),
 * keep the devices' copy ([ServerCopy]) and serve its music to other players. In a browser it is the server the page is from.
 *
 * What is kept is where it is and the session it gave, which is a secret; never its password.
 */
object MyServer {
    private const val KEY_ADDRESS = "my_server_address"
    private const val KEY_SESSION = "my_server_session"
    private const val KEY_HEARS = "my_server_hears"

    /** Where it is, and what it knows this app by. */
    class Place(val address: String, val session: String)

    /** What a server answered; [tag] says which copy a file was. */
    class Answer(val status: Int, val text: String, val tag: String?) {
        val fine: Boolean get() = status in 200..299
    }

    /** The way in, with a session. */
    fun interface Door {
        suspend fun ask(method: String, path: String, body: String?, from: String?): Answer
        suspend fun get(path: String) = ask("GET", path, null, null)
        suspend fun post(path: String, body: String = "{}") = ask("POST", path, body, null)
    }

    /** In a browser: the server the page came from, with the browser's own session. */
    var ofThisPage: Door? = null

    private val _changes = MutableStateFlow(0)

    /** Moves when the app is let in or leaves. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun place(prefs: KeyValueStore): Place? {
        val address = prefs.getString(KEY_ADDRESS)?.ifBlank { null } ?: return null
        return Place(address, prefs.getString(KEY_SESSION)?.ifBlank { null } ?: return null)
    }

    fun door(prefs: KeyValueStore): Door? = ofThisPage ?: place(prefs)?.let { FarDoor(it, http) }

    /** Whether songs are heard there. */
    fun hears(prefs: KeyValueStore): Boolean = prefs.getBoolean(KEY_HEARS, true)
    fun setHears(prefs: KeyValueStore, on: Boolean) = prefs.putBoolean(KEY_HEARS, on)

    private val http by lazy {
        httpClient {
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 60_000
            }
        }
    }

    /** Lets this app in with a [code] the server gave (`/api/pair`). */
    suspend fun enter(prefs: KeyValueStore, address: String, code: String): ServerLink.Outcome = letIn(prefs, address) { base ->
        val answer = FarDoor(Place(base, ""), http).post("/pair", buildJsonObject { put("code", code.trim()) }.toString())
        if (answer.fine) RustifyJson.decodeFromString<Session>(answer.text).session else null
    }

    /** The same with the name and the password of its account. */
    suspend fun enter(prefs: KeyValueStore, address: String, user: String, password: String): ServerLink.Outcome =
        letIn(prefs, address) { base -> ServerLink.signIn(base, user, password) }

    private suspend fun letIn(prefs: KeyValueStore, address: String, ask: suspend (String) -> String?): ServerLink.Outcome {
        val base = ServerLink.normalise(address) ?: return ServerLink.Outcome.BadAddress
        if (!ServerLink.mayCarryCookie(base)) return ServerLink.Outcome.Insecure
        val session = try {
            ask(base)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            return ServerLink.Outcome.Failed(e.message ?: e::class.simpleName ?: "error")
        } ?: return ServerLink.Outcome.WrongToken
        prefs.putString(KEY_ADDRESS, base)
        prefs.putString(KEY_SESSION, session)
        _changes.value++
        return ServerLink.Outcome.Linked
    }

    /** Gives the session back and forgets the server. What it was keeping stays there. */
    suspend fun leave(prefs: KeyValueStore) {
        runCatching { door(prefs)?.post("/logout") }
        prefs.remove(KEY_SESSION)
        DriveSyncPrefs.ofServer(prefs).isAutoSync = false
        _changes.value++
    }

    /** A server a link or a code asks this app to go to. Nothing is done until the person says so. */
    data class Invitation(val address: String, val code: String)

    private val _invited = MutableStateFlow<Invitation?>(null)
    val invited: StateFlow<Invitation?> = _invited.asStateFlow()

    /** [query] is that of `rustify://server?at=…&code=…`. */
    fun invite(query: String) {
        val said = DriveOAuth.queryOf("?" + query.removePrefix("?"))
        val base = said["at"]?.let(ServerLink::normalise)?.takeIf(ServerLink::mayCarryCookie) ?: return
        _invited.value = Invitation(base, said["code"].orEmpty().filter(Char::isLetterOrDigit).take(12))
    }

    fun answered() { _invited.value = null }

    @Serializable
    private class Session(val session: String)

    /** A code for another app: what its camera reads ([drawn], a row of ones and zeros a line), or one types. */
    @Serializable
    class Pairing(val code: String, val address: String? = null, val drawn: List<String>? = null)

    suspend fun invitation(door: Door): Pairing? = door.post("/api/pair").takeIf { it.fine }?.let { RustifyJson.decodeFromString(it.text) }

    /** How the music of the server's folders is served to other players. */
    @Serializable
    class Players(val on: Boolean, val user: String, val password: String, val address: String? = null, val songs: Int = 0, val folders: Int = 0)

    suspend fun players(door: Door, on: Boolean? = null, renew: Boolean = false): Players? = door.post(
        "/api/subsonic", buildJsonObject { on?.let { put("on", it) }; if (renew) put("renew", true) }.toString(),
    ).takeIf { it.fine }?.let { RustifyJson.decodeFromString(it.text) }

    /** Brings this device and the copy on the server together, as [DriveSync] does with Drive's. */
    suspend fun sync(platform: AppPlatform, device: RustifyBackup.Device, spotify: SpotifyRepository?, ytm: YtMusicRepository?) {
        val prefs = platform.prefs()
        val door = door(prefs) ?: return
        val sync = DriveSync(platform, device, spotify, ytm, ServerCopy(door), DriveSyncPrefs.ofServer(prefs), BackupVault(prefs, "server_backup_key"))
        // Another device wrote while this one was putting both together: once more, from what it left.
        for (go in 1..3) {
            try {
                return sync.syncNow("")
            } catch (e: CopyMoved) {
                if (go == 3) throw e
            }
        }
    }

    /** This device, for the copy, where Drive's sign-in has no name for it. */
    @OptIn(ExperimentalUuidApi::class)
    fun device(platform: AppPlatform, known: RustifyBackup.Device?): RustifyBackup.Device = known ?: run {
        val prefs = platform.prefs()
        val id = prefs.getString("my_device_id") ?: Uuid.random().toString().also { prefs.putString("my_device_id", it) }
        RustifyBackup.Device(id, platform.kind.name.lowercase().replaceFirstChar { it.uppercase() })
    }
}

/** [MyServer.Door] to a server that is somewhere else. */
class FarDoor(private val place: MyServer.Place, private val http: HttpClient) : MyServer.Door {
    override suspend fun ask(method: String, path: String, body: String?, from: String?): MyServer.Answer {
        val answer = http.request(place.address + path) {
            this.method = HttpMethod.parse(method)
            if (place.session.isNotEmpty()) header(HttpHeaders.Cookie, "${ServerLink.SESSION_COOKIE}=${place.session}")
            from?.let { header(HttpHeaders.IfMatch, it) }
            body?.let { contentType(ContentType.Application.Json); setBody(it) }
        }
        return MyServer.Answer(answer.status.value, answer.bodyAsText(), answer.headers[HttpHeaders.ETag])
    }
}

/** The copy was changed by another device since it was read. */
class CopyMoved : Exception("the copy on the server changed meanwhile")

/** The devices' copy on one's own server instead of in Drive: a file is called by its name, and there is no token. */
class ServerCopy(private val door: MyServer.Door) : DriveApi() {
    private val read = mutableMapOf<String, String>()

    private fun at(name: String) = "/api/vault/$name"

    override suspend fun findBackupFileId(accessToken: String, name: String): String? {
        val answer = door.get(at(name))
        read[name] = answer.tag.orEmpty()
        return when {
            answer.status == 404 -> null
            answer.fine -> name
            else -> throw DriveException("your server answered ${answer.status}")
        }
    }

    override suspend fun downloadText(accessToken: String, fileId: String): String {
        val answer = door.get(at(fileId))
        if (!answer.fine) throw DriveException("your server answered ${answer.status}")
        read[fileId] = answer.tag.orEmpty()
        return answer.text
    }

    override suspend fun delete(accessToken: String, fileId: String) {
        door.ask("DELETE", at(fileId), null, null)
    }

    override suspend fun uploadText(accessToken: String, name: String, json: String, existingFileId: String?): String {
        val answer = door.ask("PUT", at(name), json, read[name].orEmpty())
        if (answer.status == 412) throw CopyMoved()
        if (!answer.fine) throw DriveException("your server answered ${answer.status}")
        read[name] = answer.tag.orEmpty()
        return name
    }
}
