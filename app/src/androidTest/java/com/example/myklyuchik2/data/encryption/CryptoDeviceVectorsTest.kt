package com.example.myklyuchik2.data.encryption

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.util.Base64
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.SecureStorage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import com.example.myklyuchik2.data.storage.VaultOpenState
import com.example.myklyuchik2.data.storage.VaultOpenTracker
import org.junit.After
import org.junit.Before

/**
 * Step 2 Phase A: the device half of the frozen baseline.
 *
 * The JVM suite cannot reach `android.util.Base64`, so the token and container goldens are
 * verified here, on a real Android implementation of the provider and of the Base64
 * encoder. These values were captured from the unmodified code and must keep passing
 * after the seam refactor.
 *
 * Mirrors the JVM fixture `CryptoTestVectors`, which lives in `app/src/test` and is not
 * visible from the instrumentation classpath. The golden container itself is a single
 * shared file, `app/src/androidTest/assets/golden_vault.json`.
 */
@RunWith(AndroidJUnit4::class)
class CryptoDeviceVectorsTest {

	private val instrumentation = InstrumentationRegistry.getInstrumentation()

	private val password = "Klyuchik KAT 2026"

	/** Fixed 16-byte salt (bytes 0x00..0x0f), encoded URL_SAFE or NO_WRAP with padding. */
	private val goldenSalt = ByteArray(16) { it.toByte() }
	private val goldenSaltB64 = "AAECAwQFBgcICQoLDA0ODw=="

	/** Token produced by `CryptoService.encryptWithSalt` from [password] and [goldenSalt]. */
	private val goldenTokenB64 =
		"gAAAAABrB0OG66aOYlp2s6eTNYMH3Ejn3V-bINL2GEefHanadc4rS74RDA1bhzPDhaCEnDH3UHdsKrEi8CGG2jKXqpPY8UM1w3k3qyjTAZlLb_gW5shLoEY="
	private val goldenTokenPlaintext = "Klyuchik golden token KAT 2026"

	@Before fun resetTrackerBefore() { VaultOpenTracker.reset() }
	@After  fun resetTrackerAfter()  { VaultOpenTracker.reset() }

	/** Plaintext and the single entry stored inside `golden_vault.json`. */
	private fun expectedEntry() = PasswordEntry(
		id = "6f1d9a54-0f6e-4c11-9b7a-000000000001",
		resourceName = "Example Bank",
		login = "kat-user",
		password = "s3cret-KAT",
		changeDate = "2026-11-25",
		url = "https://bank.example.org",
		email = "kat@example.org",
		authCode = "JBSWY3DPEHPK3PXP",
		notes = "golden fixture",
		tags = listOf("kat", "golden")
	)

	@Test
	fun goldenTokenStillDecryptsToItsRecordedPlaintext() {
		val plaintext = CryptoService.decrypt(
			CryptoService.EncryptedContainer(salt = goldenSaltB64, encryptedData = goldenTokenB64),
			password
		)

		assertEquals(goldenTokenPlaintext, plaintext)
	}

	@Test
	fun wrongMasterPasswordFailsTheContainerHmac() {
		assertThrows(SecurityException::class.java) {
			CryptoService.decrypt(
				CryptoService.EncryptedContainer(salt = goldenSaltB64, encryptedData = goldenTokenB64),
				"wrong master password"
			)
		}
	}

	@Test
	fun androidWrittenGoldenContainerStillOpensThroughSecureStorage() {
		val context = instrumentation.targetContext
		val vaultJson = instrumentation.context.assets.open("golden_vault.json")
			.bufferedReader(Charsets.UTF_8).use { it.readText() }
		val vault = File(context.cacheDir, "golden_vault.enc")
		vault.writeText(vaultJson)

		val entries = SecureStorage.loadEncrypted(vault.absolutePath, password)

		assertEquals(listOf(expectedEntry()), entries)
		assertEquals(
			"the recorded salt field must decode to the fixed 16 bytes",
			goldenSaltB64,
			SecureStorage.readContainer(vault.absolutePath).salt
		)
		assertEquals(
			"opening an existing vault must not rewrite it",
			vaultJson,
			vault.readText()
		)
	}

	@Test
	fun containerLayerStillEncodesTheFixedSaltExactlyAsRecorded() {
		val container = CryptoService.encryptWithSalt("salt encoding probe", password, goldenSalt)

		assertEquals(goldenSaltB64, container.salt)
	}

	/**
	 * Forward-encoding pin for the container boundary.
	 *
	 * The golden-decrypt tests only prove that new code reads old bytes. This one proves the
	 * opposite direction: a container written by the current code must reproduce the golden
	 * fixture's salt field character for character. Both fields go through the single private
	 * encoder in [CryptoService], so pinning the salt string pins the token field's encoding
	 * (`URL_SAFE or NO_WRAP`, no line wrapping) as well.
	 */
	@Test
	fun containerWrittenNowEncodesTheGoldenSaltExactlyLikeTheFixture() {
		val context = instrumentation.targetContext
		val vaultJson = instrumentation.context.assets.open("golden_vault.json")
			.bufferedReader(Charsets.UTF_8).use { it.readText() }

		// The fixture's own salt field is the source of truth, not the hard-coded copy.
		val fixtureCopy = File(context.cacheDir, "golden_vault_pin.enc")
		fixtureCopy.writeText(vaultJson)
		val fixtureSaltField = SecureStorage.readContainer(fixtureCopy.absolutePath).salt
		val fixtureSaltBytes = Base64.decode(fixtureSaltField, Base64.URL_SAFE or Base64.NO_WRAP)

		assertEquals("fixture salt field drift", goldenSaltB64, fixtureSaltField)
		assertArrayEquals("fixture salt bytes drift", goldenSalt, fixtureSaltBytes)

		val written = File(context.cacheDir, "pinned_vault.enc")
		SecureStorage.saveEncryptedWithSalt(
			listOf(expectedEntry()),
			password,
			written.absolutePath,
			fixtureSaltBytes
		)

		assertEquals(
			"a forward write must reproduce the fixture salt field character for character",
			fixtureSaltField,
			SecureStorage.readContainer(written.absolutePath).salt
		)

		val writtenJson = written.readText()
		assertTrue("container must keep the salt key", writtenJson.contains("\"salt\""))
		assertTrue(
			"container must keep the encrypted_data key",
			writtenJson.contains("\"encrypted_data\"")
		)
	}

	/**
	 * Container-JSON round trip through the real storage layer: write, read back the same
	 * entries, then re-save through `saveEncryptedWithKey` (which reads the container salt
	 * internally) and confirm it reuses the salt instead of rotating it (a rotation would
	 * strand the key).
	 */
	@Test
	fun containerJsonRoundTripsThroughSecureStorageAndKeepsItsSalt() {
		VaultOpenTracker.setForTesting(VaultOpenState.Opened)
		val context = instrumentation.targetContext
		val vault = File(context.cacheDir, "round_trip_vault.enc")
		val entries = listOf(expectedEntry())

		SecureStorage.saveEncryptedWithSalt(entries, password, vault.absolutePath, goldenSalt)
		val firstSaltField = SecureStorage.readContainer(vault.absolutePath).salt

		assertEquals("first write must use the frozen salt encoding", goldenSaltB64, firstSaltField)
		assertEquals(
			"the written container must open to the same entries",
			entries,
			SecureStorage.loadEncrypted(vault.absolutePath, password)
		)

		val c = SecureStorage.readContainer(vault.absolutePath)
		val key = CryptoService.deriveKeyForContainer(
			CryptoService.EncryptedContainer(c.salt, c.encrypted_data), password
		)
		SecureStorage.saveEncryptedWithKey(entries, key, vault.absolutePath)
		key.fill(0)

		assertEquals(
			"key re-save must keep the frozen container salt",
			goldenSaltB64,
			SecureStorage.readContainer(vault.absolutePath).salt
		)
		assertEquals(entries, SecureStorage.loadEncrypted(vault.absolutePath, password))
	}

	/**
	 * The two entry points added by the seam must be interchangeable: a container written
	 * through the password path opens through the key path and vice versa, and both encode
	 * the salt identically. This is what keeps a session-key caller and a password caller
	 * writing the same bytes on disk.
	 */
	@Test
	fun passwordAndKeyPathsAreInterchangeable() {
		val key = VaultCrypto.deriveKey(password, goldenSalt)
		val plaintext = "Klyuchik key-path probe 2026"

		val fromPasswordPath = CryptoService.encryptWithSalt(plaintext, password, goldenSalt)
		assertEquals(plaintext, CryptoService.decryptFromContainer(fromPasswordPath, key))

		val fromKeyPath = CryptoService.encryptToContainer(plaintext, key, goldenSalt)
		assertEquals(plaintext, CryptoService.decrypt(fromKeyPath, password))

		assertEquals(
			"both paths must encode the salt identically",
			fromPasswordPath.salt,
			fromKeyPath.salt
		)
	}
}
