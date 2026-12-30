package com.example.otaapplication.security

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal enum class BiometricStatus(val explanation: String) {
    Ready("Use a strong fingerprint or face unlock supported by this phone. Your app PIN still works."),
    NotEnrolled("Set up a strong fingerprint or face unlock in Android first."),
    Temporary("Biometric unlock is temporarily unavailable. Use your app PIN."),
    Unsupported("This phone does not currently support strong biometric unlock.")
}

internal fun biometricStatus(context: Context): BiometricStatus =
    when (context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BIOMETRIC_STRONG)) {
        BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.Ready
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NotEnrolled
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricStatus.Temporary
        else -> BiometricStatus.Unsupported
    }

@Composable
internal fun rememberBiometricLifecycleOwner(): Lifecycle =
    checkNotNull(LocalView.current.findViewTreeLifecycleOwner()).lifecycle

@Composable
internal fun rememberBiometricLifecycle(): Pair<Lifecycle, Boolean> {
    val lifecycle = rememberBiometricLifecycleOwner()
    var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return lifecycle to started
}

internal sealed interface BiometricResult {
    data object Verified : BiometricResult
    data object Cancelled : BiometricResult
    data class Unavailable(val message: String) : BiometricResult
}

internal suspend fun authenticateBiometric(context: Context, title: String): BiometricResult =
    suspendCancellableCoroutine { continuation ->
        val cancellation = CancellationSignal()
        val executor = context.mainExecutor
        fun complete(result: BiometricResult) {
            if (continuation.isActive) continuation.resume(result)
        }
        continuation.invokeOnCancellation { cancellation.cancel() }
        try {
            BiometricPrompt.Builder(context)
                .setTitle(title)
                .setAllowedAuthenticators(BIOMETRIC_STRONG)
                .setConfirmationRequired(true)
                .setNegativeButton("Use PIN", executor) { _, _ -> complete(BiometricResult.Cancelled) }
                .build()
                .authenticate(cancellation, executor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        complete(BiometricResult.Verified)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        complete(when (errorCode) {
                            BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
                            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED -> BiometricResult.Cancelled
                            else -> BiometricResult.Unavailable("$errString Use your app PIN.")
                        })
                    }
                })
        } catch (error: SecurityException) {
            Log.w("OtaBiometrics", "Android refused the biometric prompt", error)
            complete(BiometricResult.Unavailable(BiometricStatus.Temporary.explanation))
        }
    }
