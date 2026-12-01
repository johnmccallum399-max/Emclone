package com.lcdr.echo

import com.lcdr.echo.audio.Wav
import com.lcdr.echo.data.ChatProtocol
import com.lcdr.echo.data.ChatStreamEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EchoLogicTest {

    @Test fun wavHeaderIsCanonicalMono16BitPcm() {
        val h = ByteBuffer.wrap(Wav.header(dataBytes = 48_000, sampleRate = 24_000)).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at: Int) = String(ByteArray(4) { h.get(at + it) }, Charsets.US_ASCII)
        assertEquals(44, h.capacity())
        assertEquals("RIFF", tag(0))
        assertEquals(36 + 48_000, h.getInt(4))
        assertEquals("WAVE", tag(8))
        assertEquals("fmt ", tag(12))
        assertEquals(16, h.getInt(16))
        assertEquals(1, h.getShort(20).toInt())        // PCM
        assertEquals(1, h.getShort(22).toInt())        // mono
        assertEquals(24_000, h.getInt(24))
        assertEquals(48_000, h.getInt(28))              // byte rate
        assertEquals(2, h.getShort(32).toInt())        // block align
        assertEquals(16, h.getShort(34).toInt())       // bits
        assertEquals("data", tag(36))
        assertEquals(48_000, h.getInt(40))
    }

    @Test fun parsesBackendStreamEvents() {
        assertEquals(ChatStreamEvent.Token("Hi"), ChatProtocol.parseLine("""data: {"type":"token","content":"Hi"}"""))
        assertEquals(ChatStreamEvent.Done("Hi there."), ChatProtocol.parseLine("""data: {"type":"done","content":"Hi there."}"""))
        assertEquals(ChatStreamEvent.Failed("boom"), ChatProtocol.parseLine("""data: {"type":"error","message":"boom"}"""))
        assertEquals(ChatStreamEvent.Other, ChatProtocol.parseLine("""data: {"type":"tool_call","name":"x","args":{}}"""))
        assertEquals(ChatStreamEvent.Other, ChatProtocol.parseLine("data: not json"))
        assertNull(ChatProtocol.parseLine(""))
        assertNull(ChatProtocol.parseLine(": keep-alive"))
    }

    @Test fun twinPromptSpeaksAsTheOwnerAndSuitsSpeech() {
        val p = ChatProtocol.twinPrompt("  Gypsy ")
        assertTrue(p.contains("AS Gypsy"))
        assertTrue(p.contains("no lists"))
        assertTrue(ChatProtocol.twinPrompt("").contains("the owner of this phone"))
    }
}
