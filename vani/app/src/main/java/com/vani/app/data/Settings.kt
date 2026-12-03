package com.vani.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.store by preferencesDataStore("vani_settings")

/** AES-GCM with a non-exportable Android Keystore key. Secrets are never logged. */
object SecretBox {
    private const val ALIAS = "vani_secret_key"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return g.generateKey()
    }
    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }
    fun decrypt(blob: String): String? = runCatching {
        val b = Base64.decode(blob, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b.copyOfRange(0, 12))) }
        String(c.doFinal(b.copyOfRange(12, b.size)))
    }.getOrNull()
}

data class Prefs(
    val silenceSec: Float = 1.5f,
    val model: String = "gemini-3.5-flash-lite",
    val wakeEnabled: Boolean = false,
    val wakeSensitivity: Float = 0.6f,
    val volumeDoubleDown: Boolean = true,
    val volumeUpDown: Boolean = false,
    val floatingButton: Boolean = false,
    val confirmRisky: Boolean = true,
    val hasGeminiKey: Boolean = false,
    val hasPicoKey: Boolean = false,
    val wakeModelPath: String = "",
)

class SettingsRepo(private val ctx: Context) {
    private object K {
        val silence = floatPreferencesKey("silence"); val model = stringPreferencesKey("model")
        val wake = booleanPreferencesKey("wake"); val sens = floatPreferencesKey("sens")
        val volDD = booleanPreferencesKey("voldd"); val volUD = booleanPreferencesKey("volud")
        val float = booleanPreferencesKey("float"); val confirm = booleanPreferencesKey("confirm")
        val gKey = stringPreferencesKey("gemini_key_enc"); val pKey = stringPreferencesKey("pico_key_enc")
        val wakeModel = stringPreferencesKey("wake_model")
    }
    val prefs: Flow<Prefs> = ctx.store.data.map { p ->
        Prefs(p[K.silence] ?: 1.5f, p[K.model] ?: "gemini-3.5-flash-lite", p[K.wake] ?: false, p[K.sens] ?: 0.6f,
            p[K.volDD] ?: true, p[K.volUD] ?: false, p[K.float] ?: false, p[K.confirm] ?: true,
            p[K.gKey] != null, p[K.pKey] != null, p[K.wakeModel] ?: "")
    }
    suspend fun edit(f: (MutablePreferences) -> Unit) { ctx.store.edit { f(it) } }
    suspend fun setSilence(v: Float) = edit { it[K.silence] = v.coerceIn(0.5f, 10f) }
    suspend fun setModel(v: String) = edit { it[K.model] = v }
    suspend fun setWake(v: Boolean) = edit { it[K.wake] = v }
    suspend fun setSens(v: Float) = edit { it[K.sens] = v }
    suspend fun setVolDD(v: Boolean) = edit { it[K.volDD] = v }
    suspend fun setVolUD(v: Boolean) = edit { it[K.volUD] = v }
    suspend fun setFloat(v: Boolean) = edit { it[K.float] = v }
    suspend fun setConfirm(v: Boolean) = edit { it[K.confirm] = v }
    suspend fun setWakeModel(v: String) = edit { it[K.wakeModel] = v }
    suspend fun saveGeminiKey(k: String) = edit { it[K.gKey] = SecretBox.encrypt(k.trim()) }
    suspend fun savePicoKey(k: String) = edit { it[K.pKey] = SecretBox.encrypt(k.trim()) }
    suspend fun geminiKey(): String? = ctx.store.data.first()[K.gKey]?.let(SecretBox::decrypt)
    suspend fun picoKey(): String? = ctx.store.data.first()[K.pKey]?.let(SecretBox::decrypt)
}
