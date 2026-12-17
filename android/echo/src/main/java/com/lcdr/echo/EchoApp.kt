package com.lcdr.echo

import android.app.Application
import com.lcdr.echo.data.BackendClient
import com.lcdr.echo.data.Prefs
import com.lcdr.echo.data.VoiceServerClient
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Small app: a hand-rolled container instead of a DI framework. */
class EchoApp : Application() {
    lateinit var prefs: Prefs; private set
    lateinit var voice: VoiceServerClient; private set
    lateinit var backend: BackendClient; private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        val http = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            // Synthesis on a laptop CPU and Render cold starts can both be slow.
            .readTimeout(180, TimeUnit.SECONDS)
            .build()
        voice = VoiceServerClient(http, prefs, cacheDir)
        backend = BackendClient(http, prefs)
    }
}
