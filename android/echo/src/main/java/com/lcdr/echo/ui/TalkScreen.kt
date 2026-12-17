package com.lcdr.echo.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import com.lcdr.echo.audio.Listener
import com.lcdr.echo.audio.Player
import com.lcdr.echo.data.ChatStreamEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class Line(val mine: Boolean, val text: String)

enum class TalkPhase(val label: String) {
    IDLE("Tap to talk"), LISTENING("Listening…"), THINKING("Thinking…"), VOICING("Generating your voice…"), SPEAKING("Speaking")
}

class TalkViewModel(app: Application) : AndroidViewModel(app) {
    private val echo = app as EchoApp
    private val listener = Listener(app)

    val lines = mutableStateListOf<Line>()
    var phase by mutableStateOf(TalkPhase.IDLE); private set
    var partial by mutableStateOf(""); private set
    var error by mutableStateOf<String?>(null); private set
    private var job: Job? = null

    val busy get() = job?.isActive == true

    fun toggle() = if (busy) stop() else start()

    private fun start() {
        error = null
        job = viewModelScope.launch {
            try {
                phase = TalkPhase.LISTENING
                val heard = listener.listen { partial = it } ?: return@launch
                partial = ""
                lines += Line(mine = true, text = heard)

                phase = TalkPhase.THINKING
                var reply = ""
                echo.backend.reply(heard, echo.prefs.current.ownerName).collect { e ->
                    when (e) {
                        is ChatStreamEvent.Token -> { reply += e.text; partial = reply }
                        is ChatStreamEvent.Done -> reply = e.text.ifBlank { reply }
                        is ChatStreamEvent.Failed -> error = e.message
                        ChatStreamEvent.Other -> Unit
                    }
                }
                partial = ""
                if (reply.isBlank()) return@launch
                lines += Line(mine = false, text = reply)

                phase = TalkPhase.VOICING
                val clip = echo.voice.speak(reply)
                phase = TalkPhase.SPEAKING
                Player.play(clip)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = e.friendly()
            } finally {
                phase = TalkPhase.IDLE
                partial = ""
            }
        }
    }

    fun stop() { job?.cancel() }
}

@Composable
fun TalkScreen(modifier: Modifier, vm: TalkViewModel = viewModel()) {
    val context = LocalContext.current
    val settings by (context.applicationContext as EchoApp).prefs.settings.collectAsState()
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.toggle() }
    val list = rememberLazyListState()
    LaunchedEffect(vm.lines.size) { if (vm.lines.isNotEmpty()) list.animateScrollToItem(vm.lines.lastIndex) }

    Column(modifier.padding(16.dp)) {
        Text("Talk to yourself", style = MaterialTheme.typography.titleLarge)
        val missing = listOfNotNull(
            "voice server".takeIf { !settings.voiceConfigured },
            "backend sign-in".takeIf { !settings.signedIn },
        )
        if (missing.isNotEmpty()) {
            Text("Set up ${missing.joinToString(" and ")} in Settings first.", color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(vm.lines) { line ->
                Text(
                    line.text,
                    style = if (line.mine) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                    color = if (line.mine) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        if (vm.partial.isNotBlank()) Text(vm.partial, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(vm.phase.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Box(Modifier.padding(top = 12.dp)) {
                FilledIconButton(
                    onClick = { if (vm.busy || context.hasMic()) vm.toggle() else mic.launch(Manifest.permission.RECORD_AUDIO) },
                    enabled = missing.isEmpty() || vm.busy,
                    modifier = Modifier.size(72.dp),
                ) {
                    Icon(if (vm.busy) Icons.Default.Stop else Icons.Default.Mic, if (vm.busy) "Stop" else "Talk", Modifier.size(32.dp))
                }
            }
        }
    }
}
