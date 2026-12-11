// port-lint: source sys/unix/waker/single_threaded.rs
package io.github.kotlinmania.mio.sys.unix.waker.singlethreaded

import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering.Relaxed
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.std.os.fd.RawFd

/**
 * Waker backed by a boolean value.
 *
 * This implementation is meant for systems with only a single thread of
 * control, in which case it is not possible to wake a thread which is already
 * blocked on a select call. Thus, this may only be used to ensure the next
 * select call by the current thread polls without blocking.
 *
 * Note that this is currently meant only for use with the `poll(2)`
 * implementation, which has special support for using a zero timeout when
 * `Waker.woken` returns `true`.
 */
public open class Waker(
    internal var woken: AtomicBool,
) {
    override fun toString(): String = "Waker(woken=$woken)"

    public open fun wake(): Result<Unit, Error> {
        this.woken.store(true, Relaxed)
        return Result.Ok<Unit, Error>(Unit)
    }

    /**
     * Only non-`None` for the `pipe(2)`- and `eventfd(2)`-based `Waker`s:
     */
    public open fun fd(): RawFd? = null

    public open fun woken(): Boolean = this.woken.load(Relaxed)

    public open fun ackAndReset() {
        this.woken.store(false, Relaxed)
    }

    public companion object {
        public fun newUnregistered(): Result<Waker, Error> = Result.Ok<Waker, Error>(Waker(woken = AtomicBool.new(false)))
    }
}
