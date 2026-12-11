// port-lint: source net/tcp/listener.rs
package io.github.kotlinmania.mio.net.tcp.listener

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.iosource.IoSource
import io.github.kotlinmania.mio.iosource.deregister
import io.github.kotlinmania.mio.iosource.register
import io.github.kotlinmania.mio.iosource.reregister
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.unix.tcp.bind
import io.github.kotlinmania.mio.sys.unix.tcp.listen
import io.github.kotlinmania.mio.sys.unix.tcp.newForAddr
import io.github.kotlinmania.mio.sys.unix.tcp.setReuseaddr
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
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.AsSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.BorrowedSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.FromRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.IntoRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.OwnedSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.RawSocket

/**
 * A structure representing a socket server
 *
 * # Examples
 *
 * # use std.error.Error;
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * use mio::(Events, Interest, Poll, Token);
 * use mio.net.TcpListener;
 * use std.time.Duration;
 *
 * let mut listener = TcpListener.bind("127.0.0.1:34255".parse()?)?;
 *
 * let mut poll = Poll.new()?;
 * let mut events = Events.withCapacity(128);
 *
 * // Register the socket with `Poll`
 * poll.registry().register(listener, Token(0), Interest.Readable)?;
 *
 * poll.poll(events, Some(Duration.fromMillis(100)))?;
 *
 * // There may be a socket ready to be accepted
 * #     Ok(())
 * # )
 * ```kotlin
 */
public open class TcpListener internal constructor(
    innerCtorArg: IoSource<io.github.kotlinmania.rustlang.core.net.TcpListener>,
) : Source,
    IntoRawFd,
    AsRawFd,
    FromRawFd,
    AsFd,
    IntoRawSocket,
    AsRawSocket,
    FromRawSocket,
    AsSocket {
    public var inner: IoSource<io.github.kotlinmania.rustlang.core.net.TcpListener> = innerCtorArg
        internal set

    /**
     * Accepts a new `TcpStream`.
     *
     * This may return an `Err(e)` where `e.kind()` is
     * `io.ErrorKind.WouldBlock`. This means a stream may be ready at a later
     * point and one should wait for an event before calling `accept` again.
     *
     * If an accepted stream is returned, the remote address of the peer is
     * returned along with it.
     */
    public open fun accept(): Result<Pair<TcpStream, SocketAddr>, Error> =
        this.inner.doIo({ inner ->
            io.github.kotlinmania.mio.sys.unix.tcp.accept(inner).map({ (stream, addr) -> Pair(TcpStream.fromStd(stream), addr) })
        })

    /**
     * Returns the local socket address of this listener.
     */
    public open fun localAddr(): Result<SocketAddr, Error> = this.inner.deref().localAddr()

    /**
     * Sets the value for the `IP_TTL` option on this socket.
     *
     * This value sets the time-to-live field that is used in every packet sent
     * from this socket.
     */
    public open fun setTtl(ttl: UInt): Result<Unit, Error> = this.inner.deref().setTtl(ttl)

    /**
     * Gets the value of the `IP_TTL` option for this socket.
     *
     * For more information about this option, see [`setTtl`][link].
     *
     * [link]: #method.setTtl
     */
    public open fun ttl(): Result<UInt, Error> = this.inner.deref().ttl()

    /**
     * Get the value of the `SO_ERROR` option on this socket.
     *
     * This will retrieve the stored error in the underlying socket, clearing
     * the field in the process. This can be useful for checking errors between
     * calls.
     */
    public open fun takeError(): Result<Error?, Error> = this.inner.deref().takeError()

    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.inner.register(registry, token, interests)

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.inner.reregister(registry, token, interests)

    public override fun deregister(registry: Registry): Result<Unit, Error> = this.inner.deregister(registry)

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> = this.inner.fmt(f)

    public open fun intoRawFd(): RawFd = this.inner.intoInner().intoRawFd()

    public open fun asRawFd(): RawFd = this.inner.deref().asRawFd()

    public open fun asFd(): BorrowedFd = this.inner.deref().asFd()

    public open fun intoRawSocket(): RawSocket = this.inner.intoInner().intoRawSocket()

    public open fun asRawSocket(): RawSocket = this.inner.deref().asRawSocket()

    public open fun asSocket(): BorrowedSocket = this.inner.deref().asSocket()

    public companion object {
        public operator fun invoke(
            inner: IoSource<io.github.kotlinmania.rustlang.core.net.TcpListener>,
        ): TcpListener = TcpListener(
            innerCtorArg = inner,
        )

        /**
         * Convenience method to bind a new TCP listener to the specified address
         * to receive new connections.
         *
         * This function will take the following steps:
         *
         * 1. Create a new TCP socket.
         * 2. Set the `SO_REUSEADDR` option on the socket on Unix.
         * 3. Bind the socket to the specified address.
         * 4. Calls `listen` on the socket to prepare it to receive new connections.
         */
        public fun bind(addr: SocketAddr): Result<TcpListener, Error> {
            val socket = when (val tryResult = newForAddr(addr)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<TcpListener, Error>(tryResult.errValue()) }
            TcpListener.fromRawFd(socket)
            val listener1 = TcpListener.fromRawSocket(((socket as Any?) as RawSocket))
            // On platforms with Berkeley-derived sockets, this allows to quickly
            // rebind a socket, without needing to wait for the OS to clean up the
            // previous one.
            //
            // On Windows, this allows rebinding sockets which are actively in use,
            // which allows “socket hijacking”, so we explicitly don't set it here.
            // https://docs.microsoft.com/en-us/windows/win32/winsock/using-so-reuseaddr-and-so-exclusiveaddruse
            when (val tryResult = setReuseaddr(listener1.inner.deref(), true)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<TcpListener, Error>(tryResult.errValue())
            }
            when (val tryResult = io.github.kotlinmania.mio.sys.unix.tcp.bind(listener1.inner.deref(), addr)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<TcpListener, Error>(tryResult.errValue())
            }
            // Use the same backlog value as the standard library.
            // <https://github.com/rust-lang/rust/blob/0028f344ce9f64766259577c998a1959ca1f6a0b/library/std/src/sys/net/connection/socket/mod.rs#L559-L571>
            val backlog =
                if (false) {
                    20
                } else if (false) {
                    32
                } else {
                    128
                }
            when (val tryResult = listen(listener1.inner.deref(), backlog)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<TcpListener, Error>(tryResult.errValue())
            }
            return Result.Ok<TcpListener, Error>(listener1)
        }

        /**
         * Creates a new `TcpListener` from a standard `net.TcpListener`.
         *
         * This function is intended to be used to wrap a TCP listener from the
         * standard library in the Mio equivalent. The conversion assumes nothing
         * about the underlying listener; it is left up to the user to set it
         * into non-blocking mode.
         */
        public fun fromStd(listener: io.github.kotlinmania.rustlang.core.net.TcpListener): TcpListener = TcpListener(inner = IoSource.new(listener))

        /**
         * Converts a `RawFd` to a `TcpListener`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawFd(fd: RawFd): TcpListener = TcpListener.fromStd(FromRawFd.fromRawFd(fd))

        /**
         * Converts a `RawFd` to a `TcpListener`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun from(fd: OwnedFd): TcpListener = TcpListener.fromStd(From.from(fd))

        /**
         * Converts a `RawSocket` to a `TcpListener`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawSocket(socket: RawSocket): TcpListener = TcpListener.fromStd(FromRawSocket.fromRawSocket(socket))

        /**
         * Converts a `RawSocket` to a `TcpListener`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun from(socket: OwnedSocket): TcpListener = TcpListener.fromStd(From.from(socket))
    }
}

public fun fromOwnedFd(tcpListener: TcpListener): OwnedFd = OwnedFd.from(tcpListener.inner.intoInner())

public fun fromOwnedSocket(tcpListener: TcpListener): OwnedSocket = OwnedSocket.from(tcpListener.inner.intoInner())

public fun fromTcpListener(listener: TcpListener): io.github.kotlinmania.rustlang.core.net.TcpListener {
    // Safety: This is safe since we are extracting the raw fd from a well-constructed
    // mio.net.TcpListener which ensures that we actually pass in a valid file
    // descriptor/socket
    return run {
        io.github.kotlinmania.rustlang.core.net.TcpListener.fromRawFd(listener.intoRawFd())
        io.github.kotlinmania.rustlang.core.net.TcpListener.fromRawSocket(listener.intoRawSocket())
    }
}
