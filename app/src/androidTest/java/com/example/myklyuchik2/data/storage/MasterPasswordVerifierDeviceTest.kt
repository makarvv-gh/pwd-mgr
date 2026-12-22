package com.example.myklyuchik2.data.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device coverage for [MasterPasswordVerifier]: the prefs round-trip, the clear path and the
 * one-derivation check. Uses its own prefs file only — never SecurePasswordStorage or the vault.
 */
@RunWith(AndroidJUnit4::class)
class MasterPasswordVerifierDeviceTest {

	private val password = "device-test-master-password"
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val verifier get() = MasterPasswordVerifier.getInstance(context)

	@Before fun setUp() { verifier.clear() }
	@After fun tearDown() { verifier.clear() }

	@Test fun createAndDerive_persistsRecord_loadReturnsSameSaltAndCheck() {
		assertFalse(verifier.isSet())

		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		try {
			assertTrue(record.salt.isNotEmpty())
			assertTrue(record.check.isNotEmpty())
			assertTrue(verifier.isSet())

			val loaded = verifier.load()
			assertNotNull(loaded)
			assertArrayEquals(record.salt, loaded!!.salt)
			assertArrayEquals(record.check, loaded.check)
		} finally {
			key.fill(0)
		}
	}

	@Test fun clear_removesBothKeys_andIsSetBecomesFalse() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, key) = created!!
		key.fill(0)
		assertTrue(verifier.isSet())

		assertTrue(verifier.clear())

		assertFalse(verifier.isSet())
		assertNull(verifier.load())

		// The record survives in memory only: re-saving it must still round-trip.
		assertTrue(verifier.save(record))
		assertTrue(verifier.isSet())
		val reloaded = verifier.load()
		assertNotNull(reloaded)
		assertArrayEquals(record.salt, reloaded!!.salt)
		assertArrayEquals(record.check, reloaded.check)
	}

	@Test fun deriveAndCheck_trueForRightPassword_falseAndNullKeyForWrongOne() {
		val created = verifier.createAndDerive(password)
		assertNotNull(created)
		val (record, createdKey) = created!!
		createdKey.fill(0)

		val loaded = verifier.load()
		assertNotNull(loaded)

		val match = verifier.deriveAndCheck(password, loaded!!)
		assertTrue(match.first)
		assertNotNull(match.second)
		assertEquals(32, match.second!!.size)
		match.second!!.fill(0)

		val mismatch = verifier.deriveAndCheck("$password-typo", loaded)
		assertFalse(mismatch.first)
		assertNull(mismatch.second)
	}
}
