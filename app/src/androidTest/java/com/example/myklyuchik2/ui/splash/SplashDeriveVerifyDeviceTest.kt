package com.example.myklyuchik2.ui.splash

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.VaultOpenState
import com.example.myklyuchik2.data.storage.VaultOpenTracker
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device tests for the splash derive-and-verify gate against REAL vault files written by
 * SecureStorage.saveEncryptedWithSalt.
 *
 * Commit 3: deriveAndVerify now returns SplashOutcome, and a success carries a LIVE key that the
 * caller owns — every test that receives one zeroizes it before finishing.
 *
 * This class never calls setForTesting(Opened) and never references VaultSessionProvider. The
 * write guard allows a fresh write under NotOpened because the file is ABSENT, so the tracker
 * stays NotOpened throughout — which is what makes the "tracker unchanged" assertions meaningful.
 */
@RunWith(AndroidJUnit4::class)
class SplashDeriveVerifyDeviceTest {

	private val password = "correct-pass"
	private val otherPassword = "other-pass"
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

	private fun writeVault(path: String, pw: String, entries: List<PasswordEntry>) {
		SecureStorage.saveEncryptedWithSalt(entries, pw, path, salt)
	}

	private fun entry() = PasswordEntry(resourceName = "Example", login = "user", password = "secret")

	@Test fun success_realVault() {
		val path = newPath("sdv_success.enc")
		writeVault(path, password, listOf(entry()))
		val bytesBefore = File(path).readBytes()
		val outcome = deriveAndVerify(password, password, path)
		assertTrue(outcome is SplashOutcome.Unlocked)
		(outcome as SplashOutcome.Unlocked).key.fill(0)
		assertArrayEquals(bytesBefore, File(path).readBytes())
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun wrongPassword() {
		val path = newPath("sdv_wrongpw.enc")
		writeVault(path, password, listOf(entry()))
		val bytesBefore = File(path).readBytes()
		assertEquals(SplashOutcome.WrongPassword, deriveAndVerify(otherPassword, password, path))
		assertArrayEquals(bytesBefore, File(path).readBytes())
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun corruptedToken_hmacFailure() {
		val pathA = newPath("sdv_corrupt_a.enc")
		val pathB = newPath("sdv_corrupt_b.enc")
		writeVault(pathA, password, listOf(entry()))
		writeVault(pathB, otherPassword, listOf(entry()))
		// A WELL-FORMED token made under the wrong key: guaranteed HMAC failure,
		// not a Base64 parse failure. Pure JSON-string swap, no Base64 in test code.
		val a = SecureStorage.readContainer(pathA)
		val b = SecureStorage.readContainer(pathB)
		File(pathA).writeText("{\"salt\":\"${a.salt}\",\"encrypted_data\":\"${b.encrypted_data}\"}")
		val bytesBefore = File(pathA).readBytes()
		assertEquals(SplashOutcome.VaultUnopenable, deriveAndVerify(password, password, pathA))
		assertArrayEquals(bytesBefore, File(pathA).readBytes())
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun malformed_blankFile() {
		val path = newPath("sdv_blank.enc")
		File(path).writeText("")
		assertEquals(SplashOutcome.VaultUnopenable, deriveAndVerify(password, password, path))
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun malformed_brokenJson() {
		val path = newPath("sdv_broken.enc")
		File(path).writeText("not json at all")
		assertEquals(SplashOutcome.VaultUnopenable, deriveAndVerify(password, password, path))
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun malformed_blankFields() {
		val path = newPath("sdv_blankfields.enc")
		File(path).writeText("{\"salt\":\"\",\"encrypted_data\":\"\"}")
		assertEquals(SplashOutcome.VaultUnopenable, deriveAndVerify(password, password, path))
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun absentFile() {
		val path = newPath("sdv_absent.enc")
		assertEquals(SplashOutcome.NoVault, deriveAndVerify(password, password, path))
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun storedNull_withFile() {
		val path = newPath("sdv_nullstored_file.enc")
		writeVault(path, password, listOf(entry()))
		val bytesBefore = File(path).readBytes()
		assertEquals(SplashOutcome.VaultUnopenable, deriveAndVerify(password, null, path))
		assertArrayEquals(bytesBefore, File(path).readBytes())
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun storedNull_noFile() {
		val path = newPath("sdv_nullstored_nofile.enc")
		assertEquals(SplashOutcome.VaultUnopenable, deriveAndVerify(password, null, path))
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun legitimatelyEmptyVault() {
		val path = newPath("sdv_emptyvault.enc")
		writeVault(path, password, emptyList())
		val outcome = deriveAndVerify(password, password, path)
		assertTrue(outcome is SplashOutcome.Unlocked)
		(outcome as SplashOutcome.Unlocked).key.fill(0)
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}

	@Test fun unlockedKeyIsLiveAndOpensVault() {
		val path = newPath("sdv_livekey.enc")
		val originals = listOf(entry())
		writeVault(path, password, originals)
		val outcome = deriveAndVerify(password, password, path)
		assertTrue(outcome is SplashOutcome.Unlocked)
		val key = (outcome as SplashOutcome.Unlocked).key
		assertFalse(key.all { it == 0.toByte() })
		assertEquals(originals, SecureStorage.loadEncryptedWithKey(path, key))
		key.fill(0)
		assertEquals(VaultOpenState.NotOpened, VaultOpenTracker.state)
	}
}