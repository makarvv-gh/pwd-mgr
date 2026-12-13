package com.example.myklyuchik2.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.encryption.CryptoService
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.VaultOpenException
import com.example.myklyuchik2.data.storage.VaultOpenState
import com.example.myklyuchik2.data.storage.VaultOpenTracker
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device-level pins for the session-key load path (commit 2): a held key opens a temp vault
 * without any password store, and the two failure modes the narrow catch in MainViewModel
 * distinguishes really are distinguishable — a closed holder throws IllegalStateException,
 * while a zeroized key on an existing vault throws VaultOpenException.
 *
 * Session/storage level only: a LOCAL [VaultSession] over temp files in cacheDir. Never
 * VaultSessionProvider, SecurePasswordStorage, MainViewModel or the real filesDir/passwords.enc.
 */
@RunWith(AndroidJUnit4::class)
class SessionKeyLoadDeviceTest {

	private val password = "test-password"
	private val salt = ByteArray(16) { (it + 1).toByte() }
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	/** Settable clock kept local so no global session state is shared between tests. */
	private class LocalFakeClock(var now: Long = 0L) : Clock {
		override fun elapsedRealtime(): Long = now
	}

	private val tempFiles = mutableListOf<File>()

	@Before fun setUp() { VaultOpenTracker.reset() }

	@After fun tearDown() {
		VaultOpenTracker.reset()
		tempFiles.forEach { it.delete() }
		tempFiles.clear()
	}

	private fun newVault(name: String, entries: List<PasswordEntry>): String {
		val file = File(context.cacheDir, name)
		file.delete()
		tempFiles.add(file)
		val path = file.absolutePath
		// "no data yet" start (NotOpened + absent file); the write runs while the tracker is
		// Opened so VaultWriteGuard allows it — same idiom as VaultKeyWriteDeviceTest.
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		SecureStorage.saveEncryptedWithSalt(entries, password, path, salt)
		return path
	}

	private fun containerOf(path: String): CryptoService.EncryptedContainer {
		val c = SecureStorage.readContainer(path)
		return CryptoService.EncryptedContainer(c.salt, c.encrypted_data)
	}

	private fun entry(name: String, login: String, secret: String) =
		PasswordEntry(resourceName = name, login = login, password = secret)

	@Test fun heldKeyOpensVaultWithoutPasswordStore() {
		val originals = listOf(entry("mail", "alice", "s3cret-mail"), entry("shop", "bob", "hunter2"))
		val path = newVault("skl_held.enc", originals)
		val session = VaultSession(LocalFakeClock())
		session.onUnlocked(CryptoService.deriveKeyForContainer(containerOf(path), password), UnlockMethod.MASTER_PASSWORD)
		val state = session.state.value
		assertTrue(state is VaultState.Unlocked)
		val holder = (state as VaultState.Unlocked).key
		val loaded = holder.withKey { k -> SecureStorage.loadEncryptedWithKey(path, k) }
		assertEquals(originals, loaded)
		// The read went through the SAME holder: no re-adopt, no second Unlocked instance.
		assertSame(holder, (session.state.value as VaultState.Unlocked).key)
		assertFalse(holder.isClosed)
	}

	@Test fun closedHolderThrowsIllegalState() {
		val path = newVault("skl_closed.enc", emptyList())
		val session = VaultSession(LocalFakeClock())
		session.onUnlocked(CryptoService.deriveKeyForContainer(containerOf(path), password), UnlockMethod.MASTER_PASSWORD)
		val holder = (session.state.value as VaultState.Unlocked).key
		session.lock(LockReason.BACKGROUND_TIMEOUT)
		assertTrue(holder.isClosed)
		assertThrows(IllegalStateException::class.java) {
			holder.withKey { k -> SecureStorage.loadEncryptedWithKey(path, k) }
		}
	}

	@Test fun zeroizedKeyFailsAsVaultOpenException() {
		val path = newVault("skl_zeroed.enc", listOf(entry("bank", "carol", "pin1234")))
		val key = CryptoService.deriveKeyForContainer(containerOf(path), password)
		key.fill(0)
		// Pins the distinction the narrow IllegalStateException catch relies on: a live holder
		// handed a zeroized key fails as VaultOpenException, NOT as IllegalStateException.
		assertThrows(VaultOpenException::class.java) {
			SecureStorage.loadEncryptedWithKey(path, key)
		}
	}

	@Test fun lockZeroizesTheAdoptedArray() {
		val path = newVault("skl_zero.enc", emptyList())
		val session = VaultSession(LocalFakeClock())
		val key = CryptoService.deriveKeyForContainer(containerOf(path), password)
		session.onUnlocked(key, UnlockMethod.MASTER_PASSWORD)
		session.lock(LockReason.MANUAL)
		assertArrayEquals(ByteArray(key.size), key)
	}
}
