package com.novaprofiles.app.util

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * App lock: a PIN (stored as a salted SHA-256 hash, never the
 * PIN itself) with optional fingerprint unlock through the
 * platform biometric prompt. The lock guards the NovaProfile
 * home screen; it is a privacy screen, not encryption — profile
 * data itself is protected by Android's app sandbox.
 */
object AppLock {

    private const val PREFS = "novaprofile_lock"
    private const val KEY_HASH = "pin_hash"
    private const val KEY_SALT = "pin_salt"
    private const val KEY_BIOMETRIC = "biometric"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_HASH, null) != null

    fun setPin(context: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SALT, Base64.getEncoder().encodeToString(salt))
            .putString(KEY_HASH, hash(salt, pin))
            .apply()
    }

    fun verify(context: Context, pin: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saltB64 = prefs.getString(KEY_SALT, null) ?: return false
        val expected = prefs.getString(KEY_HASH, null) ?: return false
        val salt = Base64.getDecoder().decode(saltB64)
        return MessageDigest.isEqual(
            hash(salt, pin).toByteArray(),
            expected.toByteArray()
        )
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_HASH)
            .remove(KEY_SALT)
            .putBoolean(KEY_BIOMETRIC, false)
            .apply()
    }

    fun biometricEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_BIOMETRIC, false)

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BIOMETRIC, enabled)
            .apply()
    }

    /** True when the device can do a strong biometric unlock. */
    fun biometricAvailable(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            manager?.canAuthenticate(
                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
            ) == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Shows the platform fingerprint prompt. [onSuccess] runs on
     * the main thread. Any error leaves the PIN pad in charge.
     */
    fun promptBiometric(
        activity: android.app.Activity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        try {
            val prompt = android.hardware.biometrics.BiometricPrompt.Builder(activity)
                .setTitle("Unlock NovaProfile")
                .setSubtitle("Use your fingerprint to unlock")
                .setAllowedAuthenticators(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                )
                .setNegativeButton("Use PIN", activity.mainExecutor) { _, _ -> }
                .build()
            prompt.authenticate(
                android.os.CancellationSignal(),
                activity.mainExecutor,
                object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult
                    ) {
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        onError(errString.toString())
                    }
                }
            )
        } catch (e: Exception) {
            onError(e.message ?: "Biometric unavailable")
        }
    }

    private fun hash(salt: ByteArray, pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(pin.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest.digest())
    }
}
