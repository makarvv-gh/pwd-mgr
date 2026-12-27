package com.example.myklyuchik2.ui.splash

import com.example.myklyuchik2.data.storage.SecureStorage
import java.io.File

/**
 * Outcome of the splash derive-and-verify gate (Step 3b-3).
 *
 * [Success] leads to the Main screen. [WrongPassword] keeps the user on the
 * splash screen. [VaultUnopenable] must route to the blocking recovery screen, never to a bare
 * "wrong password" error.
 */
sealed interface SplashResult {
	data object Success : SplashResult
	data object WrongPassword : SplashResult
	data object VaultUnopenable : SplashResult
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

	class Unlocked(val key: ByteArray) : SplashOutcome {
		override fun toString(): String = "Unlocked(keyRedacted)"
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