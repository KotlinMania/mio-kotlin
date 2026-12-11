// port-lint: source sys/unix/selector/stateless_io_source.rs
package io.github.kotlinmania.mio.sys.unix.selector.statelessiosource

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.fd.RawFd

// Both `kqueue(2)` and `epoll(2)` don't need to hold any user space state.

public open class IoSourceState {
    public open fun <T, R> doIo(f: (T) -> Result<R, Error>, io: T): Result<R, Error> {
        // We don't hold state, so we can just call the function and
        // return.
        return f(io)
    }

    public open fun register(registry: Registry, token: Token, interests: Interest, fd: RawFd): Result<Unit, Error> {
        // Pass through, we don't have any state.
        return registry.selector().register(fd, token, interests)
    }

    public open fun reregister(registry: Registry, token: Token, interests: Interest, fd: RawFd): Result<Unit, Error> {
        // Pass through, we don't have any state.
        return registry.selector().reregister(fd, token, interests)
    }

    public open fun deregister(registry: Registry, fd: RawFd): Result<Unit, Error> {
        // Pass through, we don't have any state.
        return registry.selector().deregister(fd)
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
