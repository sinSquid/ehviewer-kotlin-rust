package app.ehviewer.nativeclient

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

// Kept in the same encrypted store as the session, never in the settings backup.
internal class SavedLogin(val user: String, val password: String, val member: String, val automatic: Boolean) {
    fun encode(): String = JSONObject().put("user",user).put("password",password)
        .put("member",member).put("automatic",automatic).toString()
    fun matches(session: String) = member.startsWith("ipb_member_id=") && member == session.substringBefore(';')
    fun paused() = SavedLogin(user,password,member,false)

    companion object {
        fun decode(text: String): SavedLogin? = runCatching {
            val data = JSONObject(text)
            SavedLogin(data.getString("user"),data.getString("password"),data.getString("member"),
                data.optBoolean("automatic")).takeIf { it.user.isNotBlank() && it.password.isNotEmpty() }
        }.getOrNull()
    }
}

private val attempted = AtomicBoolean()

internal suspend fun restoreLogin(vault: PrivatePreferences, setup: Api, expired: String): String? {
    val credentials = vault.load("remembered")?.let(SavedLogin::decode)
    val saved = credentials?.takeIf { it.automatic && it.matches(expired) && attempted.compareAndSet(false,true) }
    val current = withContext(Dispatchers.IO) {
        synchronized(PrivatePreferences::class.java) {
            val actual = vault.readStored("session")
            if (actual == expired) vault.replaceAccount(null)
            actual
        }
    }
    if (current != expired) return current
    if (saved == null) return null
    return try {
        val restored = setup.call("signin","user" to saved.user,"password" to saved.password).getString("session")
        if (!saved.matches(restored)) return null
        withContext(Dispatchers.IO) {
            synchronized(PrivatePreferences::class.java) {
                if (vault.readStored("session") != null || vault.readStored("remembered") != saved.paused().encode()) null
                else {
                    vault.replaceAccount(restored, saved)
                    restored
                }
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (_: ApiError) { null }
}
