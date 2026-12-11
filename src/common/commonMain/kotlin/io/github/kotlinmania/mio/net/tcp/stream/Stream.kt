// port-lint: source net/tcp/stream.rs
package io.github.kotlinmania.mio.net.tcp.stream

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.iosource.IoSource
import io.github.kotlinmania.mio.iosource.deregister
import io.github.kotlinmania.mio.iosource.register
import io.github.kotlinmania.mio.iosource.reregister
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.unix.tcp.connect
import io.github.kotlinmania.mio.sys.unix.tcp.newForAddr
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSliceMut
import io.github.kotlinmania.rustlang.core.io.write.Write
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
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.AsSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.BorrowedSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.FromRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.IntoRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.OwnedSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.RawSocket

/**
 * A non-blocking TCP stream between a local socket and a remote socket.
 *
 * The socket will be closed when the value is dropped.
 *
 * # Examples
 *
 * # use std.net::(TcpListener, SocketAddr);
 * # use std.error.Error;
 * #
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * let address: SocketAddr = "127.0.0.1:0".parse()?;
 * let listener = TcpListener.bind(address)?;
 * use mio::(Events, Interest, Poll, Token);
 * use mio.net.TcpStream;
 * use std.time.Duration;
 *
 * let mut stream = TcpStream.connect(listener.localAddr()?)?;
 *
 * let mut poll = Poll.new()?;
 * let mut events = Events.withCapacity(128);
 *
 * // Register the socket with `Poll`
 * poll.registry().register(stream, Token(0), Interest.Writable)?;
 *
 * poll.poll(events, Some(Duration.fromMillis(100)))?;
 *
 * // The socket might be ready at this point
 * #     Ok(())
 * # )
 * ```kotlin
 */
public open class TcpStream internal constructor(
    innerCtorArg: IoSource<io.github.kotlinmania.rustlang.core.net.TcpStream>,
) : Read<TcpStream>,
    Write<TcpStream>,
    Source,
    IntoRawFd,
    AsRawFd,
    FromRawFd,
    AsFd,
    IntoRawSocket,
    AsRawSocket,
    FromRawSocket,
    AsSocket {
    public var inner: IoSource<io.github.kotlinmania.rustlang.core.net.TcpStream> = innerCtorArg
        internal set

    public override fun byRef(): TcpStream = this

    /**
     * Returns the socket address of the remote peer of this TCP connection.
     */
    public open fun peerAddr(): Result<SocketAddr, Error> = this.inner.deref().peerAddr()

    /**
     * Returns the socket address of the local half of this TCP connection.
     */
    public open fun localAddr(): Result<SocketAddr, Error> = this.inner.deref().localAddr()

    /**
     * Shuts down the read, write, or both halves of this connection.
     *
     * This function will cause all pending and future I/O on the specified
     * portions to return immediately with an appropriate value (see the
     * documentation of `Shutdown`).
     */
    public open fun shutdown(how: Shutdown): Result<Unit, Error> = this.inner.deref().shutdown(how)

    /**
     * Sets the value of the `TCP_NODELAY` option on this socket.
     *
     * If set, this option disables the Nagle algorithm. This means that
     * segments are always sent as soon as possible, even if there is only a
     * small amount of data. When not set, data is buffered until there is a
     * sufficient amount to send out, thereby avoiding the frequent sending of
     * small packets.
     *
     * # Notes
     *
     * On Windows make sure the stream is connected before calling this method,
     * by receiving an (writable) event. Trying to set `nodelay` on an
     * unconnected `TcpStream` is unspecified behavior.
     */
    public open fun setNodelay(nodelay: Boolean): Result<Unit, Error> = this.inner.deref().setNodelay(nodelay)

    /**
     * Gets the value of the `TCP_NODELAY` option on this socket.
     *
     * For more information about this option, see [`setNodelay`][link].
     *
     * [link]: #method.setNodelay
     *
     * # Notes
     *
     * On Windows make sure the stream is connected before calling this method,
     * by receiving an (writable) event. Trying to get `nodelay` on an
     * unconnected `TcpStream` is unspecified behavior.
     */
    public open fun nodelay(): Result<Boolean, Error> = this.inner.deref().nodelay()

    /**
     * Sets the value for the `IP_TTL` option on this socket.
     *
     * This value sets the time-to-live field that is used in every packet sent
     * from this socket.
     *
     * # Notes
     *
     * On Windows make sure the stream is connected before calling this method,
     * by receiving an (writable) event. Trying to set `ttl` on an
     * unconnected `TcpStream` is unspecified behavior.
     */
    public open fun setTtl(ttl: UInt): Result<Unit, Error> = this.inner.deref().setTtl(ttl)

    /**
     * Gets the value of the `IP_TTL` option for this socket.
     *
     * For more information about this option, see [`setTtl`][link].
     *
     * # Notes
     *
     * On Windows make sure the stream is connected before calling this method,
     * by receiving an (writable) event. Trying to get `ttl` on an
     * unconnected `TcpStream` is unspecified behavior.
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

    /**
     * Receives data on the socket from the remote address to which it is
     * connected, without removing that data from the queue. On success,
     * returns the number of bytes peeked.
     *
     * Successive calls return the same data. This is accomplished by passing
     * `MSG_PEEK` as a flag to the underlying recv system call.
     */
    public open fun peek(buf: MutableList<UByte>): Result<Int, Error> {
        // Need to re-register if `peek` returns `WouldBlock`
        // to ensure the socket will receive more events once it is ready again.
        return this.inner.doIo({ inner -> inner.peek(buf) })
    }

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
     * @cfg(any(unix, targetOs = "wasi"))
     * use std.os.fd.AsRawFd;
     * @cfg(windows)
     * use std.os.windows.io.AsRawSocket;
     * use mio.net.TcpStream;
     *
     * let address = "127.0.0.1:8080".parse().unwrap();
     * let stream = TcpStream.connect(address)?;
     *
     * // Wait until the stream is readable...
     *
     * // Read from the stream using a direct libc call, of course the
     * // `io.Read` implementation would be easier to use.
     * let mut buf = [0; 512];
     * let n = stream.tryIo(|| (
     *     let bufPtr = buf as *mut _ as *mut _;
     *     @cfg(unix)
     *     let res = unchecked ( libc.recv(stream.asRawFd(), bufPtr, buf.len(), 0) );
     *     @cfg(windows)
     *     let res = unchecked ( libc.recvfrom(stream.asRawSocket() as Int, bufPtr, buf.len() as i32, 0, std.ptr.nullMut(), std.ptr.nullMut()) );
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

    public override fun read(buf: MutableList<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.read(buf) })

    public override fun readVectored(bufs: MutableList<IoSliceMut>): Result<Int, Error> = this.inner.doIo({ inner -> inner.readVectored(bufs) })

    public override fun write(buf: List<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.write(buf) })

    public override fun writeVectored(bufs: List<IoSlice>): Result<Int, Error> = this.inner.doIo({ inner -> inner.writeVectored(bufs) })

    public override fun flush(): Result<Unit, Error> = this.inner.doIo({ inner -> inner.flush() })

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
            inner: IoSource<io.github.kotlinmania.rustlang.core.net.TcpStream>,
        ): TcpStream = TcpStream(
            innerCtorArg = inner,
        )

        /**
         * Create a new TCP stream and issue a non-blocking connect to the
         * specified address.
         *
         * # Notes
         *
         * The returned `TcpStream` may not be connected (and thus usable), unlike
         * the API found in `std.net.TcpStream`. Because Mio issues a
         * *non-blocking* connect it will not block the thread and instead return
         * an unconnected `TcpStream`.
         *
         * Ensuring the returned stream is connected is surprisingly complex when
         * considering cross-platform support. Doing this properly should follow
         * the steps below, an example implementation can be found
         * [here](https://github.com/Thomasdezeeuw/heph/blob/0c4f1ab3eaf08bea1d65776528bfd6114c9f8374/src/net/tcp/stream.rs#L560-L622).
         *
         *  1. Call `TcpStream.connect`
         *  2. Register the returned stream with at least [write interest].
         *  3. Wait for a (writable) event.
         *  4. Check `TcpStream.takeError`. If it returns an error, then
         *     something went wrong. If it returns `Ok(None)`, then proceed to
         *     step 5.
         *  5. Check `TcpStream.peerAddr`. If it returns `libc.EINPROGRESS` or
         *     `ErrorKind.NotConnected` it means the stream is not yet connected,
         *     go back to step 3. If it returns an address it means the stream is
         *     connected, go to step 6. If another error is returned something
         *     went wrong.
         *  6. Now the stream can be used.
         *
         * This may return a `WouldBlock` in which case the socket connection
         * cannot be completed immediately, it usually means there are insufficient
         * entries in the routing cache.
         *
         * [write interest]: Interest.Writable
         */
        public fun connect(addr: SocketAddr): Result<TcpStream, Error> {
            val socket = when (val tryResult = newForAddr(addr)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<TcpStream, Error>(tryResult.errValue()) }
            TcpStream.fromRawFd(socket)
            val stream1 = TcpStream.fromRawSocket(((socket as Any?) as RawSocket))
            when (val tryResult = io.github.kotlinmania.mio.sys.unix.tcp.connect(stream1.inner.deref(), addr)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<TcpStream, Error>(tryResult.errValue())
            }
            return Result.Ok<TcpStream, Error>(stream1)
        }

        /**
         * Creates a new `TcpStream` from a standard `net.TcpStream`.
         *
         * This function is intended to be used to wrap a TCP stream from the
         * standard library in the Mio equivalent. The conversion assumes nothing
         * about the underlying stream; it is left up to the user to set it in
         * non-blocking mode.
         *
         * # Note
         *
         * The TCP stream here will not have `connect` called on it, so it
         * should already be connected via some other means (be it manually, or
         * the standard library).
         */
        public fun fromStd(stream: io.github.kotlinmania.rustlang.core.net.TcpStream): TcpStream = TcpStream(inner = IoSource.new(stream))

        /**
         * Converts a `RawFd` to a `TcpStream`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawFd(fd: RawFd): TcpStream = TcpStream.fromStd(FromRawFd.fromRawFd(fd))

        /**
         * Converts a `RawFd` to a `TcpStream`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun from(fd: OwnedFd): TcpStream = TcpStream.fromStd(From.from(fd))

        /**
         * Converts a `RawSocket` to a `TcpStream`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawSocket(socket: RawSocket): TcpStream = TcpStream.fromStd(FromRawSocket.fromRawSocket(socket))

        /**
         * Converts a `RawSocket` to a `TcpStream`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun from(socket: OwnedSocket): TcpStream = TcpStream.fromStd(From.from(socket))
    }
}

public fun fromOwnedFd(tcpStream: TcpStream): OwnedFd = OwnedFd.from(tcpStream.inner.intoInner())

public fun fromOwnedSocket(tcpStream: TcpStream): OwnedSocket = OwnedSocket.from(tcpStream.inner.intoInner())

public fun fromTcpStream(stream: TcpStream): io.github.kotlinmania.rustlang.core.net.TcpStream {
    // Safety: This is safe since we are extracting the raw fd from a well-constructed
    // mio.net.TcpStream which ensures that we actually pass in a valid file
    // descriptor/socket
    return run {
        io.github.kotlinmania.rustlang.core.net.TcpStream.fromRawFd(stream.intoRawFd())
        io.github.kotlinmania.rustlang.core.net.TcpStream.fromRawSocket(stream.intoRawSocket())
    }
}
