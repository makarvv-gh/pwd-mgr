package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.encryption.CryptoService
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class VaultKeyWriteDeviceTest {

	private val password = "test-password"
	private val salt = ByteArray(16) { (it + 1).toByte() }
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() { VaultOpenTracker.reset() }

	private fun newVault(name: String): String {
		val path = File(context.cacheDir, name).absolutePath
		File(path).delete()
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(emptyList(), password, path, salt)
		return path
	}

	private fun keyFor(path: String): ByteArray {
		val c = SecureStorage.readContainer(path)
		return CryptoService.deriveKeyForContainer(
			CryptoService.EncryptedContainer(c.salt, c.encrypted_data), password
		)
	}

	@Test fun allowPath_keySaveThenPasswordLoadReturnsSameEntries() {
		val path = newVault("kw_allow.enc")
		val key = keyFor(path)
		SecureStorage.saveEncryptedWithKey(emptyList(), key, path)
		assertEquals(
			SecureStorage.loadEncrypted(path, password),
			SecureStorage.loadEncryptedWithKey(path, key)
		)
	}

	@Test fun saltPreservedExactlyAcrossKeyBasedReSave() {
		val path = newVault("kw_salt.enc")
		val before = SecureStorage.readContainer(path).salt
		SecureStorage.saveEncryptedWithKey(emptyList(), keyFor(path), path)
		val after = SecureStorage.readContainer(path).salt
		assertEquals(before, after)
		assertArrayEquals(
			salt,
			CryptoService.saltOf(CryptoService.EncryptedContainer(after, ""))
		)
	}

	@Test fun blockedRefuses_keySave_throwsAndFileByteIdentical() {
		val path = newVault("kw_blocked.enc")
		val key = keyFor(path)
		val before = File(path).readBytes()
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED))
		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.saveEncryptedWithKey(emptyList(), key, path)
		}
		assertArrayEquals(before, File(path).readBytes())
	}

	@Test fun missingSaltFailsClosedWithoutWriting() {
		val path = File(context.cacheDir, "kw_nosalt.enc").absolutePath
		File(path).delete()
		VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)
		assertThrows(IllegalStateException::class.java) {
			SecureStorage.saveEncryptedWithKey(emptyList(), ByteArray(32), path)
		}
		assertFalse(File(path).exists())
	}
}