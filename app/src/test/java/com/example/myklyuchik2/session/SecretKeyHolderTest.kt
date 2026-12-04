package com.example.myklyuchik2.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SecretKeyHolderTest {

	private fun key() = byteArrayOf(1, 2, 3, 0x7F, -1)

	@Test
	fun withKey_exposesTheOwnedArray() {
		val holder = SecretKeyHolder(key())

		assertFalse(holder.isClosed)
		assertArrayEquals(key(), holder.withKey { it.copyOf() })
	}

	@Test
	fun close_zeroizesTheOwnedArray() {
		val key = key()

		SecretKeyHolder(key).close()

		assertArrayEquals(ByteArray(key.size), key)
	}

	@Test
	fun close_isIdempotent() {
		val holder = SecretKeyHolder(key())

		holder.close()
		holder.close()

		assertTrue(holder.isClosed)
	}

	@Test
	fun withKey_afterClose_throwsIllegalState() {
		val holder = SecretKeyHolder(key())
		holder.close()

		try {
			holder.withKey { it.size }
			fail("withKey must throw once the holder is closed")
		} catch (expected: IllegalStateException) {
			assertEquals("SecretKeyHolder is closed", expected.message)
		}
	}

	@Test
	fun toString_revealsNothing() {
		val holder = SecretKeyHolder(byteArrayOf(0x41, 0x42, 0x43, 0x44))

		assertEquals("SecretKeyHolder(closed=false)", holder.toString())

		holder.close()

		assertEquals("SecretKeyHolder(closed=true)", holder.toString())
	}
}
