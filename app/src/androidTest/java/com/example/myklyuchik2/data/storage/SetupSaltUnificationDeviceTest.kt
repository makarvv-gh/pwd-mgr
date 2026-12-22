package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.encryption.CryptoService
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device proof of the C2 setup-salt unification: first-time setup creates the verifier record
 * and then writes the vault with THAT record's salt, so the container salt and the verifier salt are
 * the same bytes for the install's lifetime. That equality is the anti-lockout invariant — without
 * it the key derived at unlock time would not be the key that opened the vault written at setup.
 *
 * Every file lives in cacheDir under its own name; the real filesDir/passwords.enc,
 * SecurePasswordStorage and VaultSessionProvider are never touched. The write gate is reset before
 * and after every test.
 */
@RunWith(AndroidJUnit4::class)
class SetupSaltUnificationDeviceTest {

	private val password = "setup-salt-unification"
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val verifier get() = MasterPasswordVerifier.getInstance(context)

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() { VaultOpenTracker.reset() }

	/** Fresh, non-existent path inside cacheDir (never the real vault). */
	private fun freshPath(name: String): String {
		val path = File(context.cacheDir, name).absolutePath
		File(path).delete()
		return path
	}

	@Test fun createAndDerive_thenCreateWithRecordSalt_containerSaltEqualsRecordSalt() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("setup_salt_unify_create.enc")
		try {
			VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)
			SecureStorage.createEncryptedWithKey(emptyList(), key, path, record.salt)
			assertTrue(File(path).exists())

			val c = SecureStorage.readContainer(path)
			val containerSalt = CryptoService.saltOf(
				CryptoService.EncryptedContainer(c.salt, c.encrypted_data)
			)
			// THE anti-lockout invariant: byte-for-byte identical salts.
			assertArrayEquals(record.salt, containerSalt)
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}

	@Test fun keyLoader_opensTheSetupVault_andReturnsEmptyList() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("setup_salt_unify_keyload.enc")
		try {
			VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)
			SecureStorage.createEncryptedWithKey(emptyList(), key, path, record.salt)

			// The key written at setup opens the vault it wrote: no exception, and it is empty.
			val entries = SecureStorage.loadEncryptedWithKey(path, key)
			assertTrue(entries.isEmpty())
			assertEquals(0, entries.size)
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}

	@Test fun passwordLoader_stillOpensTheSetupVault_andReturnsEmptyList() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("setup_salt_unify_pwload.enc")
		try {
			VaultOpenTracker.setForTesting(VaultOpenState.NotOpened)
			SecureStorage.createEncryptedWithKey(emptyList(), key, path, record.salt)

			// The transitional reversible-password path must still open the key-written vault.
			val entries = SecureStorage.loadEncrypted(path, password)
			assertTrue(entries.isEmpty())
			assertEquals(0, entries.size)
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}
}
