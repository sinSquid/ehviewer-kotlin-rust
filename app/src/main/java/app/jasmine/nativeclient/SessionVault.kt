package app.jasmine.nativeclient

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One stable identity per login, shared by the UI and download workers. */
internal object SessionVault {
    data class Verification(val owner: AccountSession, val revision: Long, val status: LoginStatus)
    val verification = kotlinx.coroutines.flow.MutableStateFlow<Verification?>(null)

    @Synchronized fun report(request: Request, status: LoginStatus): Long {
        if (isCurrent(request)) verification.value = Verification(request.owner, revision, status)
        return nextRequest
    }

    @Synchronized fun isCurrent(result: Verification) = active === result.owner && revision == result.revision

    private val initialization = Mutex()
    private var initialized = false
    private var active: AccountSession? = null
    private var revision = 0L
    private var nextRequest = 0L
    private val writers = mutableMapOf<String, Long>()
    private lateinit var prefs: PrivatePreferences

    class ReadFailure : java.io.IOException("Local session could not be restored")

    suspend fun load(storage: PrivatePreferences): AccountSession? = initialization.withLock {
        if (!initialized) {
            prefs = storage
            val restored = withContext(Dispatchers.IO) {
                try {
                    storage.readStored(AccountSession.key)?.let { raw ->
                        AccountSession.decode(raw) ?: throw ReadFailure()
                    }
                } catch (error: Exception) {
                    if (BuildConfig.DEBUG) android.util.Log.w("JasmineSession", "restore_failed=${error.javaClass.simpleName}")
                    throw ReadFailure()
                }
            }
            synchronized(this) { active = restored }
            initialized = true
        }
        synchronized(this) { active }
    }

    suspend fun replace(value: AccountSession?) = initialization.withLock {
        withContext(Dispatchers.IO) {
            synchronized(this@SessionVault) {
                prefs.replaceAccount(value?.encode())
                verification.value = null
                active = value
                initialized = true
                revision++
                writers.clear()
            }
        }
    }

    class Request(val owner: AccountSession, val payload: JSONObject, val revision: Long, val order: Long)

    @Synchronized fun begin(owner: AccountSession): Request {
        if (active !== owner) throw ApiFailure("superseded", null, null)
        return Request(owner, owner.payload, revision, ++nextRequest)
    }

    @Synchronized fun isCurrent(request: Request) = active === request.owner && revision == request.revision

    @Synchronized fun accept(request: Request, response: JSONObject) {
        if (active !== request.owner) return
        val delta = response.optJSONObject("cookie_changes") ?: return
        val old = request.owner.payload
        val original = old.optJSONObject("cookie_jar") ?: response.optJSONObject("cookie_base") ?: return
        val jar = JSONObject(original.toString())
        val accepted = delta.keys().asSequence().filter { request.order >= (writers[it] ?: 0L) }.toList()
        var changed = false
        for (key in accepted) {
            if (delta.isNull(key)) {
                if (jar.has(key)) { jar.remove(key); changed = true }
            } else if (jar.opt(key)?.toString() != delta.get(key).toString()) {
                jar.put(key, delta.get(key))
                changed = true
            }
        }
        if (changed) {
            val updated = JSONObject(old.toString()).put("cookie_jar", jar).put("cookies", "")
            prefs.writeEntries(AccountSession.key to updated.toString())
            request.owner.payload = updated
            revision++
            if (BuildConfig.DEBUG) android.util.Log.d("JasmineSession", "origin=${updated.optString("origin")} cookies_changed=true")
        }
        accepted.forEach { writers[it] = request.order }
    }
}
