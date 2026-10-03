package eu.threedns.meshup.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * Fragt mit dem System-Dialog nach Fingerabdruck, Gesicht oder Displaysperre (PIN, Muster, Passwort).
 * Ohne androidx.biometric: Der Dialog des Systems reicht für eine App-Sperre, Kryptografie hängt nicht daran.
 */
object LockPrompt {
    fun deviceSecure(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /**
     * Zeigt den Dialog. [onResult]: true = ausgewiesen; sonst die Fehlermeldung des Systems (null, wenn
     * man nur abgebrochen hat).
     */
    fun show(activity: Activity, lock: AppLock, title: String, onResult: (Boolean, CharSequence?) -> Unit) {
        if (lock.authenticating) return
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setConfirmationRequired(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        lock.onPromptStarted()
        val started = runCatching {
            builder.build().authenticate(
                CancellationSignal(),
                activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        lock.onPromptFinished(true)
                        onResult(true, null)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        lock.onPromptFinished(false)
                        val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                            errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        onResult(false, if (cancelled) null else errString)
                    }
                },
            )
        }
        if (started.isFailure) {
            lock.onPromptFinished(false)
            onResult(false, started.exceptionOrNull()?.message)
        }
    }
}
