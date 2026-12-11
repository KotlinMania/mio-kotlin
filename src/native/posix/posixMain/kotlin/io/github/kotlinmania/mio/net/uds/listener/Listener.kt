// port-lint: source net/uds/listener.rs
package io.github.kotlinmania.mio.net.uds.listener

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.iosource.IoSource
import io.github.kotlinmania.mio.iosource.deregister
import io.github.kotlinmania.mio.iosource.register
import io.github.kotlinmania.mio.iosource.reregister
import io.github.kotlinmania.mio.net.uds.stream.UnixStream
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.fd.AsFd
import io.github.kotlinmania.rustlang.std.os.fd.BorrowedFd
import io.github.kotlinmania.rustlang.std.os.fd.FromRawFd
import io.github.kotlinmania.rustlang.std.os.fd.IntoRawFd
import io.github.kotlinmania.rustlang.std.os.fd.OwnedFd
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.rustlang.std.path.Path
import io.github.kotlinmania.mio.sys.unix.uds.listener.accept as acceptFromListener

/**
 * A non-blocking Unix domain socket server.
 */
public open class UnixListener internal constructor(
    innerCtorArg: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener>,
) : Source,
    IntoRawFd,
    AsRawFd,
    FromRawFd,
    AsFd {
    public var inner: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener> = innerCtorArg
        internal set

    /**
     * Accepts a new incoming connection to this listener.
     *
     * The call is responsible for ensuring that the listening socket is in
     * non-blocking mode.
     */
    public open fun accept(): Result<Pair<UnixStream, SocketAddr>, Error> = this.inner.doIo(::acceptFromListener)

    /**
     * Returns the local socket address of this listener.
     */
    public open fun localAddr(): Result<SocketAddr, Error> = this.inner.deref().localAddr()

    /**
     * Returns the value of the `SO_ERROR` option.
     */
    public open fun takeError(): Result<Error?, Error> = this.inner.deref().takeError()

    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.inner.register(registry, token, interests)

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.inner.reregister(registry, token, interests)

    public override fun deregister(registry: Registry): Result<Unit, Error> = this.inner.deregister(registry)

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> = this.inner.fmt(f)

    public open fun intoRawFd(): RawFd = this.inner.intoInner().intoRawFd()

    public open fun asRawFd(): RawFd = this.inner.deref().asRawFd()

    public open fun asFd(): BorrowedFd = this.inner.deref().asFd()

    public companion object {
        public operator fun invoke(
            inner: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener>,
        ): UnixListener = UnixListener(
            innerCtorArg = inner,
        )

        /**
         * Creates a new `UnixListener` bound to the specified socket `path`.
         */
        public fun bind(path: Path): Result<UnixListener, Error> {
            val addr = when (val tryResult = SocketAddr.fromPathname(path)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixListener, Error>(tryResult.errValue()) }
            return UnixListener.bindAddr(addr)
        }

        /**
         * Creates a new `UnixListener` bound to the specified socket `address`.
         */
        public fun bindAddr(address: SocketAddr): Result<UnixListener, Error> = io.github.kotlinmania.mio.sys.unix.uds.listener.bindAddr(address).map({ UnixListener.fromStd(it) })

        /**
         * Creates a new `UnixListener` from a standard `net.UnixListener`.
         *
         * This function is intended to be used to wrap a Unix listener from the
         * standard library in the Mio equivalent. The conversion assumes nothing
         * about the underlying listener; it is left up to the user to set it in
         * non-blocking mode.
         */
        public fun fromStd(listener: io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener): UnixListener = UnixListener(inner = IoSource.new(listener))

        /**
         * Converts a `RawFd` to a `UnixListener`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawFd(fd: RawFd): UnixListener = UnixListener.fromStd(FromRawFd.fromRawFd(fd))

        public fun from(fd: OwnedFd): UnixListener = UnixListener.fromStd(From.from(fd))
    }
}

public fun fromUnixListener(listener: UnixListener): io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener {
    // Safety: This is safe since we are extracting the raw fd from a well-constructed
    // mio.net.uds.UnixListener which ensures that we actually pass in a valid file
    // descriptor/socket
    return io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener.fromRawFd(listener.intoRawFd())
}

public fun fromOwnedFd(unixListener: UnixListener): OwnedFd = OwnedFd.from(unixListener.inner.intoInner())
