package com.example.myklyuchik2.session

enum class UnlockMethod { MASTER_PASSWORD, CONVENIENCE }

enum class LockReason { MANUAL, PROCESS_START, BACKGROUND_TIMEOUT, INVALIDATED }

sealed interface VaultState {

	data object Locked : VaultState

	/**
	 * Deliberately not a data class: generated equals/hashCode/toString would
	 * expose the key. States are therefore compared by identity, which also means
	 * every unlock is a distinct emission (a repeated [Locked] is conflated).
	 */
	class Unlocked(
		val key: SecretKeyHolder,
		val method: UnlockMethod,
		val unlockedAtElapsed: Long
	) : VaultState {
		override fun toString(): String = "Unlocked(method=$method)"
	}
}
