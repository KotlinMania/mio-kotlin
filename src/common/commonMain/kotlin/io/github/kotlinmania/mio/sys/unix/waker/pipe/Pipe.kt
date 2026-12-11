// port-lint: source sys/unix/waker/pipe.rs
package io.github.kotlinmania.mio.sys.unix.waker.pipe

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.sys.unix.pipe.newRaw
import io.github.kotlinmania.mio.sys.windows.selector.Selector
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.fs.File
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.rustlang.std.os.fd.fromRawFdFile

/**
 * Waker backed by a unix pipe.
 *
 * Waker controls both the sending and receiving ends and empties the pipe
 * if writing to it (waking) fails.
 */
public open class Waker(
    public var sender: File,
    public var receiver: File,
) : AsRawFd {
    override fun toString(): String = "Waker(sender=$sender, receiver=$receiver)"

    public open fun wake(): Result<Unit, Error> =
        run {
            val matchVal = (this.sender).write(listOf(1))
            when {
                matchVal is Result.Ok -> Result.Ok<Unit, Error>(Unit)
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                    // The reading end is full so we'll empty the buffer and try
                    // again.
                    this.empty()
                    this.wake()
                }
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.Interrupted -> this.wake()
                matchVal is Result.Err -> {
                    val err = matchVal.errValue()
                    Result.Err<Unit, Error>(err)
                }
                else -> error("unreachable")
            }
        }

    // Only used by the `poll(2)` implementation.
    public open fun ackAndReset() {
        this.empty()
    }

    // Only used by the `poll(2)` implementation.
    public open fun fd(): RawFd? = this.asRawFd()

    // Only used by the `poll(2)` implementation.

    /**
     * Only ever `true` for the `singleThreaded.rs` implementation.
     */
    public open fun woken(): Boolean = false

    /**
     * Empty the pipe's buffer, only need to call this if `wake` fails.
     * This ignores any errors.
     */
    public open fun empty() {
        val buf = MutableList(4096) { 0 }
        while (true) {
            run {
                val matchVal = (this.receiver).read(buf)
                when {
                    matchVal is Result.Ok && matchVal.okValue() > 0 -> {
                        continue
                    }
                    else -> {
                        return
                    }
                }
            }
        }
    }

    public open fun asRawFd(): RawFd = this.receiver.asRawFd()

    public companion object {
        // Not used by the `poll(2)` implementation.
        public fun new(selector: Selector, token: Token): Result<Waker, Error> {
            val waker = when (val tryResult = Waker.newUnregistered()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue()) }
            when (val tryResult = selector.register(waker.receiver.asRawFd(), token, Interest.READABLE)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue())
            }
            return Result.Ok<Waker, Error>(waker)
        }

        public fun newUnregistered(): Result<Waker, Error> {
            val (receiver, sender) = when (val tryResult = newRaw()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue()) }
            val sender1 = fromRawFdFile(sender)
            val receiver1 = fromRawFdFile(receiver)
            return Result.Ok<Waker, Error>(Waker(sender = sender1, receiver = receiver1))
        }
    }
}
