package com.lcdr.assistant.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Records clean, full-band voice samples for cloning. Unlike the pipeline
 * recorder (16 kHz, speech-recognition tuned), cloning quality depends on
 * fidelity, so this uses the raw mic at 44.1 kHz / 128 kbps AAC.
 */
@Singleton
class SampleRecorder @Inject constructor(@ApplicationContext private val context: Context) {

    private val dir get() = File(context.filesDir, "voice-samples").apply { mkdirs() }
    private var recorder: MediaRecorder? = null
    private var startedAt = 0L

    fun fileFor(index: Int) = File(dir, "sample_$index.m4a")

    fun start(index: Int) {
        stop()
        val file = fileFor(index).apply { delete() }
        recorder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(128_000)
            setOutputFile(file.absolutePath)
            prepare()
            start()
        }
        startedAt = System.currentTimeMillis()
    }

    /** Stops recording; returns the duration in ms, or null if nothing usable was captured. */
    fun stop(): Long? {
        val active = recorder ?: return null
        recorder = null
        val duration = System.currentTimeMillis() - startedAt
        return try {
            active.stop()
            duration
        } catch (e: RuntimeException) {
            // stop() throws when no audio was captured (e.g. stopped instantly).
            null
        } finally {
            active.release()
        }
    }

    val isRecording get() = recorder != null

    fun clear() {
        stop()
        dir.listFiles()?.forEach { it.delete() }
    }
}
