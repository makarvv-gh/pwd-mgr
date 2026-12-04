package com.example.myklyuchik2.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Spec cases 4, 5 and 7 (the parts that run without Android APIs).
 *
 * Only the paths that fail BEFORE `CryptoService` decryption are covered here: the
 * decode/decrypt helpers rely on `android.util.Base64`, which is not available in a
 * plain JVM unit test. Real wrong-password and corrupted-ciphertext behaviour is
 * verified manually (see the test script in the report).
 */
class SecureStorageLoadEncryptedTest {

	@get:Rule
	val tempFolder = TemporaryFolder()

	private fun vaultFile(content: String): File =
		tempFolder.newFile("passwords.enc").apply { writeText(content) }

	@Test
	fun `a missing vault file is the legitimate no data case`() {
		val missing = File(tempFolder.root, "absent.enc")

		val entries = SecureStorage.loadEncrypted(missing.absolutePath, "master")

		assertTrue(entries.isEmpty())
	}

	@Test
	fun `reading a missing vault file never creates one`() {
		val missing = File(tempFolder.root, "absent.enc")

		SecureStorage.loadEncrypted(missing.absolutePath, "master")

		assertFalse(missing.exists())
	}

	@Test(expected = VaultOpenException::class)
	fun `a blank existing file fails closed`() {
		val file = vaultFile("   \n\t ")

		SecureStorage.loadEncrypted(file.absolutePath, "master")
	}

	@Test(expected = VaultOpenException::class)
	fun `a malformed container fails closed`() {
		val file = vaultFile("not a vault at all")

		SecureStorage.loadEncrypted(file.absolutePath, "master")
	}

	@Test(expected = VaultOpenException::class)
	fun `a container without a salt fails closed`() {
		val file = vaultFile("""{"salt":"","encrypted_data":"ZmFrZQ=="}""")

		SecureStorage.loadEncrypted(file.absolutePath, "master")
	}

	@Test(expected = VaultOpenException::class)
	fun `a container without ciphertext fails closed`() {
		val file = vaultFile("""{"salt":"ZmFrZXNhbHQ=","encrypted_data":""}""")

		SecureStorage.loadEncrypted(file.absolutePath, "master")
	}

	@Test(expected = VaultOpenException::class)
	fun `a container with null fields fails closed`() {
		val file = vaultFile("{}")

		SecureStorage.loadEncrypted(file.absolutePath, "master")
	}

	@Test
	fun `an unreadable vault is never deleted or rewritten by a read attempt`() {
		val content = """{"salt":"","encrypted_data":""}"""
		val file = vaultFile(content)

		try {
			SecureStorage.loadEncrypted(file.absolutePath, "master")
		} catch (e: VaultOpenException) {
			// expected
		}

		assertTrue(file.exists())
		assertEquals(content, file.readText())
	}
}
