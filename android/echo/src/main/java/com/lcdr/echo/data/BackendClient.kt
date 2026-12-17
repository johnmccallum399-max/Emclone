package com.lcdr.echo.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable private data class LoginRequest(val username: String, val password: String)
@Serializable private data class LoginUser(val username: String)
@Serializable private data class LoginResponse(val token: String, val user: LoginUser)
@Serializable private data class CreateConversationRequest(val title: String)
@Serializable private data class Conversation(val id: Long)
@Serializable private data class ConversationResponse(val conversation: Conversation)
@Serializable private data class ChatRequest(val message: String, val systemPrompt: String)

/** The owner's existing assistant backend: it supplies the words, the PC supplies the voice. */
class BackendClient(private val http: OkHttpClient, private val prefs: Prefs) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonType = "application/json".toMediaType()
    private var conversationId: Long? = null

    private fun url(path: String) = prefs.current.backendUrl.trimEnd('/') + path

    private fun authed(path: String): Request.Builder {
        val jwt = prefs.current.jwt.ifBlank { throw IOException("Sign in to your backend in Settings.") }
        return Request.Builder().url(url(path)).header("Authorization", "Bearer $jwt")
    }

    private fun failure(code: Int): IOException {
        if (code == 401) prefs.update { it.copy(jwt = "") }
        return EchoHttpException(code, if (code == 401) "Signed out: sign in again in Settings." else "Backend error $code.")
    }

    suspend fun login(username: String, password: String) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val body = json.encodeToString(LoginRequest.serializer(), LoginRequest(username.trim(), password))
        val req = Request.Builder().url(url("/api/auth/login")).post(body.toRequestBody(jsonType)).build()
        http.newCall(req).execute().use { res ->
            if (res.code == 401) throw EchoHttpException(401, "Wrong username or password.")
            if (!res.isSuccessful) throw EchoHttpException(res.code, "Backend error ${res.code}.")
            val login = json.decodeFromString(LoginResponse.serializer(), res.body!!.string())
            prefs.update { it.copy(jwt = login.token, username = login.user.username) }
        }
        conversationId = null
    }

    fun signOut() {
        prefs.update { it.copy(jwt = "") }
        conversationId = null
    }

    private fun ensureConversation(): Long {
        conversationId?.let { return it }
        val body = json.encodeToString(CreateConversationRequest.serializer(), CreateConversationRequest("Echo"))
        http.newCall(authed("/api/chat/conversations").post(body.toRequestBody(jsonType)).build()).execute().use { res ->
            if (!res.isSuccessful) throw failure(res.code)
            return json.decodeFromString(ConversationResponse.serializer(), res.body!!.string()).conversation.id
                .also { conversationId = it }
        }
    }

    /** Streams the twin's reply to [message]; ends with Done or Failed. */
    fun reply(message: String, ownerName: String): Flow<ChatStreamEvent> = flow {
        val id = ensureConversation()
        val body = json.encodeToString(ChatRequest.serializer(), ChatRequest(message, ChatProtocol.twinPrompt(ownerName)))
        val req = authed("/api/chat/conversations/$id/messages")
            .header("Accept", "text/event-stream")
            .post(body.toRequestBody(jsonType))
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw failure(res.code)
            val source = res.body!!.source()
            var finished = false
            while (!finished) {
                val line = source.readUtf8Line() ?: break
                when (val event = ChatProtocol.parseLine(line)) {
                    null, ChatStreamEvent.Other -> Unit
                    is ChatStreamEvent.Token -> emit(event)
                    is ChatStreamEvent.Done, is ChatStreamEvent.Failed -> { emit(event); finished = true }
                }
            }
            if (!finished) emit(ChatStreamEvent.Failed("The reply was cut off."))
        }
    }.flowOn(Dispatchers.IO)
}
