package com.example.myklyuchik2.ui.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the verifier-based splash rows (commit C2). No android imports.
 *
 * The fakes COUNT invocations, so it is provable that a blank submit costs nothing, that a check
 * mismatch never touches the vault, and that the probe runs at most once — always with the very
 * array [classifyVerifierOutcome] received from the fake derive step.
 */
class VerifierSplashDecisionTest {

	/** Fake one-derivation check: returns [result] and records how often it was consulted. */
	private class Deriver(private val result: Pair<Boolean, ByteArray?>) {
		var calls = 0
		fun invoke(): Pair<Boolean, ByteArray?> {
			calls++
			return result
		}
	}

	/** Fake vault probe: returns [ok], remembers the array instance it was handed. */
	private class Prober(private val ok: Boolean) {
		var calls = 0
		var seen: ByteArray? = null
		fun invoke(key: ByteArray): Boolean {
			calls++
			seen = key
			return ok
		}
	}

	@Test fun blankTyped_returnsWrongPassword_deriveAndProbeNeverRun() {
		val deriver = Deriver(true to ByteArray(32) { 1 })
		val prober = Prober(ok = true)

		assertEquals(SplashOutcome.WrongPassword, classifyVerifierOutcome(
			typedIsBlank = true,
			vaultExists = true,
			deriveAndCheck = { deriver.invoke() },
			probeWithKey = { prober.invoke(it) }
		))
		assertEquals(0, deriver.calls)
		assertEquals(0, prober.calls)
	}

	@Test fun checkMismatch_returnsWrongPassword_probeNeverRuns() {
		// A mismatch arrives as (false, null): the derivation zeroized the key itself.
		val deriver = Deriver(false to null)
		val prober = Prober(ok = true)

		assertEquals(SplashOutcome.WrongPassword, classifyVerifierOutcome(
			typedIsBlank = false,
			vaultExists = true,
			deriveAndCheck = { deriver.invoke() },
			probeWithKey = { prober.invoke(it) }
		))
		assertEquals(1, deriver.calls)
		assertEquals(0, prober.calls)
	}

	@Test fun matchNoVault_returnsUnlocked_probeNeverRuns() {
		val supplied = ByteArray(32) { 3 }
		val deriver = Deriver(true to supplied)
		val prober = Prober(ok = false)

		val outcome = classifyVerifierOutcome(
			typedIsBlank = false,
			vaultExists = false,
			deriveAndCheck = { deriver.invoke() },
			probeWithKey = { prober.invoke(it) }
		)
		assertTrue(outcome is SplashOutcome.Unlocked)
		assertSame(supplied, (outcome as SplashOutcome.Unlocked).key)
		assertEquals(1, deriver.calls)
		assertEquals(0, prober.calls)
		supplied.fill(0)
	}

	@Test fun matchVaultProbeTrue_returnsUnlocked_probeRunsOnce() {
		val supplied = ByteArray(32) { 5 }
		val deriver = Deriver(true to supplied)
		val prober = Prober(ok = true)

		val outcome = classifyVerifierOutcome(
			typedIsBlank = false,
			vaultExists = true,
			deriveAndCheck = { deriver.invoke() },
			probeWithKey = { prober.invoke(it) }
		)
		assertTrue(outcome is SplashOutcome.Unlocked)
		assertSame(supplied, (outcome as SplashOutcome.Unlocked).key)
		assertEquals(1, deriver.calls)
		assertEquals(1, prober.calls)
		supplied.fill(0)
	}

	@Test fun matchVaultProbeFalse_returnsVaultUnopenable_andKeyIsZeroized() {
		val supplied = ByteArray(32) { 9 }
		val deriver = Deriver(true to supplied)
		val prober = Prober(ok = false)

		assertEquals(SplashOutcome.VaultUnopenable, classifyVerifierOutcome(
			typedIsBlank = false,
			vaultExists = true,
			deriveAndCheck = { deriver.invoke() },
			probeWithKey = { prober.invoke(it) }
		))
		assertEquals(1, deriver.calls)
		assertEquals(1, prober.calls)
		// The only live key this row produced must be wiped before returning.
		assertTrue(supplied.all { it == 0.toByte() })
	}

	@Test fun probeReceivesTheSameArrayInstanceDeriveProduced() {
		val supplied = ByteArray(32) { 11 }
		val deriver = Deriver(true to supplied)
		val prober = Prober(ok = true)

		classifyVerifierOutcome(
			typedIsBlank = false,
			vaultExists = true,
			deriveAndCheck = { deriver.invoke() },
			probeWithKey = { prober.invoke(it) }
		)
		assertSame(supplied, prober.seen)
		supplied.fill(0)
	}
}
