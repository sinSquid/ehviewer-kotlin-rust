package app.ehviewer.nativeclient

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

// Opt-in only. The test uses a private, one-time input and never opens an Activity.
class DirectLoginTest {
    @Test fun backgroundLogin() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val step = args.getString("loginStep")
        assumeTrue(step == "submit" || step == "restore")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val vault = PrivatePreferences(ctx)
        val db = ctx.filesDir.resolve("gallery.db").path
        val prefs = ctx.getSharedPreferences("ui", 0)
        val guest = Api("eh", "", db)
        guest.call("network", "proxy" to prefs.getString("proxy","").orEmpty(),
            "timeout" to prefs.getString("timeout","18").orEmpty())
        if (step == "submit") {
            val input = File(ctx.cacheDir, "eh-login-once")
            val values = try { input.readLines() } finally { input.delete() }
            check(values.size == 2)
            val result = guest.call("signin", "user" to values[0], "password" to values[1])
            val value = result.getString("session")
            val old = vault.load("session")
            check(old.isNullOrEmpty() || old.substringBefore(';') == value.substringBefore(';'))
            vault.replaceAccount(value)
        } else {
            val stored = checkNotNull(vault.load("session"))
            check(Api("eh", stored, db).call("validate").getBoolean("valid"))
        }
        Unit
    }
}
