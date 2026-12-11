// port-lint: source sys/windows/waker.rs
package io.github.kotlinmania.mio.sys.windows.waker

import io.github.kotlinmania.mio.sys.windows.event.Event
import io.github.kotlinmania.mio.sys.windows.iocp.CompletionPort
import io.github.kotlinmania.mio.sys.windows.selector.Selector
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result

public open class Waker(
    public var token: Token,
    public var port: CompletionPort,
) {
    override fun toString(): String = "Waker(token=$token, port=$port)"

    public open fun wake(): Result<Unit, Error> {
        val ev = Event.new(this.token)
        ev.setReadable()
        return this.port.post(ev.toCompletionStatus())
    }

    public companion object {
        public fun new(selector: Selector, token: Token): Result<Waker, Error> = Result.Ok<Waker, Error>(Waker(token = token, port = selector.clonePort()))
    }
}
