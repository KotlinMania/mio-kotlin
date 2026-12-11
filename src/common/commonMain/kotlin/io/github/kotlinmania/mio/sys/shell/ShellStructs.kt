package io.github.kotlinmania.mio.sys.shell

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.windows.io.RawSocket

public open class IoSourceState {
    public open fun <T, R> doIo(f: (T) -> Result<R, Error>, io: T): Result<R, Error> {
        // We don't hold state, so we can just call the function and
        // return.
        return f(io)
    }

    public open fun register(arg0: Registry, arg1: Token, arg2: Interest, arg3: RawFd): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun reregister(arg0: Registry, arg1: Token, arg2: Interest, arg3: RawFd): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun deregister(arg0: Registry, arg1: RawFd): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun register(arg0: Registry, arg1: Token, arg2: Interest, arg3: RawSocket): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun reregister(arg0: Registry, arg1: Token, arg2: Interest): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun deregister(): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<IoSourceState> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "IoSourceState",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    IoSourceState()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<IoSourceState> = TYPE_LAYOUT

        public fun new(): IoSourceState = IoSourceState()
    }
}
