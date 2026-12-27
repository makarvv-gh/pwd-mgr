package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class VaultWriteGuardDeviceTest {
	private val salt = ByteArray(16) { (it + 1).toByte() }
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() { VaultOpenTracker.reset() }

	private fun freshPath(name: String) = File(context.cacheDir, name).absolutePath

	@Test fun allowPath_writesFreshVault_thenBlockedRefusesWithSalt() {
		val path = freshPath("guard_allow.enc")
		File(path).delete()
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		assertTrue(File(path).exists())
		val before = File(path).readBytes()
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED))
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		}
		assertArrayEquals(before, File(path).readBytes())
	}

	@Test fun blockedRefuses_saveEncryptedWithKey() {
		val path = freshPath("guard_deleg.enc")
		File(path).delete()
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(emptyList(), "pw", path, salt)
		val before = File(path).readBytes()
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED))
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithKey(emptyList(), ByteArray(32), path)
		}
		assertArrayEquals(before, File(path).readBytes())
	}
}