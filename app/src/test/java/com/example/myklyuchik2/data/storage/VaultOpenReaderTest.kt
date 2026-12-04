package com.example.myklyuchik2.data.storage

import com.example.myklyuchik2.data.model.PasswordEntry
import com.google.gson.JsonParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Spec cases 1 and 6, pure JVM part: [VaultOpenReader] must never let an existing
 * vault's failure degrade into an empty list.
 */
class VaultOpenReaderTest {

	private fun entry(name: String) =
		PasswordEntry(resourceName = name, login = "user", password = "secret")

	@Test
	fun `an opened vault returns exactly the decrypted entries`() {
		val expected = listOf(entry("mail"), entry("bank"))

		val actual = VaultOpenReader.openExisting { expected }

		assertEquals(expected, actual)
	}

	@Test
	fun `a genuinely empty vault is an empty list, not a failure`() {
		val actual = VaultOpenReader.openExisting { emptyList() }

		assertTrue(actual.isEmpty())
	}

	@Test
	fun `an already wrapped failure is rethrown as the same instance`() {
		val original = VaultOpenException()

		val thrown = vaultOpenFailureOf { VaultOpenReader.openExisting { throw original } }

		assertSame(original, thrown)
	}

	@Test
	fun `an io failure becomes a vault open exception`() {
		vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw IOException("disk error") }
		}
	}

	@Test
	fun `a security failure becomes a vault open exception`() {
		vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw SecurityException("permission denied") }
		}
	}

	@Test
	fun `a malformed container becomes a vault open exception`() {
		vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw JsonParseException("bad json") }
		}
	}

	@Test
	fun `a crypto failure becomes a vault open exception`() {
		vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw GeneralSecurityException("bad tag") }
		}
	}

	@Test
	fun `an argument failure becomes a vault open exception`() {
		vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw IllegalArgumentException("bad base64") }
		}
	}

	@Test
	fun `an unexpected runtime failure still becomes a vault open exception`() {
		vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw NullPointerException() }
		}
	}

	@Test
	fun `the failure message never leaks the underlying detail`() {
		val thrown = vaultOpenFailureOf {
			VaultOpenReader.openExisting { throw IOException("C:/secret/passwords.enc") }
		}

		assertEquals("The vault file could not be opened", thrown.message)
	}

	/** Asserts that [block] throws [VaultOpenException] and returns it. */
	private fun vaultOpenFailureOf(block: () -> Unit): VaultOpenException {
		try {
			block()
		} catch (e: VaultOpenException) {
			return e
		}
		throw AssertionError("Expected VaultOpenException, but nothing was thrown")
	}
}
