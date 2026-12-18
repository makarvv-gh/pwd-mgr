package com.example.myklyuchik2.session

import com.example.myklyuchik2.data.storage.VaultBlockReason.OPEN_FAILED
import com.example.myklyuchik2.data.storage.VaultBlockReason.ORPHANED_VAULT
import com.example.myklyuchik2.data.storage.VaultOpenState.Blocked
import com.example.myklyuchik2.data.storage.VaultOpenState.NotOpened
import com.example.myklyuchik2.data.storage.VaultOpenState.Opened
import org.junit.Assert.assertEquals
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

	// ==================== nextOpenState: Blocked precedence (session policy v1) ====================

	@Test
	fun blockedIsStickyAgainstNotOpened() {
		assertEquals(
			Blocked(OPEN_FAILED),
			LoadGate.nextOpenState(Blocked(OPEN_FAILED), NotOpened)
		)
	}

	@Test
	fun blockedIsStickyAgainstOpened() {
		assertEquals(
			Blocked(ORPHANED_VAULT),
			LoadGate.nextOpenState(Blocked(ORPHANED_VAULT), Opened)
		)
	}

	@Test
	fun blockedMayBeReplacedByBlocked() {
		assertEquals(
			Blocked(ORPHANED_VAULT),
			LoadGate.nextOpenState(Blocked(OPEN_FAILED), Blocked(ORPHANED_VAULT))
		)
	}

	@Test
	fun notOpenedMayBecomeOpened() {
		assertEquals(Opened, LoadGate.nextOpenState(NotOpened, Opened))
	}

	@Test
	fun openedMayBecomeNotOpened() {
		assertEquals(NotOpened, LoadGate.nextOpenState(Opened, NotOpened))
	}
}
