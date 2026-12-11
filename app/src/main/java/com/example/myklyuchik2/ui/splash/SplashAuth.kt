package com.example.myklyuchik2.ui.splash

import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.storage.SecureStorage
import java.io.File

/**
 * Outcome of the splash derive-and-verify gate (Step 3b-3).
 *
 * [Success] and [NoVault] both lead to the Main screen (an existing vault that opened,
 * or a legitimately empty one). [WrongPassword] keeps the user on the splash screen.
 * [VaultUnopenable] must route to the blocking recovery screen, never to a bare
 * "wrong password" error.
 */
sealed interface SplashResult {
	data object Success : SplashResult
	data object WrongPassword : SplashResult
	data object VaultUnopenable : SplashResult
	data object NoVault : SplashResult
}

/**
 * Pure decision table for the splash gate. No Android types, no I/O: JVM-testable.
 *
 * Row order is deliberate and must not be reordered:
 * 1. stored password unavailable -> VaultUnopenable (the recovery screen's confirmed
 *    reset is the only escape hatch; a dead-end "wrong password" would be wrong here).
 * 2. blank typed password, or a constant-time mismatch -> WrongPassword.
 * 3. password matches but no vault file exists -> NoVault (empty Main, never Blocked).
 * 4. password matches and the vault probe opens the file -> Success.
 * 5. password matches but the probe fails for ANY reason -> VaultUnopenable.
 *
 * [probeVault] is invoked only in rows 4-5, exactly once. It must return false on any
 * failure and must never throw into this function.
 */
internal fun classifySplash(
	typed: String,
	stored: String?,
	vaultExists: Boolean,
	probeVault: () -> Boolean
): SplashResult {
	if (stored == null) return SplashResult.VaultUnopenable
	if (typed.isBlank()) return SplashResult.WrongPassword
	if (!constantTimeCompare(typed, stored)) return SplashResult.WrongPassword
	if (!vaultExists) return SplashResult.NoVault
	return if (probeVault()) SplashResult.Success else SplashResult.VaultUnopenable
}

/**
 * Derive-and-verify gate for the splash screen. BLOCKING: the caller must already be on
 * Dispatchers.IO (the two PBKDF2 runs are expensive).
 *
 * Takes [stored] as a parameter (no Context) so tests never touch the real password
 * store. This function only READS the vault file: it never writes the file, never
 * touches VaultOpenTracker or UiState, and never hands the key to the session — key
 * custody and open-state remain exclusively in MainViewModel.loadEntries. The temporary
 * key derived here is zeroized before returning.
 */
fun deriveAndVerify(typed: String, stored: String?, vaultPath: String): SplashResult {
	val vaultExists = File(vaultPath).exists()
	return classifySplash(typed, stored, vaultExists) { probeVault(typed, vaultPath) }
}

/**
 * Attempts to open the vault with a key derived from the TYPED password. Returns false
 * on any failure, silently (no logging of causes). The derived key is zeroized in all
 * cases; the session never owns it.
 */
private fun probeVault(typed: String, vaultPath: String): Boolean {
	var key: ByteArray? = null
	return try {
		val fields = SecureStorage.readContainer(vaultPath)
		val container = CryptoService.EncryptedContainer(fields.salt, fields.encrypted_data)
		val derived = CryptoService.deriveKeyForContainer(container, typed)
		key = derived
		SecureStorage.loadEncryptedWithKey(vaultPath, derived)
		true
	} catch (e: Exception) {
		false
	} finally {
		key?.fill(0)
	}
}

/** Constant-time string compare; idiom copied from PasswordRepository (Step 3b-3). */
private fun constantTimeCompare(a: String, b: String): Boolean {
	var result = 0
	for (i in 0 until a.length.coerceAtMost(b.length)) {
		result = result or (a[i].code xor b[i].code)
	}
	return result == 0 && a.length == b.length
}
