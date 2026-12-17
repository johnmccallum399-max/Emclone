package com.lcdr.echo.ui

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lcdr.echo.EchoApp
import com.lcdr.echo.audio.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

class ReadViewModel(app: Application) : AndroidViewModel(app) {
    private val voice = (app as EchoApp).voice

    var text by mutableStateOf("")
    var busy by mutableStateOf(false); private set
    var playing by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    /** Last synthesized clip, for share/save without re-synthesizing. */
    var clip by mutableStateOf<File?>(null); private set
    private var clipText: String? = null
    private var job: Job? = null

    private suspend fun ensureClip(): File {
        val current = clip
        if (current != null && current.exists() && clipText == text) return current
        busy = true
        try {
            return voice.speak(text).also { clip = it; clipText = text }
        } finally {
            busy = false
        }
    }

    fun play() {
        if (text.isBlank() || busy) return
        error = null; notice = null
        job = viewModelScope.launch {
            try {
                val file = ensureClip()
                playing = true
                Player.play(file)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = e.friendly()
            } finally {
                playing = false
            }
        }
    }

    fun stop() { job?.cancel() }

    fun withClip(action: (File) -> Unit) {
        if (text.isBlank() || busy) return
        error = null; notice = null
        viewModelScope.launch {
            runCatching { ensureClip() }.onSuccess(action).onFailure { error = it.friendly() }
        }
    }

    fun saved(name: String?) {
        notice = name?.let { "Saved to Downloads as $it" } ?: "Saving needs Android 10+; use Share instead."
    }
}

@Composable
fun ReadScreen(modifier: Modifier, shared: String?, onSharedConsumed: () -> Unit, vm: ReadViewModel = viewModel()) {
    val context = LocalContext.current
    LaunchedEffect(shared) {
        if (shared != null) { vm.text = shared; onSharedConsumed() }
    }
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Read in my voice", style = MaterialTheme.typography.titleLarge)
        Text(
            "Type or paste anything, or share text to Echo from another app. It's spoken by your clone on your PC.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = vm.text,
            onValueChange = { vm.text = it.take(5000) },
            label = { Text("Text (${vm.text.length}/5000)") },
            minLines = 6,
            maxLines = 14,
            modifier = Modifier.fillMaxWidth(),
        )
        if (vm.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Generating on your PC…", style = MaterialTheme.typography.labelMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.playing) {
                Button(onClick = vm::stop) { Icon(Icons.Default.Stop, null); Text(" Stop") }
            } else {
                Button(onClick = vm::play, enabled = vm.text.isNotBlank() && !vm.busy) {
                    Icon(Icons.Default.PlayArrow, null); Text(" Speak")
                }
            }
            OutlinedButton(onClick = { vm.withClip(context::shareWav) }, enabled = vm.text.isNotBlank() && !vm.busy) {
                Icon(Icons.Default.Share, null); Text(" Share")
            }
            OutlinedButton(
                onClick = { vm.withClip { vm.saved(context.saveWavToDownloads(it)) } },
                enabled = vm.text.isNotBlank() && !vm.busy,
            ) { Icon(Icons.Default.Download, null); Text(" Save") }
        }
        vm.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
