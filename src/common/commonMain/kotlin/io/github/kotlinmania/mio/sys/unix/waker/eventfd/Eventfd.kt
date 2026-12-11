// port-lint: source sys/unix/waker/eventfd.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.sys.unix.waker.eventfd

import io.github.kotlinmania.libc.fuchsia.EFD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.EFD_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.eventfd
import io.github.kotlinmania.mio.interest.Interest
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
 * Waker backed by `eventfd`.
 *
 * `eventfd` is effectively an 64 bit counter. All writes must be of 8
 * bytes (64 bits) and are converted (native endian) into an 64 bit
 * unsigned integer and added to the count. Reads must also be 8 bytes and
 * reset the count to 0, returning the count.
 */
public open class Waker(
    internal var fd: File,
) : AsRawFd {
    override fun toString(): String = "Waker(fd=$fd)"

    // Don't care about partial writes.
    public open fun wake(): Result<Unit, Error> {
        val buf: UByteArray = run { val rawBits = 1uL; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }
        return run {
            val matchVal = (this.fd).write(buf)
            when {
                matchVal is Result.Ok -> Result.Ok<Unit, Error>(Unit)
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                    // Writing only blocks if the counter is going to overflow.
                    // So we'll reset the counter to 0 and wake it again.
                    when (val tryResult = this.reset()) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                    }
                    this.wake()
                }
                matchVal is Result.Err -> {
                    val err = matchVal.errValue()
                    Result.Err<Unit, Error>(err)
                }
                else -> error("unreachable")
            }
        }
    }

    // Only used by the `poll(2)` implementation.
    public open fun ackAndReset() {
        this.reset()
    }

    // Only used by the `poll(2)` implementation.
    public open fun fd(): RawFd? = this.asRawFd()

    // Only used by the `poll(2)` implementation.

    /**
     * Only ever `true` for the `singleThreaded.rs` implementation.
     */
    public open fun woken(): Boolean = false

    // Don't care about partial reads.

    /**
     * Reset the eventfd object, only need to call this if `wake` fails.
     */
    public open fun reset(): Result<Unit, Error> {
        val buf: UByteArray = run { val rawBits = 0uL; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }
        return run {
            val matchVal = (this.fd).read(buf)
            when {
                matchVal is Result.Ok -> Result.Ok<Unit, Error>(Unit)
                // If the `Waker` hasn't been awoken yet this will return a
                // `WouldBlock` error which we can safely ignore.
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> Result.Ok<Unit, Error>(Unit)
                matchVal is Result.Err -> {
                    val err = matchVal.errValue()
                    Result.Err<Unit, Error>(err)
                }
                else -> error("unreachable")
            }
        }
    }

    public open fun asRawFd(): RawFd = this.fd.asRawFd()

    public companion object {
        // Not used by the `poll(2)` implementation.
        public fun new(selector: Selector, token: Token): Result<Waker, Error> {
            val waker = when (val tryResult = Waker.newUnregistered()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue()) }
            when (val tryResult = selector.register(waker.fd.asRawFd(), token, Interest.READABLE)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue())
            }
            return Result.Ok<Waker, Error>(waker)
        }

        public fun newUnregistered(): Result<Waker, Error> {
            val flags = EFD_CLOEXEC or EFD_NONBLOCK
            val fd =
                when (val tryResult = run {
                    val res = eventfd(0uL, flags)
                    if (res < 0) {
                        Result.Err<Waker, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<Waker, Error>(res)
                    }
                }) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue()) }
            val file = fromRawFdFile(fd)
            return Result.Ok<Waker, Error>(Waker(fd = file))
        }
    }
}
