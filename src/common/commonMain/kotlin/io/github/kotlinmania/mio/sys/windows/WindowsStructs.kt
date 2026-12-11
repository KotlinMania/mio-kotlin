package io.github.kotlinmania.mio.sys.windows

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.windows.selector.SelectorInner
import io.github.kotlinmania.mio.sys.windows.selector.SockState
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.windows.io.RawSocket
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex

// Macros must be defined before the modules that use them
public open class InternalState internal constructor(
    public var selector: SelectorInner,
    public var token: Token,
    public var interests: Interest,
    sockStateCtorArg: Pin<Mutex<SockState>>,
) : AutoCloseable {
    public var sockState: Pin<Mutex<SockState>> = sockStateCtorArg
        internal set

    override fun close() {
        this.drop()
    }

    public open fun drop() {
        val sockState = this.sockState.lock().unwrap()
        sockState.markDelete()
    }

    public companion object {
        public operator fun invoke(
            selector: SelectorInner,
            token: Token,
            interests: Interest,
            sockState: Pin<Mutex<SockState>>,
        ): InternalState = InternalState(
            selector = selector,
            token = token,
            interests = interests,
            sockStateCtorArg = sockState,
        )
    }
}

public open class IoSourceState(
    // This is `None` if the socket has not yet been registered.
    //
    // We box the internal state to not increase the size on the stack as the
    // type might move around a lot.
    public var inner: InternalState?,
) {
    public open fun <T, R> doIo(f: (T) -> Result<R, Error>, io: T): Result<R, Error> {
        val result = f(io)
        if (result is Result.Err) {
            val e = result.errValue()
            if (e.kind() == ErrorKind.WouldBlock) {
                when (val tryResult = run { val optRecv0 = this.inner; val optDefault0 = Result.Ok<R, Error>(Unit); if (optRecv0 != null) optRecv0.let({ state ->
                    state.selector.reregister(state.sockState.clone(), state.token, state.interests)
                }) else optDefault0 }) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<R, Error>(tryResult.errValue())
                }
            }
        }
        return result
    }

    public open fun register(registry: Registry, token: Token, interests: Interest, socket: RawSocket): Result<Unit, Error> =
        if (this.inner != null) {
            Result.Err<Unit, Error>(Error.from(ErrorKind.AlreadyExists))
        } else {
            registry.selector().register(socket, token, interests).map({ state ->
                this.inner = state
            })
        }

    public open fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> =
        when (val matchVal = this.inner) {
            null -> Result.Err<Unit, Error>(Error.from(ErrorKind.NotFound))
            else -> {
                val state = matchVal
                registry.selector().reregister(state.sockState.clone(), token, interests).map({
                    state.token = token
                    state.interests = interests
                })
            }
        }

    public open fun deregister(): Result<Unit, Error> =
        when (val matchVal = this.inner) {
            null -> Result.Err<Unit, Error>(Error.from(ErrorKind.NotFound))
            else -> {
                val state = matchVal
                run {
                    val sockState = state.sockState.lock().unwrap()
                    sockState.markDelete()
                }
                this.inner = null
                Result.Ok<Unit, Error>(Unit)
            }
        }

    public companion object {
        public fun new(): IoSourceState = IoSourceState(inner = null)
    }
}
