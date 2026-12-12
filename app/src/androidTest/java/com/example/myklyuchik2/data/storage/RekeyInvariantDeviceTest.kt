package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.model.PasswordEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Pins the rekey invariant at the storage/session level with TEMP files only.
 *
 * After a master-password change the vault is re-encrypted under the NEW password while the
 * live session may still hold a key derived from the OLD one. These tests prove (1) a key
 * derived from the new password opens and re-saves the rotated vault, and (2) loadEncryptedWithKey
 * VERIFIES the supplied key: a stale old key is refused, which is exactly the check that lets
 * MainViewModel.rekeyAfterPasswordChange refuse to adopt a bad key instead of leaving it live.
 *
 * Never touches MainViewModel, the real vault, SecurePasswordStorage or VaultSessionProvider.
 */
@RunWith(AndroidJUnit4::class)
class RekeyInvariantDeviceTest {

	private val oldPassword = "old-pass"
	private val newPassword = "new-pass"
	private val salt = ByteArray(16) { (it + 1).toByte() }
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val paths = mutableListOf<String>()

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() {
		VaultOpenTracker.reset()
		paths.forEach { File(it).delete() }
	}

	private fun newPath(name: String): String {
		val path = File(context.cacheDir, name).absolutePath
		File(path).delete()
		paths.add(path)
		return path
	}

	private fun entry() = PasswordEntry(resourceName = "Example", login = "user", password = "secret")

	private fun keyFor(path: String, password: String): ByteArray {
		val c = SecureStorage.readContainer(path)
		return CryptoService.deriveKeyForContainer(
			CryptoService.EncryptedContainer(c.salt, c.encrypted_data), password
		)
	}

	@Test
	fun rekey_newKeyAdopted_nextSaveOpensWithNewPassword() {
		val path = newPath("rekey_rotate.enc")
		val entries = listOf(entry())
		// Fresh write: NotOpened + file absent is allowed by VaultWriteGuard.
		SecureStorage.saveEncryptedWithSalt(entries, oldPassword, path, salt)
		// Simulate changePassword: re-save the same entries under the NEW password, SAME salt.
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(entries, newPassword, path, salt)

		val newKey = keyFor(path, newPassword)
		// The hotfix adopts only a key that verifies against the container.
		assertEquals(entries, SecureStorage.loadEncryptedWithKey(path, newKey))

		// A save through the adopted key must produce a vault the NEW password opens...
		SecureStorage.saveEncryptedWithKey(entries, newKey, path)
		assertEquals(entries, SecureStorage.loadEncrypted(path, newPassword))
		// ...and the OLD password can no longer read it.
		assertThrows(VaultOpenException::class.java) {
			SecureStorage.loadEncrypted(path, oldPassword)
		}
		newKey.fill(0)
	}

	@Test
	fun rekey_oldKeyIsRejectedByVerification() {
		val path = newPath("rekey_stale.enc")
		val entries = listOf(entry())
		SecureStorage.saveEncryptedWithSalt(entries, oldPassword, path, salt)
		val oldKey = keyFor(path, oldPassword)
		// Rotate under the new password with the SAME salt (what changePassword does).
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(entries, newPassword, path, salt)

		// The stale key fails the token HMAC verification: this refusal is what stops the
		// hotfix from adopting an outdated session key.
		assertThrows(VaultOpenException::class.java) {
			SecureStorage.loadEncryptedWithKey(path, oldKey)
		}
		oldKey.fill(0)
	}
}
