package com.example.myklyuchik2.session

import com.example.myklyuchik2.data.storage.VaultOpenState

/**
 * Pure decision gate for vault-open attempts (session policy v1).
 *
 * No Android types and no I/O, so the rule stays JVM-testable.
 *
 * A load may be attempted when any of these holds:
 * - the session is Unlocked: it already holds a verified key;
 * - the lock reason is still PROCESS_START: cold start, nothing has been locked yet;
 * - the vault file is absent: there is nothing to protect (first use, or after a reset).
 *
 * The lock reason alone is never sufficient: VaultSession.onUnlocked does NOT reset
 * lastLockReason, so after the first re-authentication the reason stays stale while the
 * session is Unlocked again.
 */
object LoadGate {

	fun mayAttemptLoad(
		state: VaultState,
		lastLockReason: LockReason,
		vaultFileExists: Boolean
	): Boolean =
		state is VaultState.Unlocked ||
			lastLockReason == LockReason.PROCESS_START ||
			!vaultFileExists

	/**
	 * Blocked is sticky: a Blocked tracker may only be replaced by another Blocked. Returns the
	 * state that should actually be written. The confirmed local reset clears the tracker directly
	 * and deliberately does not go through this rule.
	 */
	fun nextOpenState(current: VaultOpenState, incoming: VaultOpenState): VaultOpenState =
		if (current is VaultOpenState.Blocked && incoming !is VaultOpenState.Blocked) current else incoming
}
