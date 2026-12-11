// port-lint: source net/uds/stream.rs
package io.github.kotlinmania.mio.net.uds.stream

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.iosource.IoSource
import io.github.kotlinmania.mio.iosource.deregister
import io.github.kotlinmania.mio.iosource.register
import io.github.kotlinmania.mio.iosource.reregister
import io.github.kotlinmania.mio.poll.Registry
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
import io.github.kotlinmania.rustlang.std.path.Path

/**
 * A non-blocking Unix stream socket.
 */
public open class UnixStream internal constructor(
    innerCtorArg: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream>,
) : Read<UnixStream>,
    Write<UnixStream>,
    Source,
    IntoRawFd,
    AsRawFd,
    FromRawFd,
    AsFd {
    public var inner: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream> = innerCtorArg
        internal set

    public override fun byRef(): UnixStream = this

    /**
     * Returns the socket address of the local half of this connection.
     */
    public open fun localAddr(): Result<SocketAddr, Error> = this.inner.deref().localAddr()

    /**
     * Returns the socket address of the remote half of this connection.
     */
    public open fun peerAddr(): Result<SocketAddr, Error> = this.inner.deref().peerAddr()

    /**
     * Returns the value of the `SO_ERROR` option.
     */
    public open fun takeError(): Result<Error?, Error> = this.inner.deref().takeError()

    /**
     * Shuts down the read, write, or both halves of this connection.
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
     * use mio.net.UnixStream;
     *
     * let (stream1, stream2) = UnixStream.pair()?;
     *
     * // Wait until the stream is writable...
     *
     * // Write to the stream using a direct libc call, of course the
     * // `io.Write` implementation would be easier to use.
     * let buf = b"hello";
     * let n = stream1.tryIo(|| (
     *     let bufPtr = &buf as *const _ as *const _;
     *     let res = unchecked ( libc.send(stream1.asRawFd(), bufPtr, buf.len(), 0) );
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
     * // Wait until the stream is readable...
     *
     * // Read from the stream using a direct libc call, of course the
     * // `io.Read` implementation would be easier to use.
     * let mut buf = [0; 512];
     * let n = stream2.tryIo(|| (
     *     let bufPtr = buf as *mut _ as *mut _;
     *     let res = unchecked ( libc.recv(stream2.asRawFd(), bufPtr, buf.len(), 0) );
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

    public companion object {
        public operator fun invoke(
            inner: IoSource<io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream>,
        ): UnixStream = UnixStream(
            innerCtorArg = inner,
        )

        /**
         * Connects to the socket named by `path`.
         *
         * This may return a `WouldBlock` in which case the socket connection
         * cannot be completed immediately. Usually it means the backlog is full.
         */
        public fun connect(path: Path): Result<UnixStream, Error> {
            val addr = when (val tryResult = SocketAddr.fromPathname(path)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixStream, Error>(tryResult.errValue()) }
            return UnixStream.connectAddr(addr)
        }

        /**
         * Connects to the socket named by `address`.
         *
         * This may return a `WouldBlock` in which case the socket connection
         * cannot be completed immediately. Usually it means the backlog is full.
         */
        public fun connectAddr(address: SocketAddr): Result<UnixStream, Error> = io.github.kotlinmania.mio.sys.unix.uds.stream.connectAddr(address).map({ UnixStream.fromStd(it) })

        /**
         * Creates a new `UnixStream` from a standard `net.UnixStream`.
         *
         * This function is intended to be used to wrap a Unix stream from the
         * standard library in the Mio equivalent. The conversion assumes nothing
         * about the underlying stream; it is left up to the user to set it in
         * non-blocking mode.
         *
         * # Note
         *
         * The Unix stream here will not have `connect` called on it, so it
         * should already be connected via some other means (be it manually, or
         * the standard library).
         */
        public fun fromStd(stream: io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream): UnixStream = UnixStream(inner = IoSource.new(stream))

        // Emscripten has no `socketpair(2)` (no `uvSocketpair` exposed by node).

        /**
         * Creates an unnamed pair of connected sockets.
         *
         * Returns two `UnixStream`s which are connected to each other.
         */
        public fun pair(): Result<Pair<UnixStream, UnixStream>, Error> =
            io.github.kotlinmania.mio.sys.unix.uds.stream.pair({ wArg0 -> UnixStream.fromRawFd(wArg0) }).map({ (stream1, stream2) ->
                Pair(UnixStream.fromStd(stream1), UnixStream.fromStd(stream2))
            })

        /**
         * Converts a `RawFd` to a `UnixStream`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawFd(fd: RawFd): UnixStream = UnixStream.fromStd(FromRawFd.fromRawFd(fd))

        public fun from(fd: OwnedFd): UnixStream = UnixStream.fromStd(From.from(fd))
    }
}

public fun fromUnixStream(stream: UnixStream): io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream {
    // Safety: This is safe since we are extracting the raw fd from a well-constructed
    // mio.net.uds.UnixStream which ensures that we actually pass in a valid file
    // descriptor/socket
    return io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream.fromRawFd(stream.intoRawFd())
}

public fun fromOwnedFd(unixStream: UnixStream): OwnedFd = OwnedFd.from(unixStream.inner.intoInner())
