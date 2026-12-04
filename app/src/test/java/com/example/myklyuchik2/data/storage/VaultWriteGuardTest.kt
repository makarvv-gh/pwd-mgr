package com.example.myklyuchik2.data.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec case 6: after a failed open (or with an unopened but existing vault file)
 * every write must be refused; only a successful open or the legitimate
 * "no vault file yet" case may write.
 */
class VaultWriteGuardTest {

	@Test
	fun `writes are allowed after a successful open`() {
		assertTrue(VaultWriteGuard.mayWrite(VaultOpenState.Opened, vaultFileExists = true))
		assertTrue(VaultWriteGuard.mayWrite(VaultOpenState.Opened, vaultFileExists = false))
	}

	@Test
	fun `writes are refused while the vault is blocked because of a failed open`() {
		val state = VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED)

		assertFalse(VaultWriteGuard.mayWrite(state, vaultFileExists = true))
		assertFalse(VaultWriteGuard.mayWrite(state, vaultFileExists = false))
	}

	@Test
	fun `writes are refused while the vault is blocked because of an orphaned file`() {
		val state = VaultOpenState.Blocked(VaultBlockReason.ORPHANED_VAULT)

		assertFalse(VaultWriteGuard.mayWrite(state, vaultFileExists = true))
		assertFalse(VaultWriteGuard.mayWrite(state, vaultFileExists = false))
	}

	@Test
	fun `an existing vault that was never opened refuses writes`() {
		assertFalse(VaultWriteGuard.mayWrite(VaultOpenState.NotOpened, vaultFileExists = true))
	}

	@Test
	fun `a missing vault file still allows the legitimate first entry`() {
		assertTrue(VaultWriteGuard.mayWrite(VaultOpenState.NotOpened, vaultFileExists = false))
	}
}
