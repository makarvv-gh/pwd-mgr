package com.example.myklyuchik2.utils

import android.app.KeyguardManager
import android.content.Context
import android.util.Log

/**
 * Reads the OS-level lock screen configuration of the device.
 *
 * A password manager must never become the weakest link in the chain: without a secure
 * lock screen (PIN, pattern or password) the master password would be the only thing
 * standing between an attacker holding the unlocked phone and the vault, so first-time
 * setup is refused in that case (see [com.example.myklyuchik2.ui.splash.SecureLockRequiredScreen]).
 */
object SecureLockChecker {

	private const val TAG = "SecureLockChecker"

	/**
	 * @return true when the device currently has a secure lock screen — PIN, pattern or
	 * password (a Class 3 biometric is always enrolled on top of one of those).
	 * "Swipe" and "None" return false, as does an unavailable [KeyguardManager]:
	 * the check fails closed on purpose.
	 */
	fun isSecureLockEnabled(context: Context): Boolean {
		val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
		if (keyguardManager == null) {
			Log.e(TAG, "KeyguardManager unavailable: treating the device as insecure")
			return false
		}

		// isDeviceSecure() (API 23+) is true for PIN, pattern or password and false for
		// "Swipe"/"None". minSdk is 26, so no version guard is needed.
		val isSecure = keyguardManager.isDeviceSecure
		Log.d(TAG, "Secure lock screen enabled: $isSecure")
		return isSecure
	}
}
