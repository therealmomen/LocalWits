package com.localmind.app.assist

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.localmind.app.Incoming
import com.localmind.app.MainActivity
import com.localmind.app.privacy.AppLock
import com.localmind.app.ui.assist.AssistSheet
import com.localmind.app.ui.assist.AssistViewModel
import com.localmind.app.ui.privacy.LockScreen
import com.localmind.app.ui.settings.SettingsViewModel
import com.localmind.app.ui.theme.LocalMindTheme
import com.localmind.data.settings.SettingsRepository
import com.localmind.data.settings.ThemeMode
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A small window over the app that the user is in, for one question or task. */
@AndroidEntryPoint
class AssistActivity : ComponentActivity() {
    private val settings: SettingsViewModel by viewModels()
    private val assist: AssistViewModel by viewModels()

    @Inject lateinit var appLock: AppLock
    @Inject lateinit var repository: SettingsRepository

    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) assist.listen() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        lifecycleScope.launch { if (repository.options.first().privacy.hideScreen) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        if (savedInstanceState == null) begin(intent)
        setContent {
            val locked by appLock.locked.collectAsState()
            val appearance by settings.appearance.collectAsStateWithLifecycle()
            appearance?.let {
                val dark = when (it.themeMode) {
                    ThemeMode.SYSTEM -> isSystemInDarkTheme()
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }
                LocalMindTheme(dark = dark, amoled = it.amoled, dynamicColor = it.dynamicColor) {
                    when (locked) {
                        null -> Unit
                        true -> LockScreen(appLock::open)
                        false -> AssistSheet(assist, onListen = ::listen, onOpenApp = ::openApp, onClose = ::finish)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        begin(intent)
    }

    /** Only after the lock is open, or else anybody could use the assistant. */
    private fun begin(intent: Intent) {
        val action = intent.action
        val routine = intent.getStringExtra(ROUTINE)
        lifecycleScope.launch {
            appLock.locked.first { it == false }
            when (action) {
                RUN -> routine?.let(assist::run)
                LISTEN -> listen()
            }
        }
    }

    private fun listen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) assist.listen() else microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun openApp(chat: Long?) {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                if (chat != null) setAction(Incoming.OPEN_CHAT).putExtra(Incoming.CHAT_ID, chat)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        finish()
    }

    override fun onStart() {
        super.onStart()
        appLock.enter()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            assist.leave()
            appLock.leave()
        }
        super.onStop()
    }

    companion object {
        const val LISTEN = "com.localmind.app.ASSIST"
        const val RUN = "com.localmind.app.RUN_ROUTINE"
        const val ROUTINE = "routine"

        fun intent(context: Context, action: String, routine: String? = null): Intent =
            Intent(context, AssistActivity::class.java).setAction(action).apply { routine?.let { putExtra(ROUTINE, it) } }
    }
}
