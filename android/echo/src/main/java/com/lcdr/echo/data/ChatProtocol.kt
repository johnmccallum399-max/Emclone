package com.lcdr.echo.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** One event from the backend's chat stream (`data: {json}` frames). */
sealed interface ChatStreamEvent {
    data class Token(val text: String) : ChatStreamEvent
    data class Done(val text: String) : ChatStreamEvent
    data class Failed(val message: String) : ChatStreamEvent
    /** Tool activity etc.; Echo advertises no device tools so it just ignores these. */
    data object Other : ChatStreamEvent
}

object ChatProtocol {
    private val json = Json { ignoreUnknownKeys = true }

    /** Parses one SSE line; returns null for blank lines, comments and non-data fields. */
    fun parseLine(line: String): ChatStreamEvent? {
        if (!line.startsWith("data:")) return null
        val obj = runCatching { json.parseToJsonElement(line.removePrefix("data:").trim()).jsonObject }
            .getOrNull() ?: return ChatStreamEvent.Other
        fun s(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull
        return when (s("type")) {
            "token" -> ChatStreamEvent.Token(s("content").orEmpty())
            "done" -> ChatStreamEvent.Done(s("content").orEmpty())
            "error" -> ChatStreamEvent.Failed(s("message") ?: "The assistant failed to reply.")
            else -> ChatStreamEvent.Other
        }
    }

    /**
     * The "talk to me as me" persona. The backend appends the owner's long-term
     * memory after this, so the clone knows what the assistant knows about them.
     */
    fun twinPrompt(ownerName: String): String {
        val who = ownerName.trim().ifEmpty { "the owner of this phone" }
        return """
            You are Echo: a voice twin of $who. You speak AS $who, in the first person, in their voice
            and manner, as if they were talking things through with themselves. Use what you know about
            them from memory. Never claim to be an AI assistant, and never pretend to be anyone else.
            Your words are spoken aloud in their cloned voice, so: plain conversational sentences, short
            replies (usually one to four sentences), no lists, headings, emoji or markdown.
        """.trimIndent()
    }
}
