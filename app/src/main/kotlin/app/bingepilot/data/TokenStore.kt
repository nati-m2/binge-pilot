package app.bingepilot.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.bingepilot.core.OpenSubtitles
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Server tokens and the OpenSubtitles sign-in, encrypted with an Android Keystore AES key. */
class TokenStore(context: Context) : OpenSubtitles.Saved {
    private val sp = context.getSharedPreferences("bingepilot_secure", Context.MODE_PRIVATE)

    var accountToken: String?
        get() = read("account")
        set(v) = write("account", v)

    var serverToken: String?
        get() = read("server")
        set(v) = write("server", v)

    /** Every server connection kept on this device ([Connections] JSON; stored as "logins" since 2026-12-15). */
    var connections: String?
        get() = read("logins")
        set(v) = write("logins", v)

    override var osUser: String? get() = read("osUser"); set(v) = write("osUser", v)
    override var osPassword: String? get() = read("osPassword"); set(v) = write("osPassword", v)
    override var osToken: String? get() = read("osToken"); set(v) = write("osToken", v)
    override var osHost: String? get() = read("osHost"); set(v) = write("osHost", v)

    fun clear() = sp.edit().clear().apply()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun write(name: String, value: String?) {
        if (value == null) { sp.edit().remove(name).apply(); return }
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val blob = c.iv + c.doFinal(value.toByteArray())
        sp.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    private fun read(name: String): String? = runCatching {
        val blob = Base64.decode(sp.getString(name, null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
        String(c.doFinal(blob, 12, blob.size - 12))
    }.getOrNull()

    private companion object {
        const val ALIAS = "bingepilot_tokens"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
