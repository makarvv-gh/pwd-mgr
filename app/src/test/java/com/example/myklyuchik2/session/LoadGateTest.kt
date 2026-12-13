package com.example.myklyuchik2.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for [LoadGate] — no Android types, no I/O, no VaultSessionProvider.
 */
class LoadGateTest {

	private fun unlocked() = VaultState.Unlocked(
		SecretKeyHolder(ByteArray(32)),
		UnlockMethod.MASTER_PASSWORD,
		0L
	)

	@Test
	fun allowedWhenUnlockedRegardlessOfReason() {
		assertTrue(
			LoadGate.mayAttemptLoad(
				unlocked(),
				LockReason.BACKGROUND_TIMEOUT,
				true
			)
		)
	}

	@Test
	fun allowedOnColdStart() {
		assertTrue(
			LoadGate.mayAttemptLoad(
				VaultState.Locked,
				LockReason.PROCESS_START,
				true
			)
		)
	}

	@Test
	fun allowedWhenVaultFileAbsent() {
		assertTrue(
			LoadGate.mayAttemptLoad(
				VaultState.Locked,
				LockReason.BACKGROUND_TIMEOUT,
				false
			)
		)
	}

	@Test
	fun refusedAfterLockWithExistingVault() {
		assertFalse(
			LoadGate.mayAttemptLoad(
				VaultState.Locked,
				LockReason.BACKGROUND_TIMEOUT,
				true
			)
		)
	}

	@Test
	fun refusedAfterManualLockWithExistingVault() {
		assertFalse(
			LoadGate.mayAttemptLoad(
				VaultState.Locked,
				LockReason.MANUAL,
				true
			)
		)
	}

	@Test
	fun refusedAfterInvalidatedLockWithExistingVault() {
		assertFalse(
			LoadGate.mayAttemptLoad(
				VaultState.Locked,
				LockReason.INVALIDATED,
				true
			)
		)
	}
}
