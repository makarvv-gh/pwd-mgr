package com.example.myklyuchik2.data.encryption

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myklyuchik2.data.model.PasswordEntry
import com.example.myklyuchik2.data.storage.SecureStorage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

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
}
