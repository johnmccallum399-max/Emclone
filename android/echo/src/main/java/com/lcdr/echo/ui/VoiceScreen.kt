package com.lcdr.echo.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lcdr.echo.EchoApp
import com.lcdr.echo.audio.Player
import com.lcdr.echo.audio.WavRecorder
import com.lcdr.echo.data.VoiceStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/** Varied, natural sentences; read at a normal pace in a quiet room. */
const val ENROL_PASSAGE =
    "Good morning. Here's where things stand: two meetings today, one at ten and one after lunch. " +
        "The rest of the afternoon is clear, so if anything urgent comes up, we can handle it then. " +
        "I checked the weather, too. Expect light rain this evening, so take a jacket. " +
        "Quick question: do you want me to send that message now, or wait until tomorrow? " +
        "Either way works. I just don't want it landing at the wrong time."

const val MIN_SECONDS = 10f
const val GOOD_SECONDS = 20f
const val MAX_SECONDS = 60f

class VoiceViewModel(app: Application) : AndroidViewModel(app) {
    private val voice = (app as EchoApp).voice
    private val recorder = WavRecorder()
    private val take = File(app.filesDir, "enrol-take.wav")

    var status by mutableStateOf<VoiceStatus?>(null); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var recording by mutableStateOf(false); private set
    var seconds by mutableFloatStateOf(0f); private set
    var recordedSeconds by mutableFloatStateOf(if (take.exists()) (take.length() - 44) / 2f / 24_000 else 0f); private set
    var consent by mutableStateOf(false)
    var name by mutableStateOf("My voice")
    var uploading by mutableStateOf(false); private set
    private var recordJob: Job? = null

    fun refresh() = viewModelScope.launch {
        loading = true
        runCatching { voice.status() }.onSuccess { status = it; error = null }.onFailure { error = it.friendly() }
        loading = false
    }

    fun toggleRecording() {
        if (recording) {
            recordJob?.cancel()
            return
        }
        error = null
        seconds = 0f
        recording = true
        recordJob = viewModelScope.launch {
            try {
                recorder.record(take, onSeconds = { s ->
                    seconds = s
                    if (s >= MAX_SECONDS) recordJob?.cancel()
                })
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) error = e.friendly()
            }
        }
        recordJob?.invokeOnCompletion {
            recording = false
            recordedSeconds = seconds
            if (seconds < MIN_SECONDS) error = "That take was ${"%.0f".format(seconds)}s; record at least ${MIN_SECONDS.toInt()}s."
        }
    }

    fun playTake() = viewModelScope.launch { runCatching { Player.play(take) } }

    fun upload() {
        if (uploading || !consent || recordedSeconds < MIN_SECONDS) return
        uploading = true
        error = null
        viewModelScope.launch {
            runCatching { voice.enroll(take, name.ifBlank { "My voice" }) }
                .onSuccess {
                    take.delete() // the PC has it now; don't keep a copy of the owner's voice on the phone
                    recordedSeconds = 0f
                    consent = false
                    refresh()
                }
                .onFailure { error = it.friendly() }
            uploading = false
        }
    }

    fun test() = viewModelScope.launch {
        uploading = true
        runCatching { Player.play(voice.speak("Hi. This is Echo, speaking in your voice.")) }.onFailure { error = it.friendly() }
        uploading = false
    }

    fun forget() = viewModelScope.launch {
        runCatching { voice.forget() }.onSuccess { refresh() }.onFailure { error = it.friendly() }
    }

    override fun onCleared() { recordJob?.cancel() }
}

@Composable
fun VoiceScreen(modifier: Modifier, vm: VoiceViewModel = viewModel()) {
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.toggleRecording() }
    LaunchedEffect(Unit) { vm.refresh() }
    val enrolled = vm.status?.voice

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("My voice", style = MaterialTheme.typography.titleLarge)
        if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        vm.status?.let { s ->
            Text(
                when (s.model) {
                    "ready" -> "Voice server ready."
                    "loading" -> "Voice server is loading the model (first start downloads it)…"
                    else -> "Voice server error: ${s.modelError}"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (enrolled != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(enrolled.name, style = MaterialTheme.typography.titleMedium)
                    Text("Cloned from ${"%.0f".format(enrolled.referenceSeconds)}s of you speaking.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.test() }, enabled = !vm.uploading) { Text("Test it") }
                        OutlinedButton(onClick = { vm.forget() }, enabled = !vm.uploading) { Text("Delete voice") }
                    }
                }
            }
            Text("Re-record below to replace it.", style = MaterialTheme.typography.labelMedium)
        }

        Text(
            "Read this aloud in your normal voice, somewhere quiet, phone about 20 cm away. " +
                "Aim for ${GOOD_SECONDS.toInt()}–30 seconds; it stops at ${MAX_SECONDS.toInt()}.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Card(Modifier.fillMaxWidth()) { Text(ENROL_PASSAGE, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge) }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                if (vm.recording || context.hasMic()) vm.toggleRecording() else mic.launch(Manifest.permission.RECORD_AUDIO)
            }, enabled = !vm.uploading) {
                Icon(if (vm.recording) Icons.Default.Stop else Icons.Default.FiberManualRecord, null,
                    tint = if (vm.recording) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                Text(if (vm.recording) " Stop" else if (vm.recordedSeconds > 0) " Re-record" else " Record")
            }
            if (!vm.recording && vm.recordedSeconds >= MIN_SECONDS) {
                OutlinedButton(onClick = { vm.playTake() }) { Icon(Icons.Default.PlayArrow, null); Text(" Listen") }
            }
            Text("%.1fs".format(if (vm.recording) vm.seconds else vm.recordedSeconds), style = MaterialTheme.typography.labelLarge)
        }

        if (!vm.recording && vm.recordedSeconds >= MIN_SECONDS) {
            OutlinedTextField(vm.name, { vm.name = it.take(100) }, label = { Text("Voice name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = vm.consent, onCheckedChange = { vm.consent = it })
                Text("This is my own voice, and I consent to cloning it on my PC.", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = vm::upload, enabled = vm.consent && !vm.uploading, modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.uploading) "Cloning on your PC…" else if (enrolled != null) "Replace my voice" else "Create my voice")
            }
        }
        if (vm.uploading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
