// port-lint: source sys/shell/waker.rs
package io.github.kotlinmania.mio.sys.shell.waker

import io.github.kotlinmania.mio.sys.windows.selector.Selector
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.result.Result

public open class Waker {
    override fun toString(): String = "Waker()"

    public open fun wake(): Result<Unit, Error> {
        error("mio must be compiled with `os-poll` to run.")
    }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Waker> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Waker",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Waker()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<Waker> = TYPE_LAYOUT

        public fun new(arg0: Selector, arg1: Token): Result<Waker, Error> {
            error("mio must be compiled with `os-poll` to run.")
        }
    }
}
