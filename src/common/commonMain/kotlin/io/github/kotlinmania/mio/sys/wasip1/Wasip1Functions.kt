package io.github.kotlinmania.mio.sys.wasip1

import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.wasi.CLOCKID_MONOTONIC
import io.github.kotlinmania.wasi.ERRNO_SUCCESS
import io.github.kotlinmania.wasi.EVENTTYPE_CLOCK
import io.github.kotlinmania.wasi.Errno
import io.github.kotlinmania.wasi.Event
import io.github.kotlinmania.wasi.Subscription
import io.github.kotlinmania.wasi.SubscriptionClock
import io.github.kotlinmania.wasi.SubscriptionU
import io.github.kotlinmania.wasi.SubscriptionUU
import io.github.kotlinmania.wasi.Timestamp

/**
 * Returns a `wasi.Subscription` for `timeout`.
 */
internal fun timeoutSubscription(timeout: Duration): Subscription = Subscription(userdata = TIMEOUT_TOKEN, u = SubscriptionU(tag = EVENTTYPE_CLOCK.raw(), u = SubscriptionUU(clock = SubscriptionClock(id = CLOCKID_MONOTONIC, timeout = ((minOf(U128.fromLong(Timestamp.MAX.toLong()), timeout.asNanos()) as Any?) as Timestamp), precision = ((Duration.fromMillis(1uL).asNanos() as Any?) as Timestamp), flags = 0))))

internal fun isTimeoutEvent(event: Event): Boolean = event.type == EVENTTYPE_CLOCK && event.userdata == TIMEOUT_TOKEN

/**
 * Check all events for possible errors, it returns the first error found.
 */
internal fun checkErrors(events: List<Event>): Result<Unit, Error> {
    for (event in events) {
        if (event.error != ERRNO_SUCCESS) {
            return Result.Err<Unit, Error>(ioErr(event.error))
        }
    }
    return Result.Ok<Unit, Error>(Unit)
}

/**
 * Convert `wasi.Errno` into an `io.Error`.
 */
internal fun ioErr(errno: Errno): Error {
    // Note: check if this is valid.
    return Error.fromRawOsError(errno.raw().toInt())
}
