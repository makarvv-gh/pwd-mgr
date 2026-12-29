package com.example.myklyuchik2.ui.splash

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.MasterPasswordVerifier
import com.example.myklyuchik2.data.storage.SecureStorage
import com.example.myklyuchik2.data.storage.VaultOpenTracker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end device coverage for the VERIFIER splash path with real crypto (C6b). The fixture is
 * built exactly the way first-time setup builds it: createAndDerive, then createEncryptedWithKey
 * with record.salt — so the container salt and the verifier salt are unified (the anti-lockout
 * invariant).
 *
 * Hygiene: temp files in cacheDir only; VaultOpenTracker reset before AND after every test;
 * verifier.clear() in each test's finally; ASCII passwords; every returned key zeroized. Never
 * touches filesDir/passwords.enc or VaultSessionProvider.
 */
@RunWith(AndroidJUnit4::class)
class VerifierDeriveDeviceTest {

	private val password = "verifier-derive-pass"
	private val wrongPassword = "verifier-derive-pass-typo"
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val verifier get() = MasterPasswordVerifier.getInstance(context)
	private val entries = listOf(
		PasswordEntry(resourceName = "Example", login = "user", password = "secret")
	)

	@Before fun setUp() { VaultOpenTracker.reset() }
	@After fun tearDown() { VaultOpenTracker.reset() }

	/** Fresh, non-existent path inside cacheDir (never the real vault). */
	private fun freshPath(name: String): String {
		val path = File(context.cacheDir, name).absolutePath
		File(path).delete()
		return path
	}

	@Test fun correctPasswordWithVault_returnsUnlocked_andKeyOpensTheVault() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("verifier_derive_unlocked.enc")
		try {
			SecureStorage.createEncryptedWithKey(entries, key, path, record.salt)

			val outcome = deriveAndVerifyWithVerifier(password, path) {
				verifier.deriveAndCheck(password, record)
			}
			assertTrue(outcome is SplashOutcome.Unlocked)
			val unlocked = outcome as SplashOutcome.Unlocked
			try {
				assertEquals(entries, SecureStorage.loadEncryptedWithKey(path, unlocked.key))
			} finally {
				unlocked.key.fill(0)
			}
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}

	@Test fun wrongPassword_returnsWrongPassword() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("verifier_derive_wrong.enc")
		try {
			SecureStorage.createEncryptedWithKey(entries, key, path, record.salt)

			val outcome = deriveAndVerifyWithVerifier(wrongPassword, path) {
				verifier.deriveAndCheck(wrongPassword, record)
			}
			assertEquals(SplashOutcome.WrongPassword, outcome)
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}

	@Test fun correctPasswordNoVault_returnsUnlockedWithLiveKey() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("verifier_derive_novault.enc")
		try {
			val outcome = deriveAndVerifyWithVerifier(password, path) {
				verifier.deriveAndCheck(password, record)
			}
			assertTrue(outcome is SplashOutcome.Unlocked)
			val unlocked = outcome as SplashOutcome.Unlocked
			try {
				assertEquals(32, unlocked.key.size)
			} finally {
				unlocked.key.fill(0)
			}
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}

	@Test fun corruptVaultWithCorrectPassword_returnsVaultUnopenable() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		val path = freshPath("verifier_derive_corrupt.enc")
		try {
			SecureStorage.createEncryptedWithKey(entries, key, path, record.salt)
			// Corrupt the container: the probe must fail closed, never report Success.
			File(path).writeText("corrupted: not a vault container")

			val outcome = deriveAndVerifyWithVerifier(password, path) {
				verifier.deriveAndCheck(password, record)
			}
			assertEquals(SplashOutcome.VaultUnopenable, outcome)
		} finally {
			key.fill(0)
			File(path).delete()
			verifier.clear()
		}
	}
}