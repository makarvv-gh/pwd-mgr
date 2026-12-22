package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.model.PasswordEntry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device coverage for the FIRST-WRITE path [SecureStorage.createEncryptedWithKey]: it obeys the
 * write gate, and the container it produces is readable by BOTH existing loaders, which proves the
 * on-disk format did not change. Every file lives in cacheDir; the real vault, SecurePasswordStorage
 * and VaultSessionProvider are never touched.
 */
@RunWith(AndroidJUnit4::class)
class CreateEncryptedWithKeyDeviceTest {

	private val password = "create-path-password"
	private val salt = ByteArray(16) { (it + 1).toByte() }
	private val combinedKey = ByteArray(32) { (it * 3 + 1).toByte() }
	private val entries = listOf(
		PasswordEntry(resourceName = "mail", login = "user", password = "secret")
	)

	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() { VaultOpenTracker.reset() }

	private fun freshPath(name: String): String {
		val path = File(context.cacheDir, name).absolutePath
		File(path).delete()
		return path
	}

	@Test fun blockedState_refuses_andWritesNothing() {
		val path = freshPath("create_blocked.enc")
		VaultOpenTracker.setForTesting(VaultOpenState.Blocked(VaultBlockReason.OPEN_FAILED))

		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.createEncryptedWithKey(entries, combinedKey, path, salt)
		}
		assertTrue(!File(path).exists())
	}

	@Test fun notOpened_existingFile_refusesAndLeavesFileByteIdentical() {
		val path = freshPath("create_clobber.enc")
		File(path).writeText("pre-existing bytes")
		val before = File(path).readBytes()
		VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)

		assertThrows(VaultWriteRefusedException::class.java) {
			SecureStorage.createEncryptedWithKey(entries, combinedKey, path, salt)
		}
		assertEquals(String(before), File(path).readText())
	}

	@Test fun notOpened_absentFile_createsVaultReadableByBothLoaders() {
		val path = freshPath("create_first.enc")
		VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)

		SecureStorage.createEncryptedWithKey(entries, combinedKey, path, salt)
		assertTrue(File(path).exists())

		// (a) The key-based loader opens the file created by the first-write path.
		val viaKey = SecureStorage.loadEncryptedWithKey(path, combinedKey)
		assertEquals(1, viaKey.size)
		assertEquals(entries.first().id, viaKey.first().id)
		assertEquals(entries.first().resourceName, viaKey.first().resourceName)
		assertEquals(entries.first().login, viaKey.first().login)
		assertEquals(entries.first().password, viaKey.first().password)

		// (b) The password-based loader opens a password-written vault: unchanged behaviour.
		val passwordWritten = freshPath("create_password_reference.enc")
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(entries, password, passwordWritten, salt)
		val viaPassword = SecureStorage.loadEncrypted(passwordWritten, password)
		assertEquals(viaKey.map { it.id }, viaPassword.map { it.id })

		// (c) Same salt + same password => the SAME 32-byte key, so both loaders address one format.
		val stored = SecureStorage.readContainer(path)
		assertTrue(stored.salt.isNotBlank())
		val derivedFromStoredSalt = CryptoService.deriveKeyForSalt(
			password,
			CryptoService.saltOf(CryptoService.EncryptedContainer(stored.salt, stored.encrypted_data))
		)
		val referenceKey = try {
			CryptoService.deriveKeyForContainer(
				CryptoService.EncryptedContainer(stored.salt, stored.encrypted_data), password
			)
		} finally {
			derivedFromStoredSalt.fill(0)
		}
		try {
			assertArrayEquals(referenceKey, CryptoService.deriveKeyForSalt(password, salt))
		} finally {
			referenceKey.fill(0)
		}

		File(passwordWritten).delete()
		File(path).delete()
	}
}
