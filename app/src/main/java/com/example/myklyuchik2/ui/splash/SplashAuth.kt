package com.example.myklyuchik2.ui.splash

import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.storage.SecureStorage
import java.io.File

/**
 * Outcome of the splash derive-and-verify gate (Step 3b-3).
 *
 * [Success] and [NoVault] both lead to the Main screen. [WrongPassword] keeps the user on the
 * splash screen. [VaultUnopenable] must route to the blocking recovery screen, never to a bare
 * "wrong password" error.
 */
sealed interface SplashResult {
	data object Success : SplashResult
	data object WrongPassword : SplashResult
	data object VaultUnopenable : SplashResult
	data object NoVault : SplashResult
}

/**
 * Splash result carrying the verified key (session policy commit 3).
 *
 * [Unlocked] is deliberately a PLAIN class: a data class would generate equals/hashCode/toString
 * over the key bytes. Ownership TRANSFERS to the caller: the key must be adopted by
 * MainViewModel.unlockWithKey or zeroized — never both, never neither.
 */
sealed interface SplashOutcome {
	data object WrongPassword : SplashOutcome
	data object VaultUnopenable : SplashOutcome
	data object NoVault : SplashOutcome

	class Unlocked(val key: ByteArray) : SplashOutcome {
		override fun toString(): String = "Unlocked(keyRedacted)"
	}
}

/**
 * Pure decision table for the splash gate. No Android types, no I/O: JVM-testable.
 *
 * Row order is deliberate and must not be reordered:
 * 1. stored password unavailable -> VaultUnopenable.
 * 2. blank typed password, or a constant-time mismatch -> WrongPassword.
 * 3. password matches but no vault file exists -> NoVault (empty Main, never Blocked).
 * 4. password matches and the vault probe opens the file -> Success.
 * 5. password matches but the probe fails for ANY reason -> VaultUnopenable.
 *
 * The probe is invoked only in rows 4-5, exactly once.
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
 * Wrapper that leaves [classifySplash] untouched while carrying the verified key out of row 4.
 * The probe returns the derived key on success, or null on any failure (zeroized there).
 */
internal fun classifySplashOutcome(
	typed: String,
	stored: String?,
	vaultExists: Boolean,
	probeVault: () -> ByteArray?
): SplashOutcome {
	var captured: ByteArray? = null
	val result = classifySplash(typed, stored, vaultExists) {
		val k = probeVault()
		if (k == null) false else { captured = k; true }
	}
	val key = captured
	if (result == SplashResult.Success && key != null) {
		return SplashOutcome.Unlocked(key)
	}
	// No other outcome may leave a live key behind.
	key?.fill(0)
	return when (result) {
		SplashResult.NoVault -> SplashOutcome.NoVault
		SplashResult.WrongPassword -> SplashOutcome.WrongPassword
		else -> SplashOutcome.VaultUnopenable
	}
}

/**
 * Derive-and-verify gate. BLOCKING: the caller must already be on Dispatchers.IO.
 * On success the returned [SplashOutcome.Unlocked] owns a live key that the caller MUST adopt
 * or zeroize. This function never writes the vault, the tracker or UiState.
 */
fun deriveAndVerify(typed: String, stored: String?, vaultPath: String): SplashOutcome {
	val vaultExists = File(vaultPath).exists()
	return classifySplashOutcome(typed, stored, vaultExists) { probeVault(typed, vaultPath) }
}

/**
 * Derives from the TYPED password and verifies by opening the vault. On success the array is
 * handed to the caller and NOT zeroized here; on any failure it is zeroized here and null returned.
 */
private fun probeVault(typed: String, vaultPath: String): ByteArray? {
	var key: ByteArray? = null
	var handedOver = false
	return try {
		val fields = SecureStorage.readContainer(vaultPath)
		val container = CryptoService.EncryptedContainer(fields.salt, fields.encrypted_data)
		val derived = CryptoService.deriveKeyForContainer(container, typed)
		key = derived
		SecureStorage.loadEncryptedWithKey(vaultPath, derived)
		handedOver = true
		derived
	} catch (e: Exception) {
		null
	} finally {
		if (!handedOver) key?.fill(0)
	}
}

/**
 * Verifier-based splash decision (master-password verifier path). The caller guarantees a record
 * exists. Row order is deliberate: a blank submit costs nothing, and a check mismatch is rejected
 * before any vault I/O, so a wrong password can never masquerade as an unopenable vault.
 * The probe runs at most once, and only when the check matched and a vault exists.
 */
internal fun classifyVerifierSplash(
	typedIsBlank: Boolean,
	checkMatches: Boolean,
	vaultExists: Boolean,
	probeWithKey: () -> Boolean
): SplashResult {
	if (typedIsBlank) return SplashResult.WrongPassword
	if (!checkMatches) return SplashResult.WrongPassword
	if (!vaultExists) return SplashResult.Success
	return if (probeWithKey()) SplashResult.Success else SplashResult.VaultUnopenable
}

/**
 * Ownership wrapper for the verifier path. [deriveAndCheck] performs ONE derivation and returns
 * (matches, liveKeyOrNull); it already zeroizes on mismatch. A matched key is handed out in
 * [SplashOutcome.Unlocked] — including the no-vault case, so the first write has a key — and is
 * zeroized here on any other outcome.
 */
internal fun classifyVerifierOutcome(
	typedIsBlank: Boolean,
	vaultExists: Boolean,
	deriveAndCheck: () -> Pair<Boolean, ByteArray?>,
	probeWithKey: (ByteArray) -> Boolean
): SplashOutcome {
	if (typedIsBlank) return SplashOutcome.WrongPassword
	val (matches, key) = deriveAndCheck()
	if (!matches || key == null) return SplashOutcome.WrongPassword
	val ok = if (!vaultExists) true else probeWithKey(key)
	if (ok) return SplashOutcome.Unlocked(key)
	key.fill(0)
	return SplashOutcome.VaultUnopenable
}

/**
 * BLOCKING: call on Dispatchers.IO. [deriveAndCheck] is supplied by the caller so this file needs
 * no Android Context. On success the returned Unlocked owns a live key the caller MUST adopt or
 * zeroize.
 */
fun deriveAndVerifyWithVerifier(
	typed: String,
	vaultPath: String,
	deriveAndCheck: () -> Pair<Boolean, ByteArray?>
): SplashOutcome =
	classifyVerifierOutcome(
		typedIsBlank = typed.isBlank(),
		vaultExists = File(vaultPath).exists(),
		deriveAndCheck = deriveAndCheck,
		probeWithKey = { key ->
			try {
				SecureStorage.loadEncryptedWithKey(vaultPath, key)
				true
			} catch (e: Exception) {
				false
			}
		}
	)

/** Constant-time string compare; idiom copied from PasswordRepository (Step 3b-3). */
private fun constantTimeCompare(a: String, b: String): Boolean {
	var result = 0
	for (i in 0 until a.length.coerceAtMost(b.length)) {
		result = result or (a[i].code xor b[i].code)
	}
	return result == 0 && a.length == b.length
}