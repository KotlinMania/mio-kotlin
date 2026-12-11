// port-lint: source sys/unix/selector/registered_io_source.rs
package io.github.kotlinmania.mio.sys.unix.selector.registerediosource

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.windows.selector.Selector
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.std.os.fd.RawFd

// Both `poll(2)` and `eventPort(2)` need to hold per-fd states.

/**
 * Shared record between IoSourceState and SelectorState that allows us to
 * internally deregister partially or fully closed fds (i.e. when we get
 * POLLHUP or PULLERR) without confusing IoSourceState and trying to deregister
 * twice.  This isn't strictly required as technically deregister is idempotent
 * but it is confusing when trying to debug behaviour as we get imbalanced
 * calls to register/deregister and superfluous NotFound errors.
 */
public open class RegistrationRecord(
    public var isUnregistered: AtomicBool,
) {
    override fun toString(): String = "RegistrationRecord(isUnregistered=$isUnregistered)"

    public open fun markUnregistered() {
        this.isUnregistered.store(true, Ordering.Relaxed)
    }

    public open fun isRegistered(): Boolean = !this.isUnregistered.load(Ordering.Relaxed)

    public companion object {
        public fun new(): RegistrationRecord = RegistrationRecord(isUnregistered = AtomicBool.new(false))
    }
}

public open class IoSourceState(
    public var inner: InternalState?,
) {
    public open fun <T, R> doIo(f: (T) -> Result<R, Error>, io: T): Result<R, Error> {
        val result = f(io)
        if (result is Result.Err) {
            val err = result.errValue()
            if (err.kind() == ErrorKind.WouldBlock) {
                when (val tryResult = run { val optRecv0 = this.inner; val optDefault0 = Result.Ok<R, Error>(Unit); if (optRecv0 != null) optRecv0.let({ state ->
                    state.selector.reregister(state.fd, state.token, state.interests)
                }) else optDefault0 }) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<R, Error>(tryResult.errValue())
                }
            }
        }
        return result
    }

    public open fun register(registry: Registry, token: Token, interests: Interest, fd: RawFd): Result<Unit, Error> {
        return if (this.inner != null) {
            Result.Err<Unit, Error>(Error.from(ErrorKind.AlreadyExists))
        } else {
            val selector = when (val tryResult = registry.selector().tryClone()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
            selector.registerInternal(fd, token, interests).map({ sharedRecord ->
                val state = InternalState(selector = selector, token = token, interests = interests, fd = fd, sharedRecord = sharedRecord)
                this.inner = state
            })
        }
    }

    public open fun reregister(registry: Registry, token: Token, interests: Interest, fd: RawFd): Result<Unit, Error> =
        when (val matchVal = this.inner) {
            null -> Result.Err<Unit, Error>(Error.from(ErrorKind.NotFound))
            else -> {
                val state = matchVal
                registry.selector().reregister(fd, token, interests).map({
                    state.token = token
                    state.interests = interests
                })
            }
        }

    public open fun deregister(registry: Registry, fd: RawFd): Result<Unit, Error> {
        when (val matchVal = this.inner.also { this.inner = null }) {
            null -> {}
            else -> {
                val state = matchVal
                // Marking unregistered will short circuit the drop behaviour of calling
                // deregister so the call to deregister below is strictly required.
                state.sharedRecord.markUnregistered()
            }
        }
        return registry.selector().deregister(fd)
    }

    public companion object {
        public fun new(): IoSourceState = IoSourceState(inner = null)
    }
}

public open class InternalState(
    public var selector: Selector,
    public var token: Token,
    public var interests: Interest,
    public var fd: RawFd,
    public var sharedRecord: RegistrationRecord,
) : AutoCloseable {
    override fun close() {
        this.drop()
    }

    public open fun drop() {
        if (this.sharedRecord.isRegistered()) {
            this.selector.deregister(this.fd)
        }
    }

    public companion object
}
