package com.lcdr.echo.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Records mono 16-bit PCM straight to a WAV file. The voice server only
 * accepts PCM WAV, so recording it directly avoids any transcoding.
 */
class WavRecorder(private val sampleRate: Int = 24_000) {

    /** Records into [out] until the calling coroutine is cancelled. Returns recorded seconds. */
    @SuppressLint("MissingPermission") // callers check RECORD_AUDIO first
    suspend fun record(out: File, onLevel: (Float) -> Unit = {}, onSeconds: (Float) -> Unit = {}): Float =
        withContext(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufferSize = maxOf(minBuf, sampleRate / 5 * 2) // ~200 ms
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize,
            )
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
            var dataBytes = 0
            RandomAccessFile(out, "rw").use { file ->
                file.setLength(0)
                file.write(ByteArray(Wav.HEADER_SIZE)) // placeholder, patched at the end
                val buf = ShortArray(bufferSize / 2)
                val bytes = ByteArray(buf.size * 2)
                recorder.startRecording()
                try {
                    while (coroutineContext.isActive) {
                        val n = recorder.read(buf, 0, buf.size)
                        if (n <= 0) continue
                        var sum = 0.0
                        for (i in 0 until n) {
                            val v = buf[i].toInt()
                            bytes[i * 2] = (v and 0xff).toByte()
                            bytes[i * 2 + 1] = (v shr 8 and 0xff).toByte()
                            sum += v.toDouble() * v
                        }
                        file.write(bytes, 0, n * 2)
                        dataBytes += n * 2
                        val rms = sqrt(sum / n) / 32768.0
                        onLevel((20 * log10(rms.coerceAtLeast(1e-6))).toFloat())
                        onSeconds(dataBytes / 2f / sampleRate)
                    }
                } finally {
                    recorder.stop()
                    recorder.release()
                    file.seek(0)
                    file.write(Wav.header(dataBytes, sampleRate))
                }
            }
            dataBytes / 2f / sampleRate
        }
}
