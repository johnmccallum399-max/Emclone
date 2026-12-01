package com.lcdr.echo.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException

@Serializable data class VoiceInfo(val name: String, val referenceSeconds: Double = 0.0, val createdAt: String = "")
@Serializable data class VoiceStatus(val model: String, val modelError: String? = null, val voice: VoiceInfo? = null)
@Serializable private data class EnrollResponse(val voice: VoiceInfo)
@Serializable private data class ErrorBody(val detail: String? = null)

class EchoHttpException(val code: Int, message: String) : IOException(message)

/** Talks to the voice server on the owner's PC (voice-server/ in this repo). */
class VoiceServerClient(
    private val http: OkHttpClient,
    private val prefs: Prefs,
    cacheDir: File,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val audioDir = File(cacheDir, "audio").apply { mkdirs() }

    private fun request(path: String): Request.Builder {
        val s = prefs.current
        if (!s.voiceConfigured) throw IOException("Set the voice server URL and token in Settings.")
        return Request.Builder()
            .url(s.voiceUrl.trimEnd('/') + path)
            .header("Authorization", "Bearer ${s.voiceToken}")
    }

    private fun Response.check(): Response {
        if (isSuccessful) return this
        val detail = runCatching { json.decodeFromString(ErrorBody.serializer(), body?.string().orEmpty()).detail }.getOrNull()
        close()
        throw EchoHttpException(
            code,
            when (code) {
                401 -> "The voice server rejected the token. Check it in Settings."
                else -> detail ?: "Voice server error $code."
            },
        )
    }

    suspend fun status(): VoiceStatus = withContext(Dispatchers.IO) {
        http.newCall(request("/status").get().build()).execute().check().use {
            json.decodeFromString(VoiceStatus.serializer(), it.body!!.string())
        }
    }

    /** Uploads a PCM WAV reference recording of the owner. */
    suspend fun enroll(wav: File, name: String): VoiceInfo = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("audio", wav.name, wav.asRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("consent", "true")
            .addFormDataPart("name", name)
            .build()
        http.newCall(request("/voice").put(body).build()).execute().check().use {
            json.decodeFromString(EnrollResponse.serializer(), it.body!!.string()).voice
        }
    }

    suspend fun forget() = withContext(Dispatchers.IO) {
        http.newCall(request("/voice").delete().build()).execute().check().close()
    }

    /** Synthesizes [text] in the owner's voice; returns a WAV file in the cache. */
    suspend fun speak(text: String): File = withContext(Dispatchers.IO) {
        val payload = """{"text":${Json.encodeToString(String.serializer(), text)}}"""
        val call = request("/speak").post(payload.toRequestBody("application/json".toMediaType())).build()
        val out = File(audioDir, "speech-${System.currentTimeMillis()}.wav")
        http.newCall(call).execute().check().use { res ->
            res.body!!.byteStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        // Keep the cache from growing without bound.
        audioDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(10)?.forEach { it.delete() }
        out
    }
}
