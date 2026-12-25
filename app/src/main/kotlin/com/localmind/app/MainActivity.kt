package com.localmind.app

import com.localmind.app.ui.privacy.Keyboard
import com.localmind.app.ui.privacy.LockScreen
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import android.os.Build
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import com.localmind.engine.Smoothness
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import com.localmind.data.settings.SettingsRepository
import com.localmind.app.privacy.OldChats
import com.localmind.app.privacy.AppLock
import com.localmind.app.chat.ReplyNotes
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.ui.LocalMindApp
import com.localmind.app.ui.settings.SettingsViewModel
import com.localmind.app.ui.theme.LocalMindTheme
import com.localmind.data.settings.ThemeMode
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val settings: SettingsViewModel by viewModels()

    @Inject lateinit var incoming: Incoming
    @Inject lateinit var appLock: AppLock
    @Inject lateinit var oldChats: OldChats
    @Inject lateinit var repository: SettingsRepository

    /** Whether the window is as the privacy settings want it. Nothing is shown before. */
    private var prepared = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming.receive(intent)
    }

    override fun onStart() {
        super.onStart()
        appLock.enter()
        lifecycleScope.launch { oldChats.delete() }
        ReplyNotes.clear(this)
        incoming.onScreen.value = true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        lookAtScreen()
    }

    override fun onPause() {
        super.onPause()
        Smoothness.alone(false)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        Smoothness.touched()
        return super.dispatchTouchEvent(event)
    }

    /** Dialogs, menus and the bar with notifications take the focus away; the keyboard does not. */
    private fun lookAtScreen() {
        val keyboard = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        Smoothness.alone(hasWindowFocus() && !keyboard)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        appLock.leaving()
    }

    @Suppress("OVERRIDE_DEPRECATION") // there is no other sign that a question for a permission is over
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        appLock.stay()
    }

    override fun onResume() {
        super.onResume()
        appLock.enter() // it may have been away without a stop
        // After a pause without another window, as when it is opened while it is open, nothing else tells that it is in front again.
        lookAtScreen()
    }

    override fun onStop() {
        incoming.onScreen.value = false
        if (!isChangingConfigurations) appLock.leave() // not when the phone is turned
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The splash screen stays until the theme is known, so the app never flashes the wrong one.
        installSplashScreen().setKeepOnScreenCondition { settings.appearance.value == null || appLock.locked.value == null || !prepared }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.decorView.viewTreeObserver.addOnGlobalLayoutListener(::lookAtScreen)
        // After a rotation the intent is an old one.
        if (savedInstanceState == null) incoming.receive(intent)

        lifecycleScope.launch {
            repository.options.map { it.privacy }.distinctUntilChanged().collect {
                window.setFlags(if (it.hideScreen) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
                // Or else the list of recent apps would show what is behind the lock.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!it.hideScreen && !it.appLock)
                prepared = true
            }
        }

        setContent {
            val locked by appLock.locked.collectAsState()
            val quiet by remember { repository.options.map { it.privacy.quietKeyboard } }.collectAsState(false)
            val appearance by settings.appearance.collectAsStateWithLifecycle()
            appearance?.let {
                val dark = when (it.themeMode) {
                    ThemeMode.SYSTEM -> isSystemInDarkTheme()
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }
                LaunchedEffect(dark) {
                    val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                }
                LocalMindTheme(dark = dark, amoled = it.amoled, dynamicColor = it.dynamicColor) {
                    // Dialogs have windows of their own, so the app must really be gone while it is locked. Its place is kept.
                    val kept = rememberSaveableStateHolder()
                    when (locked) {
                        null -> Unit
                        true -> LockScreen(appLock::open)
                        false -> kept.SaveableStateProvider("app") { Keyboard(quiet) { LocalMindApp(incoming) } }
                    }
                }
            }
        }
    }
}
