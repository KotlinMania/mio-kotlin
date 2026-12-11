// port-lint: source net/udp.rs
package io.github.kotlinmania.mio.net.udp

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
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.AsSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.BorrowedSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.FromRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.IntoRawSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.OwnedSocket
import io.github.kotlinmania.rustlang.std.os.windows.io.RawSocket

// Primitives for working with UDP.
//
// The types provided in this module are non-blocking by default and are
// designed to be portable across all supported Mio platforms. As long as the
// [portability guidelines] are followed, the behavior should be identical no
// matter the target platform.
//
// [portability guidelines]: ../struct.Poll.html#portability

// Miri doesn't support UDP sockets.

/**
 * A User Datagram Protocol socket.
 *
 * This is an implementation of a bound UDP socket. This supports both IPv4 and
 * IPv6 addresses, and there is no corresponding notion of a server because UDP
 * is a datagram protocol.
 *
 * # Examples
 *
 * # use std.error.Error;
 * #
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * // An Echo program:
 * // SENDER -> sends a message.
 * // ECHOER -> listens and prints the message received.
 *
 * use mio.net.UdpSocket;
 * use mio::(Events, Interest, Poll, Token);
 * use std.time.Duration;
 *
 * const SENDER: Token = Token(0);
 * const ECHOER: Token = Token(1);
 *
 * // This operation will fail if the address is in use, so we select different ports for each
 * // socket.
 * let mut senderSocket = UdpSocket.bind("127.0.0.1:0".parse()?)?;
 * let mut echoerSocket = UdpSocket.bind("127.0.0.1:0".parse()?)?;
 *
 * // If we do not use connect here, SENDER and ECHOER would need to call sendTo and recvFrom
 * // respectively.
 * senderSocket.connect(echoerSocket.localAddr()?)?;
 *
 * // We need a Poll to check if SENDER is ready to be written into, and if ECHOER is ready to be
 * // read from.
 * let mut poll = Poll.new()?;
 *
 * // We register our sockets here so that we can check if they are ready to be written/read.
 * poll.registry().register(senderSocket, SENDER, Interest.Writable)?;
 * poll.registry().register(echoerSocket, ECHOER, Interest.Readable)?;
 *
 * let msgToSend = [9; 9];
 * let mut buffer = [0; 9];
 *
 * let mut events = Events.withCapacity(128);
 * loop (
 *     poll.poll(events, Some(Duration.fromMillis(100)))?;
 *     for event in events.iter() (
 *         match event.token() (
 *             // Our SENDER is ready to be written into.
 *             SENDER => (
 *                 let bytesSent = senderSocket.send(&msgToSend)?;
 *                 assertEq(bytesSent, 9);
 *                 println("sent (:?) -> (:?) bytes", msgToSend, bytesSent);
 *             ),
 *             // Our ECHOER is ready to be read from.
 *             ECHOER => (
 *                 let numRecv = echoerSocket.recv(buffer)?;
 *                 println("echo (:?) -> (:?)", buffer, numRecv);
 *                 buffer = [0; 9];
 *                 # _ = buffer; // Silence unused assignment warning.
 *                 # return Ok(());
 *             )
 *             _ => unreachable()
 *         )
 *     )
 * )
 * # )
 * ```kotlin
 */
public open class UdpSocket internal constructor(
    innerCtorArg: IoSource<io.github.kotlinmania.rustlang.core.net.UdpSocket>,
) : Source,
    IntoRawSocket,
    AsRawSocket,
    FromRawSocket,
    AsSocket {
    public var inner: IoSource<io.github.kotlinmania.rustlang.core.net.UdpSocket> = innerCtorArg
        internal set

    // This assertion is almost, but not quite, universal.  It fails on
    // shared-IP FreeBSD jails.  It's hard for mio to know whether we're jailed,
    // so simply disable the test on FreeBSD.

    /**
     * Returns the socket address that this socket was created from.
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio.net.UdpSocket;
     *
     * let addr = "127.0.0.1:0".parse()?;
     * let socket = UdpSocket.bind(addr)?;
     * assertEq(socket.localAddr()?.ip(), addr.ip());
     * #    Ok(())
     * # )
     * ```kotlin
     */
    public open fun localAddr(): Result<SocketAddr, Error> = this.inner.deref().localAddr()

    // Miri doesn't support UDP sockets.

    /**
     * Returns the socket address of the remote peer this socket was connected to.
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio.net.UdpSocket;
     *
     * let addr = "127.0.0.1:0".parse()?;
     * let peerAddr = "127.0.0.1:11100".parse()?;
     * let socket = UdpSocket.bind(addr)?;
     * socket.connect(peerAddr)?;
     * assertEq(socket.peerAddr()?.ip(), peerAddr.ip());
     * #    Ok(())
     * # )
     * ```kotlin
     */
    public open fun peerAddr(): Result<SocketAddr, Error> = this.inner.deref().peerAddr()

    /**
     * Sends data on the socket to the given address. On success, returns the
     * number of bytes written.
     *
     * Address type can be any implementor of `ToSocketAddrs` trait. See its
     * documentation for concrete examples.
     *
     * # Examples
     *
     * ```kotlin
     * import io.github.kotlinmania.rustlang.core.result.Result
     * import mio.net.UdpSocket
     *
     * val socket = when (val tryResult = UdpSocket.bind(when (val tryResult = "127.0.0.1:0".parse()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
     * // We must check if the socket is writable before calling sendTo,
     * // or we could run into a WouldBlock error.
     * val bytesSent = when (val tryResult = socket.sendTo(List(9) { 9 }, when (val tryResult = "127.0.0.1:11100".parse()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
     * check(bytesSent == 9)
     * return Result.Ok(Unit)
     * ```
     */
    public open fun sendTo(buf: List<UByte>, target: SocketAddr): Result<Int, Error> = this.inner.doIo({ inner -> inner.sendTo(buf, target) })

    /**
     * Receives data from the socket. On success, returns the number of bytes
     * read and the address from whence the data came.
     *
     * # Notes
     *
     * On Windows, if the data is larger than the buffer specified, the buffer
     * is filled with the first part of the data, and recvFrom returns the error
     * WSAEMSGSIZE(10040). The excess data is lost.
     * Make sure to always use a sufficiently large buffer to hold the
     * maximum UDP packet size, which can be up to 65536 bytes in size.
     *
     * # Examples
     *
     * ```kotlin
     * import io.github.kotlinmania.rustlang.core.result.Result
     * import mio.net.UdpSocket
     *
     * val socket = when (val tryResult = UdpSocket.bind(when (val tryResult = "127.0.0.1:0".parse()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
     * // We must check if the socket is readable before calling recvFrom,
     * // or we could run into a WouldBlock error.
     * val buf = MutableList(9) { 0 }
     * val (numRecv, fromAddr) = when (val tryResult = socket.recvFrom(buf)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
     * println("Received $buf -> $numRecv bytes from $fromAddr")
     * return Result.Ok(Unit)
     * ```
     */
    public open fun recvFrom(buf: MutableList<UByte>): Result<Pair<Int, SocketAddr>, Error> = this.inner.doIo({ inner -> inner.recvFrom(buf) })

    /**
     * Receives data from the socket, without removing it from the input queue.
     * On success, returns the number of bytes read and the address from whence
     * the data came.
     *
     * # Notes
     *
     * On Windows, if the data is larger than the buffer specified, the buffer
     * is filled with the first part of the data, and peekFrom returns the error
     * WSAEMSGSIZE(10040). The excess data is lost.
     * Make sure to always use a sufficiently large buffer to hold the
     * maximum UDP packet size, which can be up to 65536 bytes in size.
     *
     * # Examples
     *
     * ```kotlin
     * import io.github.kotlinmania.rustlang.core.result.Result
     * import mio.net.UdpSocket
     *
     * val socket = when (val tryResult = UdpSocket.bind(when (val tryResult = "127.0.0.1:0".parse()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
     * // We must check if the socket is readable before calling recvFrom,
     * // or we could run into a WouldBlock error.
     * val buf = MutableList(9) { 0 }
     * val (numRecv, fromAddr) = when (val tryResult = socket.peekFrom(buf)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
     * println("Received $buf -> $numRecv bytes from $fromAddr")
     * return Result.Ok(Unit)
     * ```
     */
    public open fun peekFrom(buf: MutableList<UByte>): Result<Pair<Int, SocketAddr>, Error> = this.inner.doIo({ inner -> inner.peekFrom(buf) })

    /**
     * Sends data on the socket to the address previously bound via connect(). On success,
     * returns the number of bytes written.
     */
    public open fun send(buf: List<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.send(buf) })

    /**
     * Receives data from the socket previously bound with connect(). On success, returns
     * the number of bytes read.
     *
     * # Notes
     *
     * On Windows, if the data is larger than the buffer specified, the buffer
     * is filled with the first part of the data, and recv returns the error
     * WSAEMSGSIZE(10040). The excess data is lost.
     * Make sure to always use a sufficiently large buffer to hold the
     * maximum UDP packet size, which can be up to 65536 bytes in size.
     */
    public open fun recv(buf: MutableList<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.recv(buf) })

    /**
     * Receives data from the socket, without removing it from the input queue.
     * On success, returns the number of bytes read.
     *
     * # Notes
     *
     * On Windows, if the data is larger than the buffer specified, the buffer
     * is filled with the first part of the data, and peek returns the error
     * WSAEMSGSIZE(10040). The excess data is lost.
     * Make sure to always use a sufficiently large buffer to hold the
     * maximum UDP packet size, which can be up to 65536 bytes in size.
     */
    public open fun peek(buf: MutableList<UByte>): Result<Int, Error> = this.inner.doIo({ inner -> inner.peek(buf) })

    /**
     * Connects the UDP socket setting the default destination for `send()`
     * and limiting packets that are read via `recv` from the address specified
     * in `addr`.
     *
     * This may return a `WouldBlock` in which case the socket connection
     * cannot be completed immediately, it usually means there are insufficient
     * entries in the routing cache.
     */
    public open fun connect(addr: SocketAddr): Result<Unit, Error> = this.inner.deref().connect(addr)

    // Miri doesn't support UDP sockets.

    /**
     * Sets the value of the `SO_BROADCAST` option for this socket.
     *
     * When enabled, this socket is allowed to send packets to a broadcast
     * address.
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * # // WASI does not yet support broadcast.
     * # if cfg(targetOs = "wasi") ( return Ok(()) )
     * use mio.net.UdpSocket;
     *
     * let broadcastSocket = UdpSocket.bind("127.0.0.1:0".parse()?)?;
     * if broadcastSocket.broadcast()? == false (
     *     broadcastSocket.setBroadcast(true)?;
     * )
     *
     * assertEq(broadcastSocket.broadcast()?, true);
     * #
     * #    Ok(())
     * # )
     * ```kotlin
     */
    public open fun setBroadcast(on: Boolean): Result<Unit, Error> = this.inner.deref().setBroadcast(on)

    // Miri doesn't support UDP sockets.

    /**
     * Gets the value of the `SO_BROADCAST` option for this socket.
     *
     * For more information about this option, see
     * [`setBroadcast`][link].
     *
     * [link]: #method.setBroadcast
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * # // WASI does not yet support broadcast.
     * # if cfg(targetOs = "wasi") ( return Ok(()) )
     * use mio.net.UdpSocket;
     *
     * let broadcastSocket = UdpSocket.bind("127.0.0.1:0".parse()?)?;
     * assertEq(broadcastSocket.broadcast()?, false);
     * #
     * #    Ok(())
     * # )
     * ```kotlin
     */
    public open fun broadcast(): Result<Boolean, Error> = this.inner.deref().broadcast()

    /**
     * Sets the value of the `IP_MULTICAST_LOOP` option for this socket.
     *
     * If enabled, multicast packets will be looped back to the local socket.
     * Note that this may not have any affect on IPv6 sockets.
     */
    public open fun setMulticastLoopV4(on: Boolean): Result<Unit, Error> = this.inner.deref().setMulticastLoopV4(on)

    /**
     * Gets the value of the `IP_MULTICAST_LOOP` option for this socket.
     *
     * For more information about this option, see
     * [`setMulticastLoopV4`][link].
     *
     * [link]: #method.setMulticastLoopV4
     */
    public open fun multicastLoopV4(): Result<Boolean, Error> = this.inner.deref().multicastLoopV4()

    /**
     * Sets the value of the `IP_MULTICAST_TTL` option for this socket.
     *
     * Indicates the time-to-live value of outgoing multicast packets for
     * this socket. The default value is 1 which means that multicast packets
     * don't leave the local network unless explicitly requested.
     *
     * Note that this may not have any affect on IPv6 sockets.
     */
    public open fun setMulticastTtlV4(ttl: UInt): Result<Unit, Error> = this.inner.deref().setMulticastTtlV4(ttl)

    /**
     * Gets the value of the `IP_MULTICAST_TTL` option for this socket.
     *
     * For more information about this option, see
     * [`setMulticastTtlV4`][link].
     *
     * [link]: #method.setMulticastTtlV4
     */
    public open fun multicastTtlV4(): Result<UInt, Error> = this.inner.deref().multicastTtlV4()

    /**
     * Sets the value of the `IPV6_MULTICAST_LOOP` option for this socket.
     *
     * Controls whether this socket sees the multicast packets it sends itself.
     * Note that this may not have any affect on IPv4 sockets.
     */
    public open fun setMulticastLoopV6(on: Boolean): Result<Unit, Error> = this.inner.deref().setMulticastLoopV6(on)

    /**
     * Gets the value of the `IPV6_MULTICAST_LOOP` option for this socket.
     *
     * For more information about this option, see
     * [`setMulticastLoopV6`][link].
     *
     * [link]: #method.setMulticastLoopV6
     */
    public open fun multicastLoopV6(): Result<Boolean, Error> = this.inner.deref().multicastLoopV6()

    // Miri doesn't support UDP sockets.

    /**
     * Sets the value for the `IP_TTL` option on this socket.
     *
     * This value sets the time-to-live field that is used in every packet sent
     * from this socket.
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio.net.UdpSocket;
     *
     * let socket = UdpSocket.bind("127.0.0.1:0".parse()?)?;
     * if socket.ttl()? < 255 (
     *     socket.setTtl(255)?;
     * )
     *
     * assertEq(socket.ttl()?, 255);
     * #
     * #    Ok(())
     * # )
     * ```kotlin
     */
    public open fun setTtl(ttl: UInt): Result<Unit, Error> = this.inner.deref().setTtl(ttl)

    // Miri doesn't support UDP sockets.

    /**
     * Gets the value of the `IP_TTL` option for this socket.
     *
     * For more information about this option, see [`setTtl`][link].
     *
     * [link]: #method.setTtl
     *
     * # Examples
     *
     * # use std.error.Error;
     * #
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio.net.UdpSocket;
     *
     * let socket = UdpSocket.bind("127.0.0.1:0".parse()?)?;
     * socket.setTtl(255)?;
     *
     * assertEq(socket.ttl()?, 255);
     * #
     * #    Ok(())
     * # )
     * ```kotlin
     */
    public open fun ttl(): Result<UInt, Error> = this.inner.deref().ttl()

    /**
     * Executes an operation of the `IP_ADD_MEMBERSHIP` type.
     *
     * This function specifies a new multicast group for this socket to join.
     * The address must be a valid multicast address, and `interface` is the
     * address of the local interface with which the system should join the
     * multicast group. If it's equal to `INADDR_ANY` then an appropriate
     * interface is chosen by the system.
     */
    public open fun joinMulticastV4(multiaddr: Ipv4Addr, iface: Ipv4Addr): Result<Unit, Error> = this.inner.deref().joinMulticastV4(multiaddr, iface)

    /**
     * Executes an operation of the `IPV6_ADD_MEMBERSHIP` type.
     *
     * This function specifies a new multicast group for this socket to join.
     * The address must be a valid multicast address, and `interface` is the
     * index of the interface to join/leave (or 0 to indicate any interface).
     */
    public open fun joinMulticastV6(multiaddr: Ipv6Addr, iface: UInt): Result<Unit, Error> = this.inner.deref().joinMulticastV6(multiaddr, iface)

    /**
     * Executes an operation of the `IP_DROP_MEMBERSHIP` type.
     *
     * For more information about this option, see
     * [`joinMulticastV4`][link].
     *
     * [link]: #method.joinMulticastV4
     */
    public open fun leaveMulticastV4(multiaddr: Ipv4Addr, iface: Ipv4Addr): Result<Unit, Error> = this.inner.deref().leaveMulticastV4(multiaddr, iface)

    /**
     * Executes an operation of the `IPV6_DROP_MEMBERSHIP` type.
     *
     * For more information about this option, see
     * [`joinMulticastV6`][link].
     *
     * [link]: #method.joinMulticastV6
     */
    public open fun leaveMulticastV6(multiaddr: Ipv6Addr, iface: UInt): Result<Unit, Error> = this.inner.deref().leaveMulticastV6(multiaddr, iface)

    /**
     * Get the value of the `IPV6_V6ONLY` option on this socket.
     */
    public open fun onlyV6(): Result<Boolean, Error> = io.github.kotlinmania.mio.sys.windows.udp.onlyV6(this.inner.deref())

    /**
     * Get the value of the `SO_ERROR` option on this socket.
     *
     * This will retrieve the stored error in the underlying socket, clearing
     * the field in the process. This can be useful for checking errors between
     * calls.
     */
    public open fun takeError(): Result<Error?, Error> = this.inner.deref().takeError()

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
     * use mio.net.UdpSocket;
     *
     * let address = "127.0.0.1:8080".parse().unwrap();
     * let dgram = UdpSocket.bind(address)?;
     *
     * // Wait until the dgram is readable...
     *
     * // Read from the dgram using a direct libc call, of course the
     * // `io.Read` implementation would be easier to use.
     * let mut buf = [0; 512];
     * let n = dgram.tryIo(|| (
     *     let bufPtr = buf as *mut _ as *mut _;
     *     @cfg(unix)
     *     let res = unchecked ( libc.recv(dgram.asRawFd(), bufPtr, buf.len(), 0) );
     *     @cfg(windows)
     *     let res = unchecked ( libc.recvfrom(dgram.asRawSocket() as Int, bufPtr, buf.len() as i32, 0, std.ptr.nullMut(), std.ptr.nullMut()) );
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

    public open fun intoRawSocket(): RawSocket = this.inner.intoInner().intoRawSocket()

    public open fun asRawSocket(): RawSocket = this.inner.deref().asRawSocket()

    public open fun asSocket(): BorrowedSocket = this.inner.deref().asSocket()

    public companion object {
        public operator fun invoke(
            inner: IoSource<io.github.kotlinmania.rustlang.core.net.UdpSocket>,
        ): UdpSocket = UdpSocket(
            innerCtorArg = inner,
        )

        // Miri doesn't support UDP sockets.

        /**
         * Creates a UDP socket from the given address.
         *
         * # Examples
         *
         * # use std.error.Error;
         * #
         * # fn main() -> Result<(), Holder<dynamic Error>> (
         * use mio.net.UdpSocket;
         *
         * // We must bind it to an open address.
         * let socket = match UdpSocket.bind("127.0.0.1:0".parse()?) (
         *     Ok(newSocket) => newSocket,
         *     Err(fail) => (
         *         // We panic here, but you could try to bind it again on another address.
         *         panic("Failed to bind socket. (:?)", fail);
         *     )
         * );
         *
         * // Our socket was created, but we should not use it before checking it's readiness.
         * #    drop(socket); // Silence unused variable warning.
         * #    Ok(())
         * # )
         * ```kotlin
         */
        public fun bind(addr: SocketAddr): Result<UdpSocket, Error> = io.github.kotlinmania.mio.sys.windows.udp.bind(addr).map({ UdpSocket.fromStd(it) })

        /**
         * Creates a new `UdpSocket` from a standard `net.UdpSocket`.
         *
         * This function is intended to be used to wrap a UDP socket from the
         * standard library in the Mio equivalent. The conversion assumes nothing
         * about the underlying socket; it is left up to the user to set it in
         * non-blocking mode.
         */
        public fun fromStd(socket: io.github.kotlinmania.rustlang.core.net.UdpSocket): UdpSocket = UdpSocket(inner = IoSource.new(socket))

        /**
         * Converts a `RawSocket` to a `UdpSocket`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun fromRawSocket(socket: RawSocket): UdpSocket = UdpSocket.fromStd(FromRawSocket.fromRawSocket(socket))

        /**
         * Converts a `RawSocket` to a `UdpSocket`.
         *
         * # Notes
         *
         * The caller is responsible for ensuring that the socket is in
         * non-blocking mode.
         */
        public fun from(socket: OwnedSocket): UdpSocket = UdpSocket.fromStd(From.from(socket))
    }
}

public fun fromOwnedSocket(udpSocket: UdpSocket): OwnedSocket = OwnedSocket.from(udpSocket.inner.intoInner())

public fun fromUdpSocket(socket: UdpSocket): io.github.kotlinmania.rustlang.core.net.UdpSocket {
    // Safety: This is safe since we are extracting the raw fd from a well-constructed
    // mio.net.UdpSocket which ensures that we actually pass in a valid file
    // descriptor/socket
    return run {
        io.github.kotlinmania.rustlang.core.net.UdpSocket.fromRawSocket(socket.intoRawSocket())
    }
}
