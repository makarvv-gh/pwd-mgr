package com.example.myklyuchik2.data.storage

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecureStorageWriteGuardTest {
	@get:Rule val tmp = TemporaryFolder()
	private val salt = ByteArray(16) { (it + 1).toByte() }

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() { VaultOpenTracker.reset() }

	private fun existingFile(): String {
		val f = tmp.newFile("vault.enc")
		f.writeText("pre-existing bytes")
		return f.absolutePath
	}

	@Test fun notOpened_existingFile_refuses() {
		val path = existingFile()
		VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		}
	}

	@Test fun blockedOpenFailed_refuses() {
		val path = existingFile()
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED))
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		}
	}

	@Test fun blockedOrphaned_refuses() {
		val path = existingFile()
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.ORPHANED_VAULT))
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		}
	}

	@Test fun refusal_leavesFileByteIdentical() {
		val path = existingFile()
		val before = File(path).readBytes()
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED))
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		}
		assertArrayEquals(before, File(path).readBytes())
	}
}