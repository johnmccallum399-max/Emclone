package com.lcdr.echo.audio

import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

object Player {
    /** Plays [file] and returns when it finishes; cancelling stops playback. */
    suspend fun play(file: File) = withContext(Dispatchers.Main) {
        val player = MediaPlayer()
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                player.setDataSource(file.absolutePath)
                player.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                player.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); true }
                cont.invokeOnCancellation { runCatching { player.stop() } }
                player.prepare()
                player.start()
            }
        } finally {
            player.release()
        }
    }
}
