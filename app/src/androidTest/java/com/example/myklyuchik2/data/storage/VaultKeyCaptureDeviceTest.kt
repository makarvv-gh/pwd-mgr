package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.encryption.VaultCrypto
import com.example.myklyuchik2.session.LockReason
import com.example.myklyuchik2.session.UnlockMethod
import com.example.myklyuchik2.session.VaultSessionProvider
import com.example.myklyuchik2.session.VaultState
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class VaultKeyCaptureDeviceTest {

	private val password = "test-password"
	private val salt = ByteArray(16) { (it + 1).toByte() }
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before fun setUp() {
		VaultOpenTracker.reset()
		VaultSessionProvider.session.lock(LockReason.PROCESS_START)
	}

	@After fun tearDown() {
		VaultOpenTracker.reset()
		VaultSessionProvider.session.lock(LockReason.PROCESS_START)
	}

	private fun newVault(name: String): String {
		val path = File(context.cacheDir, name).absolutePath
		File(path).delete()
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(emptyList(), password, path, salt)
		return path
	}

	private fun containerOf(path: String): CryptoService.EncryptedContainer {
		val c = SecureStorage.readContainer(path)
		return CryptoService.EncryptedContainer(c.salt, c.encrypted_data)
	}

	@Test fun derivedKeyMatchesVaultCryptoDeriveKey() {
		val path = newVault("kc_derive.enc")
		val key = CryptoService.deriveKeyForContainer(containerOf(path), password)
		assertArrayEquals(VaultCrypto.deriveKey(password, salt), key)
	}

	@Test fun keyPathAndPasswordPathReturnTheSameEntries() {
		val path = newVault("kc_equiv.enc")
		val key = CryptoService.deriveKeyForContainer(containerOf(path), password)
		assertEquals(
			SecureStorage.loadEncrypted(path, password),
			SecureStorage.loadEncryptedWithKey(path, key)
		)
	}

	@Test fun wrongKeyFailsClosed() {
		val path = newVault("kc_wrong.enc")
		val bad = CryptoService.deriveKeyForContainer(containerOf(path), password)
		bad[0] = (bad[0].toInt() xor 0xFF).toByte()
		assertThrows(VaultOpenException::class.java) {
			SecureStorage.loadEncryptedWithKey(path, bad)
		}
	}

	@Test fun missingFileIsEmptyForBothPaths() {
		val path = File(context.cacheDir, "kc_absent.enc").absolutePath
		File(path).delete()
		assertTrue(SecureStorage.loadEncrypted(path, password).isEmpty())
		assertTrue(SecureStorage.loadEncryptedWithKey(path, ByteArray(32)).isEmpty())
	}

	@Test fun capturedKeyInSessionDecryptsTheVault() {
		val path = newVault("kc_session.enc")
		val key = CryptoService.deriveKeyForContainer(containerOf(path), password)
		VaultSessionProvider.session.onUnlocked(key, UnlockMethod.MASTER_PASSWORD)
		val state = VaultSessionProvider.session.state.value
		assertTrue(state is VaultState.Unlocked)
		(state as VaultState.Unlocked).key.withKey { held ->
			assertTrue(SecureStorage.loadEncryptedWithKey(path, held).isEmpty())
		}
	}
}