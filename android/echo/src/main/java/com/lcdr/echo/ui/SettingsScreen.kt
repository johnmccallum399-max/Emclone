package com.lcdr.echo.ui

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lcdr.echo.EchoApp
import com.lcdr.echo.data.EchoSettings
import kotlinx.coroutines.launch

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val echo = app as EchoApp
    val settings = echo.prefs.settings

    var voiceResult by mutableStateOf<String?>(null); private set
    var loginResult by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set

    fun update(transform: (EchoSettings) -> EchoSettings) = echo.prefs.update(transform)

    fun testVoice() = viewModelScope.launch {
        busy = true
        voiceResult = runCatching { echo.voice.status() }.fold(
            onSuccess = { s ->
                "Connected. Model: ${s.model}" + (s.voice?.let { ", voice: ${it.name}" } ?: ", no voice yet")
            },
            onFailure = { it.friendly() },
        )
        busy = false
    }

    fun login(username: String, password: String) = viewModelScope.launch {
        busy = true
        loginResult = runCatching { echo.backend.login(username, password) }
            .fold(onSuccess = { "Signed in." }, onFailure = { it.friendly() })
        busy = false
    }

    fun signOut() { echo.backend.signOut(); loginResult = null }
}

@Composable
fun SettingsScreen(modifier: Modifier, vm: SettingsViewModel = viewModel()) {
    val s by vm.settings.collectAsState()
    var username by remember { mutableStateOf(s.username) }
    var password by remember { mutableStateOf("") }

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)

        Text("Voice server (your PC)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text("Shown at the end of install.sh. Use the PC's Tailscale address.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(s.voiceUrl, { v -> vm.update { it.copy(voiceUrl = v) } }, label = { Text("Server URL") },
            placeholder = { Text("http://100.x.y.z:8765") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(s.voiceToken, { v -> vm.update { it.copy(voiceToken = v) } }, label = { Text("Token") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { vm.testVoice() }, enabled = s.voiceConfigured && !vm.busy) { Text("Test connection") }
        vm.voiceResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Brain (your assistant backend)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text("Talk mode gets its words from here, including your long-term memory.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(s.backendUrl, { v -> vm.update { it.copy(backendUrl = v) } }, label = { Text("Backend URL") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        if (s.signedIn) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Signed in as ${s.username}", Modifier.weight(1f))
                OutlinedButton(onClick = vm::signOut) { Text("Sign out") }
            }
        } else {
            OutlinedTextField(username, { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Button(onClick = { vm.login(username, password); password = "" },
                enabled = username.isNotBlank() && password.isNotBlank() && !vm.busy) { Text("Sign in") }
        }
        vm.loginResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("You", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        OutlinedTextField(s.ownerName, { v -> vm.update { it.copy(ownerName = v) } }, label = { Text("Your name") },
            supportingText = { Text("Talk mode speaks as this person.") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}
