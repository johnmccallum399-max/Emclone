package com.lcdr.assistant.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.lcdr.assistant.data.prefs.SettingsStore
import com.lcdr.assistant.data.remote.LcdrApi
import com.lcdr.assistant.data.remote.VoiceCloneDto
import com.lcdr.assistant.tools.PermissionRationale
import com.lcdr.assistant.tools.UiBroker
import com.lcdr.assistant.ui.common.userMessage
import com.lcdr.assistant.voice.PipelineVoice
import com.lcdr.assistant.voice.SampleRecorder
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject

/** Short passages with varied sounds and intonation; read naturally, at a normal pace. */
val CLONE_PASSAGES = listOf(
    "Good morning. Here's where things stand: two meetings today, one at ten and one after lunch. " +
        "The rest of the afternoon is clear, so if anything urgent comes up, we can handle it then.",
    "I checked the weather before you asked. Expect light rain this evening, around six or seven. " +
        "Take a jacket, and maybe leave a few minutes early — traffic gets heavy when it's wet.",
    "Quick question: do you want me to send that message now, or wait until tomorrow morning? " +
        "Either way works. I just don't want it landing at the wrong time.",
    "That's done. The reminder is set, the file is saved, and I've added the event to your calendar. " +
        "Anything else before I stand down?",
)

/** ElevenLabs needs at least ~30 s of speech; a minute or more sounds noticeably better. */
const val MIN_SAMPLE_MS = 30_000L
const val GOOD_SAMPLE_MS = 60_000L

@HiltViewModel
class VoiceCloneViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: LcdrApi,
    private val store: SettingsStore,
    private val recorder: SampleRecorder,
    private val speech: PipelineVoice,
    private val broker: UiBroker,
) : ViewModel() {
    val settings = store.settings

    var loading by mutableStateOf(true); private set
    var available by mutableStateOf(false); private set
    var clone by mutableStateOf<VoiceCloneDto?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** Recorded duration per passage index. */
    val durations = mutableStateMapOf<Int, Long>()
    var recordingIndex by mutableStateOf<Int?>(null); private set
    var elapsedMs by mutableStateOf(0L); private set
    var consent by mutableStateOf(false)
    var name by mutableStateOf("My voice")
    /** True while re-recording to replace an existing clone. */
    var rerecording by mutableStateOf(false)

    private var ticker: Job? = null

    val totalMs get() = durations.values.sum()

    init { refresh() }

    fun refresh() = viewModelScope.launch {
        loading = true
        runCatching { api.voiceClone() }
            .onSuccess { available = it.available; clone = it.clone; error = null }
            .onFailure { error = it.userMessage() }
        loading = false
    }

    fun toggleRecording(index: Int) = viewModelScope.launch {
        if (recordingIndex != null) {
            stopRecording()
            return@launch
        }
        val mic = Manifest.permission.RECORD_AUDIO
        if (ContextCompat.checkSelfPermission(context, mic) != PackageManager.PERMISSION_GRANTED) {
            broker.requestPermissions(listOf(mic), PermissionRationale.explain(listOf(mic)))
            if (ContextCompat.checkSelfPermission(context, mic) != PackageManager.PERMISSION_GRANTED) {
                error = "Microphone permission is needed to record your voice."
                return@launch
            }
        }
        error = null
        runCatching { recorder.start(index) }.onFailure { error = "Couldn't start recording: ${it.message}"; return@launch }
        recordingIndex = index
        elapsedMs = 0
        ticker = viewModelScope.launch {
            while (true) { delay(200); elapsedMs += 200 }
        }
    }

    private fun stopRecording() {
        ticker?.cancel()
        val index = recordingIndex ?: return
        recordingIndex = null
        val duration = recorder.stop()
        if (duration != null && duration > 2_000) durations[index] = duration
        else { durations.remove(index); error = "That take was too short — try again." }
    }

    fun play(index: Int) = viewModelScope.launch {
        runCatching { speech.playFile(recorder.fileFor(index)) }
    }

    fun upload() = viewModelScope.launch {
        if (busy || totalMs < MIN_SAMPLE_MS || !consent) return@launch
        busy = true
        error = null
        try {
            val parts = durations.keys.sorted().map { i ->
                val file = recorder.fileFor(i)
                MultipartBody.Part.createFormData("samples", file.name, file.asRequestBody("audio/mp4".toMediaType()))
            }
            val text = "text/plain".toMediaType()
            clone = api.createVoiceClone(parts, name.ifBlank { "My voice" }.toRequestBody(text), "true".toRequestBody(text)).clone
            // Recordings have done their job; don't keep voice samples on the device.
            recorder.clear()
            durations.clear()
            consent = false
            rerecording = false
            store.update { it.copy(speakInMyVoice = true) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = e.userMessage()
        } finally {
            busy = false
        }
    }

    fun test() = viewModelScope.launch {
        busy = true
        runCatching { speech.speak("LCDR here. This is how I'll sound from now on.", inMyVoice = true) }
            .onFailure { error = it.userMessage() }
        busy = false
    }

    fun setSpeakInMyVoice(on: Boolean) = store.update { it.copy(speakInMyVoice = on) }

    fun delete() = viewModelScope.launch {
        busy = true
        runCatching { api.deleteVoiceClone() }
            .onSuccess { clone = null; store.update { it.copy(speakInMyVoice = false) } }
            .onFailure { error = it.userMessage() }
        busy = false
    }

    override fun onCleared() {
        ticker?.cancel()
        recorder.stop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceCloneScreen(onBack: () -> Unit, vm: VoiceCloneViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("My voice") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val clone = vm.clone
            when {
                vm.loading -> CircularProgressIndicator()
                !vm.available -> Text(
                    "Voice cloning isn't set up on the backend yet. Add an ElevenLabs API key " +
                        "(ELEVENLABS_API_KEY) to the backend's environment on Render, then come back.",
                )
                clone != null && !vm.rerecording -> CloneReady(vm, clone, s.speakInMyVoice)
                else -> Recorder(vm)
            }
        }
    }
}

@Composable
private fun CloneReady(vm: VoiceCloneViewModel, clone: VoiceCloneDto, speakInMyVoice: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        ListItem(
            leadingContent = { Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) },
            headlineContent = { Text(clone.name) },
            supportingContent = { Text("Voice clone ready") },
        )
    }
    ListItem(
        headlineContent = { Text("Speak replies in my voice") },
        supportingContent = {
            Text("Used in On-device and Pipeline voice modes. Realtime mode uses OpenAI's live voice and can't use a clone.")
        },
        trailingContent = { Switch(checked = speakInMyVoice, onCheckedChange = vm::setSpeakInMyVoice) },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.test() }, enabled = !vm.busy) { Text("Test it") }
        OutlinedButton(onClick = { vm.rerecording = true }, enabled = !vm.busy) { Text("Re-record") }
        OutlinedButton(onClick = { vm.delete() }, enabled = !vm.busy) { Text("Delete") }
    }
    if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun Recorder(vm: VoiceCloneViewModel) {
    Text(
        "Read each passage aloud in your normal speaking voice, somewhere quiet. " +
            "At least 30 seconds in total is required; a minute or more sounds much better.",
        style = MaterialTheme.typography.bodyMedium,
    )
    CLONE_PASSAGES.forEachIndexed { i, passage ->
        val recording = vm.recordingIndex == i
        val recorded = vm.durations[i]
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Passage ${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(passage, style = MaterialTheme.typography.bodyLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.toggleRecording(i) },
                        enabled = !vm.busy && (vm.recordingIndex == null || recording),
                    ) {
                        Icon(if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord, null,
                            tint = if (recording) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                        Text(when { recording -> " Stop"; recorded != null -> " Re-record"; else -> " Record" })
                    }
                    if (recorded != null && !recording) {
                        IconButton(onClick = { vm.play(i) }) { Icon(Icons.Default.PlayArrow, "Play") }
                    }
                    Text(
                        when {
                            recording -> "%.1fs".format(vm.elapsedMs / 1000f)
                            recorded != null -> "%.1fs".format(recorded / 1000f)
                            else -> ""
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }

    val total = vm.totalMs
    LinearProgressIndicator(
        progress = { (total.toFloat() / GOOD_SAMPLE_MS).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        "%.0fs recorded".format(total / 1000f) + when {
            total < MIN_SAMPLE_MS -> " — need at least 30s"
            total < GOOD_SAMPLE_MS -> " — enough; a minute is better"
            else -> " — great"
        },
        style = MaterialTheme.typography.bodySmall,
    )

    OutlinedTextField(vm.name, { vm.name = it.take(100) }, label = { Text("Voice name") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = vm.consent, onCheckedChange = { vm.consent = it })
        Text("This is my own voice, and I consent to it being cloned with ElevenLabs.", style = MaterialTheme.typography.bodySmall)
    }
    Button(
        onClick = { vm.upload() },
        enabled = !vm.busy && vm.recordingIndex == null && vm.consent && total >= MIN_SAMPLE_MS,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (vm.busy) "Creating your voice…" else "Create my voice") }
    if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (vm.clone != null) OutlinedButton(onClick = { vm.rerecording = false }) { Text("Keep my current voice") }
}
