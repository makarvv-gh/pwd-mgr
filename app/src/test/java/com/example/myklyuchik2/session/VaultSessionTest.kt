package com.example.myklyuchik2.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VaultSessionTest {

	private fun unlockedState(session: VaultSession): VaultState.Unlocked =
		session.state.value as VaultState.Unlocked

	// 1. initial state Locked
	@Test
	fun initialState_isLocked() {
		val session = VaultSession(FakeClock())

		assertEquals(VaultState.Locked, session.state.value)
	}

	@Test
	fun initialLockReason_isProcessStart() {
		assertEquals(LockReason.PROCESS_START, VaultSession(FakeClock()).lastLockReason)
	}

	// 2. onUnlocked -> Unlocked with the correct method and timestamp
	@Test
	fun onUnlocked_publishesMethodAndTimestamp() {
		val session = VaultSession(FakeClock(1_234L))

		session.onUnlocked(byteArrayOf(9, 8, 7), UnlockMethod.MASTER_PASSWORD)

		val state = unlockedState(session)
		assertEquals(UnlockMethod.MASTER_PASSWORD, state.method)
		assertEquals(1_234L, state.unlockedAtElapsed)
		assertFalse(state.key.isClosed)
	}

	// 3. lock() -> Locked and the owned array fully zeroized
	@Test
	fun lock_zeroizesTheOwnedArray() {
		val session = VaultSession(FakeClock())
		val key = byteArrayOf(9, 8, 7)
		session.onUnlocked(key, UnlockMethod.CONVENIENCE)
		val holder = unlockedState(session).key

		session.lock(LockReason.MANUAL)

		assertEquals(VaultState.Locked, session.state.value)
		assertTrue(holder.isClosed)
		assertArrayEquals(ByteArray(3), key)
	}

	// 4. lock() twice -> no exception
	@Test
	fun lock_twice_doesNotThrow() {
		val session = VaultSession(FakeClock())
		session.onUnlocked(byteArrayOf(1), UnlockMethod.MASTER_PASSWORD)

		session.lock(LockReason.MANUAL)
		session.lock(LockReason.INVALIDATED)

		assertEquals(VaultState.Locked, session.state.value)
		assertEquals(LockReason.INVALIDATED, session.lastLockReason)
	}

	@Test
	fun lock_recordsTheReason() {
		val session = VaultSession(FakeClock())
		session.onUnlocked(byteArrayOf(1), UnlockMethod.CONVENIENCE)

		session.lock(LockReason.BACKGROUND_TIMEOUT)

		assertEquals(LockReason.BACKGROUND_TIMEOUT, session.lastLockReason)
	}

	// 5. onUnlocked while unlocked -> previous holder closed and zeroized
	@Test
	fun onUnlocked_closesThePreviousHolder() {
		val session = VaultSession(FakeClock())
		val firstKey = byteArrayOf(1, 1, 1)
		session.onUnlocked(firstKey, UnlockMethod.MASTER_PASSWORD)
		val firstHolder = unlockedState(session).key

		val secondKey = byteArrayOf(2, 2, 2)
		session.onUnlocked(secondKey, UnlockMethod.CONVENIENCE)

		assertTrue(firstHolder.isClosed)
		assertArrayEquals(ByteArray(3), firstKey)

		val state = unlockedState(session)
		assertNotSame(firstHolder, state.key)
		assertFalse(state.key.isClosed)
		assertArrayEquals(byteArrayOf(2, 2, 2), secondKey)
	}

	// 6. withKey after close() -> IllegalStateException
	@Test
	fun withKey_afterLock_throwsIllegalState() {
		val session = VaultSession(FakeClock())
		session.onUnlocked(byteArrayOf(4, 5), UnlockMethod.MASTER_PASSWORD)
		val holder = unlockedState(session).key

		session.lock(LockReason.MANUAL)

		try {
			holder.withKey { it.size }
			fail("withKey must throw after lock()")
		} catch (expected: IllegalStateException) {
			assertEquals("SecretKeyHolder is closed", expected.message)
		}
	}

	// 7. toString() of the holder and of Unlocked contains no key bytes
	@Test
	fun toString_containsNoKeyMaterial() {
		val session = VaultSession(FakeClock(0L))
		session.onUnlocked(byteArrayOf(0x41, 0x42), UnlockMethod.CONVENIENCE)

		val state = unlockedState(session)

		assertEquals("Unlocked(method=CONVENIENCE)", state.toString())
		assertEquals("SecretKeyHolder(closed=false)", state.key.toString())
		assertFalse(state.toString().contains("41"))
		assertFalse(state.toString().contains("66"))
	}

	// 8. rotation / theme change does not lock
	//    A rotation re-reads the same process-scoped instance; no Android lifecycle
	//    is exercised here, so this asserts the object's own behaviour only.
	@Test
	fun configurationChange_doesNotLock() {
		val session = VaultSession(FakeClock())
		session.onUnlocked(byteArrayOf(3), UnlockMethod.CONVENIENCE)
		val holder = unlockedState(session).key

		repeat(3) { assertTrue(session.state.value is VaultState.Unlocked) }

		assertFalse(holder.isClosed)
		assertEquals(UnlockMethod.CONVENIENCE, unlockedState(session).method)
	}

	// 8b. background/foreground only record time — they must not lock
	@Test
	fun backgroundAndForeground_doNotLock() {
		val clock = FakeClock(10L)
		val session = VaultSession(clock)
		session.onUnlocked(byteArrayOf(7), UnlockMethod.MASTER_PASSWORD)
		val holder = unlockedState(session).key

		clock.now = 20L
		session.onBackgrounded()
		clock.now = 5_000L
		session.onForegrounded()

		assertTrue(session.state.value is VaultState.Unlocked)
		assertFalse(holder.isClosed)
		assertEquals(LockReason.PROCESS_START, session.lastLockReason)
	}

	// 9. process death starts Locked
	@Test
	fun freshSession_startsLocked() {
		val beforeDeath = VaultSession(FakeClock())
		beforeDeath.onUnlocked(byteArrayOf(5), UnlockMethod.CONVENIENCE)
		assertTrue(beforeDeath.state.value is VaultState.Unlocked)

		val afterDeath = VaultSession(FakeClock())

		assertEquals(VaultState.Locked, afterDeath.state.value)
		assertEquals(LockReason.PROCESS_START, afterDeath.lastLockReason)
	}
}
