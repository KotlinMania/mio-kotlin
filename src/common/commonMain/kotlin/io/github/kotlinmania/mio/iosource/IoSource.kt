// port-lint: source io_source.rs
package io.github.kotlinmania.mio.iosource

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.windows.IoSourceState
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.swap
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd

/**
 * Adapter for a [RawFd] or [RawSocket] providing an [event.Source]
 * implementation.
 *
 * `IoSource` enables registering any FD or socket wrapper with [Poll].
 *
 * While only implementations for TCP, UDP, and UDS (Unix only) are provided,
 * Mio supports registering any FD or socket that can be registered with the
 * underlying OS selector. `IoSource` provides the necessary bridge.
 *
 * # Notes
 *
 * To handle the registrations and events properly **all** I/O operations (such
 * as `read`, `write`, etc.) must go through the [doIo] method to ensure the
 * internal state is updated accordingly.
 *
 * [doIo]: IoSource.doIo
 */
public open class IoSource<T>(
    public var state: IoSourceState,
    public var inner: T,
    public var selectorId: SelectorId,
) {
    /**
     * Execute an I/O operations ensuring that the socket receives more events
     * if it hits a [WouldBlock] error.
     *
     * # Notes
     *
     * This method is required to be called for **all** I/O operations to
     * ensure the user will receive events once the socket is ready again after
     * returning a [WouldBlock] error.
     *
     * [WouldBlock]: io.ErrorKind.WouldBlock
     */
    public open fun <R> doIo(f: (T) -> Result<R, Error>): Result<R, Error> = this.state.doIo(f, this.inner)

    /**
     * Returns the I/O source, dropping the state.
     *
     * # Notes
     *
     * To ensure no more events are to be received for this I/O source first
     * [deregister] it.
     *
     * [deregister]: Registry.deregister
     */
    public open fun intoInner(): T = this.inner

    /**
     * Be careful when using this method. All I/O operations that may block must go
     * through the [doIo] method.
     *
     * [doIo]: IoSource.doIo
     */
    public open fun deref(): T = this.inner

    /**
     * Be careful when using this method. All I/O operations that may block must go
     * through the [doIo] method.
     *
     * [doIo]: IoSource.doIo
     */
    public open fun derefMut(): T = this.inner

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> = this.inner.fmt(f)

    public companion object {
        /**
         * Create a new `IoSource`.
         */
        public fun <T> new(io: T): IoSource<T> = IoSource(state = IoSourceState.new(), inner = io, selectorId = SelectorId.new())
    }
}

public fun <T> IoSource<T>.register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> where T : AsRawFd {
    when (val tryResult = this.selectorId.associate(registry)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
    }
    return this.state.register(registry, token, interests, this.inner.asRawFd())
}

public fun <T> IoSource<T>.reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> where T : AsRawFd {
    when (val tryResult = this.selectorId.checkAssociation(registry)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
    }
    return this.state.reregister(registry, token, interests, this.inner.asRawFd())
}

public fun <T> IoSource<T>.deregister(registry: Registry): Result<Unit, Error> where T : AsRawFd {
    when (val tryResult = this.selectorId.removeAssociation(registry)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
    }
    return this.state.deregister(registry, this.inner.asRawFd())
}

public class IoSourceSourceAdapter<T>(
    public val value: IoSource<T>,
) : Source where T : AsRawFd {
    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.value.register(registry, token, interests)

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.value.reregister(registry, token, interests)

    public override fun deregister(registry: Registry): Result<Unit, Error> = this.value.deregister(registry)
}

public fun <T> IoSource<T>.asSource(): Source where T : AsRawFd = IoSourceSourceAdapter<T>(this)

/**
 * Used to associate an `IoSource` with a `sys.Selector`.
 */
public open class SelectorId(
    public var id: AtomicUsize,
) {
    override fun toString(): String = "SelectorId(id=$id)"

    /**
     * Associate an I/O source with `registry`, returning an error if its
     * already registered.
     */
    public open fun associate(registry: Registry): Result<Unit, Error> {
        val registryId = registry.selector().id()
        val previousId = this.id.swap(registryId, Ordering.AcqRel)
        return if (previousId == SelectorId.UNASSOCIATED) {
            Result.Ok<Unit, Error>(Unit)
        } else {
            Result.Err<Unit, Error>(Error.new(ErrorKind.AlreadyExists, "I/O source already registered with a `Registry`"))
        }
    }

    /**
     * Check the association of an I/O source with `registry`, returning an
     * error if its registered with a different `Registry` or not registered at
     * all.
     */
    public open fun checkAssociation(registry: Registry): Result<Unit, Error> {
        val registryId = registry.selector().id()
        val id = this.id.load(Ordering.Acquire)
        return if (id == registryId) {
            Result.Ok<Unit, Error>(Unit)
        } else if (id == SelectorId.UNASSOCIATED) {
            Result.Err<Unit, Error>(Error.new(ErrorKind.NotFound, "I/O source not registered with `Registry`"))
        } else {
            Result.Err<Unit, Error>(Error.new(ErrorKind.AlreadyExists, "I/O source already registered with a different `Registry`"))
        }
    }

    /**
     * Remove a previously made association from `registry`, returns an error
     * if it was not previously associated with `registry`.
     */
    public open fun removeAssociation(registry: Registry): Result<Unit, Error> {
        val registryId = registry.selector().id()
        val previousId = this.id.swap(SelectorId.UNASSOCIATED, Ordering.AcqRel)
        return if (previousId == registryId) {
            Result.Ok<Unit, Error>(Unit)
        } else {
            Result.Err<Unit, Error>(Error.new(ErrorKind.NotFound, "I/O source not registered with `Registry`"))
        }
    }

    public open fun clone(): SelectorId = SelectorId(id = AtomicUsize.new(this.id.load(Ordering.Acquire)))

    public companion object {
        /**
         * Value of `id` if `SelectorId` is not associated with any
         * `sys.Selector`. Valid selector ids start at 1.
         */
        public val UNASSOCIATED: Int = 0

        /**
         * Create a new `SelectorId`.
         */
        public fun new(): SelectorId = SelectorId(id = AtomicUsize.new(SelectorId.UNASSOCIATED))
    }
}
