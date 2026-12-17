package com.lcdr.echo.data

import android.content.Context
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.lcdr.echo.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class EchoSettings(
    /** e.g. http://100.101.102.103:8765 (the PC's Tailscale address). */
    val voiceUrl: String = "",
    val voiceToken: String = "",
    val backendUrl: String = BuildConfig.BACKEND_URL,
    val jwt: String = "",
    val username: String = "",
    /** Whose clone this is; used in the "talk as me" persona. */
    val ownerName: String = "",
) {
    val voiceConfigured get() = voiceUrl.isNotBlank() && voiceToken.isNotBlank()
    val signedIn get() = jwt.isNotBlank()
}

/** Tokens live here, so everything is encrypted at rest (Keystore-backed AES-256). */
class Prefs(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "echo_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<EchoSettings> = _settings.asStateFlow()
    val current get() = _settings.value

    fun update(transform: (EchoSettings) -> EchoSettings) {
        val next = transform(_settings.value)
        prefs.edit {
            putString("voiceUrl", next.voiceUrl.trim().trimEnd('/'))
            putString("voiceToken", next.voiceToken.trim())
            putString("backendUrl", next.backendUrl.trim().trimEnd('/'))
            putString("jwt", next.jwt)
            putString("username", next.username)
            putString("ownerName", next.ownerName)
        }
        _settings.value = next
    }

    private fun load(): EchoSettings {
        val d = EchoSettings()
        fun s(key: String, default: String) = prefs.getString(key, null) ?: default
        return EchoSettings(
            voiceUrl = s("voiceUrl", d.voiceUrl),
            voiceToken = s("voiceToken", d.voiceToken),
            backendUrl = s("backendUrl", d.backendUrl),
            jwt = s("jwt", ""),
            username = s("username", ""),
            ownerName = s("ownerName", ""),
        )
    }
}
