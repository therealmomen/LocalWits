package com.localmind.app.ui.privacy

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import com.localmind.app.R

internal fun hasScreenLock(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

/** Has Android ask for a fingerprint, a face or the lock of the phone. [onError] gets null when the user went away. */
internal fun authenticate(context: Context, title: String, onError: (String?) -> Unit = {}, onSuccess: () -> Unit) {
    BiometricPrompt.Builder(context).setTitle(title).setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL).build().authenticate(
        CancellationSignal(), context.mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()

            override fun onAuthenticationError(code: Int, message: CharSequence?) =
                onError(message?.toString()?.takeIf { code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED })
        },
    )
}

/** Stands in place of the app while it is locked. */
@Composable
fun LockScreen(onOpen: () -> Unit) {
    val context = LocalContext.current
    val title = stringResource(R.string.app_name)
    var error by remember { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf(false) }

    fun ask() {
        error = null
        // Only someone who knew the lock of the phone can have taken it away. Without this, nobody could open the app again.
        if (hasScreenLock(context)) authenticate(context, title, { error = it }, onOpen) else onOpen()
    }
    // Once each time the user comes, and not again when they have refused.
    LifecycleStartEffect(Unit) {
        asked = false
        onStopOrDispose { }
    }
    LifecycleResumeEffect(Unit) {
        if (!asked) {
            asked = true
            ask()
        }
        onPauseOrDispose { }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.locked_title), style = MaterialTheme.typography.headlineSmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
            Button(onClick = ::ask) { Text(stringResource(R.string.unlock)) }
        }
    }
}

/** Tells the keyboard not to learn while [quiet], in all text fields of [content]. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Keyboard(quiet: Boolean, content: @Composable () -> Unit) {
    val now by rememberUpdatedState(quiet)
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(
                PlatformTextInputMethodRequest { info ->
                    request.createInputConnection(info).also { if (now) info.imeOptions = info.imeOptions or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING }
                },
            )
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}
