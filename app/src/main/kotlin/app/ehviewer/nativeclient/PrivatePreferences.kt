package app.ehviewer.nativeclient

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PrivatePreferences(context: Context) {
    private val preferences = context.getSharedPreferences("ehviewer_private", Context.MODE_PRIVATE)

    // Optional display settings retain their historical fallback. Session restoration
    // uses readStored directly so an unreadable record cannot look like a missing one.
    suspend fun load(name: String): String? = withContext(Dispatchers.IO) {
        runCatching { readStored(name) }.getOrNull()
    }

    internal fun readStored(name: String): String? {
        val stored = preferences.getString(name, null) ?: return null
        val parts = stored.split(':')
        val versioned = name == "session" && parts.size == 3
        val alias = if (versioned) accountAlias(parts[0]) else defaultAlias
        require(parts.size == if (versioned) 3 else 2)
        val iv = Base64.decode(parts[parts.size - 2], Base64.NO_WRAP)
        val encrypted = Base64.decode(parts.last(), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, existingKey(alias), GCMParameterSpec(128, iv))
        cipher.updateAAD(name.toByteArray())
        return cipher.doFinal(encrypted).decodeToString()
    }

    // A successful explicit login gets a fresh key. This also recovers from a
    // permanently invalidated key without disturbing other encrypted preferences.
    fun replaceAccount(value: String?, remembered: SavedLogin? = null, forget: Boolean = false) = synchronized(PrivatePreferences::class.java) {
        val name = "session"
        val previous = try { preferences.getString(name, null) } catch (_: ClassCastException) { null }
        val oldAlias = previous?.split(':')?.takeIf { it.size == 3 }?.firstOrNull()?.let {
            runCatching { accountAlias(it) }.getOrNull()
        }
        val edit = preferences.edit()
        if (value == null) edit.remove(name) else {
            val id = java.util.UUID.randomUUID().toString()
            edit.putString(name, id + ":" + encrypt(name, value, createKey(accountAlias(id))))
        }
        if (remembered != null) {
            edit.putString("remembered", encrypt("remembered", remembered.encode(), writeKey()))
        } else if (forget) {
            edit.remove("remembered")
        } else {
            val old = runCatching { readStored("remembered")?.let(SavedLogin::decode) }.getOrNull()
            if (old != null) edit.putString("remembered", encrypt("remembered", old.paused().encode(), writeKey()))
        }
        check(edit.commit())
        if (oldAlias != null) runCatching { keyStore().deleteEntry(oldAlias) }
        Unit
    }

    private fun encrypt(name: String, value: String, key: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(name.toByteArray())
        return listOf(cipher.iv, cipher.doFinal(value.toByteArray())).joinToString(":") {
            Base64.encodeToString(it, Base64.NO_WRAP)
        }
    }

    suspend fun save(name: String, value: String?) = saveAll(name to value)

    suspend fun saveAll(vararg entries: Pair<String, String?>) = withContext(Dispatchers.IO) {
        writeEntries(*entries)
    }

    fun writeEntries(vararg entries: Pair<String, String?>) {
        val edit = preferences.edit()
        for ((name, value) in entries) {
            if (value == null) {
                edit.remove(name)
            } else {
                val id = if (name == "session") preferences.getString(name, null)
                    ?.split(':')?.takeIf { it.size == 3 }?.first() else null
                val key = when {
                    id != null -> existingKey(accountAlias(id))
                    name == "session" -> existingKey(defaultAlias)
                    else -> writeKey()
                }
                edit.putString(name, (id?.let { "$it:" } ?: "") + encrypt(name, value, key))
            }
        }
        check(edit.commit())
    }

    private companion object {
        const val defaultAlias = "ehviewer.local.preferences"
        fun accountAlias(id: String) = "ehviewer.account.${java.util.UUID.fromString(id)}"
        fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun existingKey(alias: String) = keyStore().getKey(alias, null) as? SecretKey
            ?: throw KeyStoreException("Missing preference key")

        @Synchronized
        fun writeKey(): SecretKey = keyStore().getKey(defaultAlias, null) as? SecretKey ?: createKey(defaultAlias)

        fun createKey(alias: String): SecretKey {
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
        }
    }
}
