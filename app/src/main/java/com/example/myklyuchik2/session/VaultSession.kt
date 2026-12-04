package com.example.myklyuchik2.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the vault key and the locked/unlocked state for the current process.
 *
 * Intentionally free of CoroutineScope, launch and Dispatchers: every transition
 * is synchronous, so callers read [state].value and tests need no dispatcher.
 *
 * Timeout locking is NOT implemented here — [onBackgrounded] and [onForegrounded]
 * only record when they happened.
 */
class VaultSession(private val clock: Clock) {

	private val _state = MutableStateFlow<VaultState>(VaultState.Locked)
	val state: StateFlow<VaultState> = _state.asStateFlow()

	/**
	 * Why the session is currently locked. Starts as [LockReason.PROCESS_START]
	 * because a fresh process is locked by virtue of having started. Kept out of
	 * [VaultState] so [VaultState.Locked] stays a field-less object.
	 */
	var lastLockReason: LockReason = LockReason.PROCESS_START
		private set

	private var backgroundedAtElapsed: Long? = null
	private var foregroundedAtElapsed: Long? = null

	/**
	 * Unlocks the session. Takes ownership of [key] and closes (zeroizes) any
	 * previous key, so the caller must not reuse the array afterwards.
	 */
	fun onUnlocked(key: ByteArray, method: UnlockMethod) {
		val holder = SecretKeyHolder(key)
		val previous = _state.value
		_state.value = VaultState.Unlocked(holder, method, clock.elapsedRealtime())
		if (previous is VaultState.Unlocked) previous.key.close()
	}

	/** Locks the session. Idempotent; still records [reason] when already locked. */
	fun lock(reason: LockReason) {
		lastLockReason = reason
		val current = _state.value
		_state.value = VaultState.Locked
		if (current is VaultState.Unlocked) current.key.close()
	}

	fun onBackgrounded() {
		backgroundedAtElapsed = clock.elapsedRealtime()
	}

	fun onForegrounded() {
		foregroundedAtElapsed = clock.elapsedRealtime()
	}
}
