// port-lint: source net/uds/datagram.rs
package io.github.kotlinmania.mio.net.uds.datagram

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.iosource.IoSource
import io.github.kotlinmania.mio.iosource.deregister
import io.github.kotlinmania.mio.iosource.register
import io.github.kotlinmania.mio.iosource.reregister
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.os.fd.AsFd
import io.github.kotlinmania.rustlang.std.os.fd.BorrowedFd
import io.github.kotlinmania.rustlang.std.os.fd.FromRawFd
import io.github.kotlinmania.rustlang.std.os.fd.IntoRawFd
import io.github.kotlinmania.rustlang.std.os.fd.OwnedFd
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.rustlang.std.path.Path

/**
 * A Unix datagram socket.
 */
public open class UnixDatagram internal constructor(
    innerCtorArg: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram>,
) : Source,
    IntoRawFd,
    AsRawFd,
    FromRawFd,
    AsFd {
    public var inner: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram> = innerCtorArg
        internal set

    /**
     * Connects the socket to the specified address.
     *
     * This may return a `WouldBlock` in which case the socket connection
     * cannot be completed immediately.
     */
    public open fun connect(path: Path): Result<Unit, Error> = this.inner.deref().connect(path)

    /**
     * Returns the address of this socket.
     */
    public open fun localAddr(): Result<SocketAddr, Error> = this.inner.deref().localAddr()

    /**
     * Returns the address of this socket's peer.
     *
     * The `connect` method will connect the socket to a peer.
     */
    public open fun peerAddr(): Result<SocketAddr, Error> = this.inner.deref().peerAddr()

    /**
     * Receives data from the socket.
     *
     * On success, returns the number of bytes read and the address from
     * whence the data came.
     */
    public open fun recvFrom(buf: MutableList<UByte>): Result<Pair<Int, SocketAddr>, Error> = this.inner.doIo({ inner -> inner.recvFrom(buf) })

    /**
     * Receives data from the socket.
     *
     * On success, returns the number of bytes read.
     */
    public open fun recv(buf: MutableList<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.recv(buf) })

    /**
     * Sends data on the socket to the specified address.
     *
     * On success, returns the number of bytes written.
     */
    public open fun sendTo(buf: List<UByte>, path: Path): Result<Int, Error> = this.inner.doIo({ inner -> inner.sendTo(buf, path) })

    /**
     * Sends data on the socket to the socket's peer.
     *
     * The peer address may be set by the `connect` method, and this method
     * will return an error if the socket has not already been connected.
     *
     * On success, returns the number of bytes written.
     */
    public open fun send(buf: List<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.send(buf) })

    /**
     * Returns the value of the `SO_ERROR` option.
     */
    public open fun takeError(): Result<Error?, Error> = this.inner.deref().takeError()

    /**
     * Shut down the read, write, or both halves of this connection.
     *
     * This function will cause all pending and future I/O calls on the
     * specified portions to immediately return with an appropriate value
     * (see the documentation of `Shutdown`).
     */
    public open fun shutdown(how: Shutdown): Result<Unit, Error> = this.inner.deref().shutdown(how)

    // Miri doesn't support Unix domain sockets.

    /**
     * Execute an I/O operation ensuring that the socket receives more events
     * if it hits a [WouldBlock] error.
     *
     * # Notes
     *
     * This method is required to be called for **all** I/O operations to
     * ensure the user will receive events once the socket is ready again after
     * returning a [WouldBlock] error.
     *
     * [WouldBlock]: io.ErrorKind.WouldBlock
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use std.io;
     * use std.os.fd.AsRawFd;
     * use mio.net.UnixDatagram;
     *
     * let (dgram1, dgram2) = UnixDatagram.pair()?;
     *
     * // Wait until the dgram is writable...
     *
     * // Write to the dgram using a direct libc call, of course the
     * // `io.Write` implementation would be easier to use.
     * let buf = b"hello";
     * let n = dgram1.tryIo(|| (
     *     let bufPtr = &buf as *const _ as *const _;
     *     let res = unchecked ( libc.send(dgram1.asRawFd(), bufPtr, buf.len(), 0) );
     *     if res != -1 (
     *         Ok(res as Int)
     *     ) else (
     *         // If EAGAIN or EWOULDBLOCK is set by libc.send, the closure
     *         // should return `WouldBlock` error.
     *         Err(io.Error.lastOsError())
     *     )
     * ))?;
     * eprintln("write () bytes", n);
     *
     * // Wait until the dgram is readable...
     *
     * // Read from the dgram using a direct libc call, of course the
     * // `io.Read` implementation would be easier to use.
     * let mut buf = [0; 512];
     * let n = dgram2.tryIo(|| (
     *     let bufPtr = buf as *mut _ as *mut _;
     *     let res = unchecked ( libc.recv(dgram2.asRawFd(), bufPtr, buf.len(), 0) );
     *     if res != -1 (
     *         Ok(res as Int)
     *     ) else (
     *         // If EAGAIN or EWOULDBLOCK is set by libc.recv, the closure
     *         // should return `WouldBlock` error.
     *         Err(io.Error.lastOsError())
     *     )
     * ))?;
     * eprintln("read () bytes", n);
     * # Ok(())
     * # )
     * ```kotlin
     */
    public open fun <T> tryIo(f: () -> Result<T, Error>): Result<T, Error> = this.inner.doIo({ f() })

    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.inner.register(registry, token, interests)

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = this.inner.reregister(registry, token, interests)

    public override fun deregister(registry: Registry): Result<Unit, Error> = this.inner.deregister(registry)

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> = this.inner.fmt(f)

    public open fun intoRawFd(): RawFd = this.inner.intoInner().intoRawFd()

    public open fun asRawFd(): RawFd = this.inner.deref().asRawFd()

    public open fun asFd(): BorrowedFd = this.inner.deref().asFd()

    public companion object {
        public operator fun invoke(
            inner: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram>,
        ): UnixDatagram = UnixDatagram(
            innerCtorArg = inner,
        )

        /**
         * Creates a Unix datagram socket bound to the given path.
         */
        public fun bind(path: Path): Result<UnixDatagram, Error> {
            val addr = when (val tryResult = SocketAddr.fromPathname(path)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixDatagram, Error>(tryResult.errValue()) }
            return UnixDatagram.bindAddr(addr)
        }

        /**
         * Creates a new `UnixDatagram` bound to the specified socket `address`.
         */
        public fun bindAddr(address: SocketAddr): Result<UnixDatagram, Error> = io.github.kotlinmania.mio.sys.unix.uds.datagram.bindAddr(address).map({ UnixDatagram.fromStd(it) })

        /**
         * Creates a new `UnixDatagram` from a standard `net.UnixDatagram`.
         *
         * This function is intended to be used to wrap a Unix datagram from the
         * standard library in the Mio equivalent. The conversion assumes nothing
         * about the underlying datagram; it is left up to the user to set it in
         * non-blocking mode.
         */
        public fun fromStd(socket: io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram): UnixDatagram = UnixDatagram(inner = IoSource.new(socket))

        /**
         * Creates a Unix Datagram socket which is not bound to any address.
         */
        public fun unbound(): Result<UnixDatagram, Error> = io.github.kotlinmania.mio.sys.unix.uds.datagram.unbound().map({ UnixDatagram.fromStd(it) })

        /**
         * Create an unnamed pair of connected sockets.
         */
        public fun pair(): Result<Pair<UnixDatagram, UnixDatagram>, Error> =
            io.github.kotlinmania.mio.sys.unix.uds.datagram.pair({ wArg0 -> UnixDatagram.fromRawFd(wArg0) }).map({ (socket1, socket2) ->
                Pair(UnixDatagram.fromStd(socket1), UnixDatagram.fromStd(socket2))
            })

        /**
         * Converts a `RawFd` to a `UnixDatagram`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawFd(fd: RawFd): UnixDatagram = UnixDatagram.fromStd(FromRawFd.fromRawFd(fd))

        public fun from(fd: OwnedFd): UnixDatagram = UnixDatagram.fromStd(From.from(fd))
    }
}

public fun fromUnixDatagram(datagram: UnixDatagram): io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram {
    // Safety: This is safe since we are extracting the raw fd from a well-constructed
    // mio.net.uds.UnixListener which ensures that we actually pass in a valid file
    // descriptor/socket
    return io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.fromRawFd(datagram.intoRawFd())
}

public fun fromOwnedFd(unixDatagram: UnixDatagram): OwnedFd = OwnedFd.from(unixDatagram.inner.intoInner())
