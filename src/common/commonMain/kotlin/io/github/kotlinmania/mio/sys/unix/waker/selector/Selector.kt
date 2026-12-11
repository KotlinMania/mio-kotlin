// port-lint: source sys/unix/waker/selector.rs
package io.github.kotlinmania.mio.sys.unix.waker.selector

import io.github.kotlinmania.mio.sys.windows.selector.Selector
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result

/**
 * Waker implementation that calls `wake` on the `Selector`.
 */
public open class Waker(
    public var selector: Selector,
    public var token: Token,
) {
    override fun toString(): String = "Waker(selector=$selector, token=$token)"

    public open fun wake(): Result<Unit, Error> = this.selector.wake(this.token)

    public companion object {
        public fun new(selector: Selector, token: Token): Result<Waker, Error> {
            val selector1 = when (val tryResult = selector.tryClone()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue()) }
            return Result.Ok<Waker, Error>(Waker(selector = selector1, token = token))
        }
    }
}
