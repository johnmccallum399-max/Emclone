package com.lcdr.echo.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.lcdr.echo.data.EchoHttpException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

fun Context.hasMic() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

fun Throwable.friendly(): String = when (this) {
    is EchoHttpException -> message ?: "Server error $code."
    is ConnectException, is UnknownHostException ->
        "Can't reach the server. Is the PC on, and Tailscale connected on both devices?"
    is SocketTimeoutException -> "The server took too long to answer."
    is IOException -> message ?: "Network error."
    else -> message ?: javaClass.simpleName
}

/** Exported clips are labelled as synthetic, per the voice model's terms. */
fun exportName(): String =
    "echo-synthetic-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".wav"

fun Context.shareWav(file: File) {
    val named = File(file.parentFile, exportName()).also { file.copyTo(it, overwrite = true) }
    val uri = FileProvider.getUriForFile(this, "$packageName.files", named)
    val send = Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, "Share audio").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Saves to Downloads (Android 10+). Returns the visible file name, or null if unsupported. */
fun Context.saveWavToDownloads(file: File): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    val name = exportName()
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
    }
    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
    contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
    return name
}
