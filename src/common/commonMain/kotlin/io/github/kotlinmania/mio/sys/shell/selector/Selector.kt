// port-lint: source sys/shell/selector.rs
package io.github.kotlinmania.mio.sys.shell.selector

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.fd.AsFd
import io.github.kotlinmania.rustlang.std.os.fd.BorrowedFd
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.wasi.Fd

public typealias Event = Int

public typealias Events = Vec<Event, Global>

public open class Selector : AsFd, AsRawFd {
    override fun toString(): String = "Selector()"

    public open fun tryClone(): Result<Selector, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun select(arg0: Events, arg1: Duration?): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun register(arg0: Fd, arg1: Token, arg2: Interest): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun reregister(arg0: Fd, arg1: Token, arg2: Interest): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun deregister(arg0: Fd): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun id(): Int {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun asFd(): BorrowedFd {
        error("mio must be compiled with `os-poll` to run.")
    }

    public open fun asRawFd(): RawFd {
        error("mio must be compiled with `os-poll` to run.")
    }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Selector> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Selector",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Selector()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<Selector> = TYPE_LAYOUT
    }
}

public fun token(arg0: Event): Token {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isReadable(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isWritable(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isError(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isReadClosed(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isWriteClosed(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isPriority(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isAio(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun isLio(arg0: Event): Boolean {
    error("mio must be compiled with `os-poll` to run.")
}

public fun debugDetails(arg0: StringBuilder, arg1: Event): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
    error("mio must be compiled with `os-poll` to run.")
}
