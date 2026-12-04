package com.example.myklyuchik2.session

/** Settable clock for tests; [now] stands in for elapsedRealtime(). */
class FakeClock(var now: Long = 0L) : Clock {
	override fun elapsedRealtime(): Long = now
}
