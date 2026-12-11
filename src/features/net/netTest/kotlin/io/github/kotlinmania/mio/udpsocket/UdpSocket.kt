// port-lint: tests tests/udp_socket.rs
package io.github.kotlinmania.mio.udpsocket

import io.github.kotlinmania.log.debug
import io.github.kotlinmania.log.info
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.*
import io.github.kotlinmania.mio.net.udp.UdpSocket
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.udpsocket.util.ExpectEvent
import io.github.kotlinmania.mio.udpsocket.util.anyLocalAddress
import io.github.kotlinmania.mio.udpsocket.util.anyLocalIpv6Address
import io.github.kotlinmania.mio.udpsocket.util.assertError
import io.github.kotlinmania.mio.udpsocket.util.assertSend
import io.github.kotlinmania.mio.udpsocket.util.assertSocketCloseOnExec
import io.github.kotlinmania.mio.udpsocket.util.assertSocketNonBlocking
import io.github.kotlinmania.mio.udpsocket.util.assertSync
import io.github.kotlinmania.mio.udpsocket.util.assertWouldBlock
import io.github.kotlinmania.mio.udpsocket.util.expectEvents
import io.github.kotlinmania.mio.udpsocket.util.expectNoEvents
import io.github.kotlinmania.mio.udpsocket.util.init
import io.github.kotlinmania.mio.udpsocket.util.initWithPoll
import io.github.kotlinmania.mio.util.checkedWrite
import io.github.kotlinmania.mio.util.expectRead
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.str.fromUtf8
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle

public val DATA1: List<UByte> = "Hello world!".encodeToByteArray().map { it.toUByte() }

public val DATA2: List<UByte> = "Hello mars!".encodeToByteArray().map { it.toUByte() }

public val LISTENER: Token = Token(0)

public val SENDER: Token = Token(1)

public val ID1: Token = Token(2)

public val ID2: Token = Token(3)

public val ID3: Token = Token(4)

internal fun smokeTestUnconnectedUdpSocket(socket1: UdpSocket, socket2: UdpSocket) {
    var (poll, events) = initWithPoll()
    assertSocketNonBlocking(socket1)
    assertSocketCloseOnExec(socket1)
    assertSocketNonBlocking(socket2)
    assertSocketCloseOnExec(socket2)
    val address1 = socket1.localAddr().unwrap()
    val address2 = socket2.localAddr().unwrap()
    poll.registry().register(socket1, ID1, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
    poll.registry().register(socket2, ID2, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(20) { 0 }
    assertWouldBlock(socket1.peekFrom(buf))
    assertWouldBlock(socket1.recvFrom(buf))
    checkedWrite(socket1.sendTo(DATA1, address2))
    checkedWrite(socket2.sendTo(DATA2, address1))
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE), ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    run {
        expectRead(socket1.peekFrom(buf), DATA2, address2)
        expectRead(socket2.peekFrom(buf), DATA1, address1)
    }
    expectRead(socket1.recvFrom(buf), DATA2, address2)
    expectRead(socket2.recvFrom(buf), DATA1, address1)
    check(socket1.takeError().unwrap() == null)
    check(socket2.takeError().unwrap() == null)
}

internal fun smokeTestConnectedUdpSocket(socket1: UdpSocket, socket2: UdpSocket) {
    var (poll, events) = initWithPoll()
    assertSocketNonBlocking(socket1)
    assertSocketCloseOnExec(socket1)
    assertSocketNonBlocking(socket2)
    assertSocketCloseOnExec(socket2)
    poll.registry().register(socket1, ID1, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
    poll.registry().register(socket2, ID2, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(20) { 0 }
    assertWouldBlock(socket1.peek(buf))
    assertWouldBlock(socket1.recv(buf))
    checkedWrite(socket1.send(DATA1))
    checkedWrite(socket2.send(DATA2))
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE), ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf1 = MutableList(20) { 0 }
    run {
        expectRead(socket1.peek(buf1), DATA2)
        expectRead(socket2.peek(buf1), DATA1)
    }
    expectRead(socket1.recv(buf1), DATA2)
    expectRead(socket2.recv(buf1), DATA1)
    check(socket1.takeError().unwrap() == null)
    check(socket2.takeError().unwrap() == null)
}

/**
 * Sends `nPackets` packets to `address`, over UDP, after the `barrier` is
 * waited (before each send) on in another thread.
 */
internal fun sendPackets(address: SocketAddr, nPackets: Int, barrier: Barrier): JoinHandle<Unit> =
    spawn({
        val socket = io.github.kotlinmania.rustlang.std.net.UdpSocket.bind(anyLocalAddress()).unwrap()
        for (unused in 0 until nPackets) {
            barrier.wait()
            checkedWrite(socket.sendTo(DATA1, address))
        }
    })

public open class UdpHandlerSendRecv internal constructor(
    public var tx: UdpSocket,
    public var rx: UdpSocket,
    public var msg: String,
    bufCtorArg: Vec<UByte, Global>,
    rxBufCtorArg: Vec<UByte, Global>,
    public var connected: Boolean,
    public var shutdown: Boolean,
) {
    public var buf: Vec<UByte, Global> = bufCtorArg
        internal set

    public var rxBuf: Vec<UByte, Global> = rxBufCtorArg
        internal set

    public companion object {
        public operator fun invoke(
            tx: UdpSocket,
            rx: UdpSocket,
            msg: String,
            buf: Vec<UByte, Global>,
            rxBuf: Vec<UByte, Global>,
            connected: Boolean,
            shutdown: Boolean,
        ): UdpHandlerSendRecv = UdpHandlerSendRecv(
            tx = tx,
            rx = rx,
            msg = msg,
            bufCtorArg = buf,
            rxBufCtorArg = rxBuf,
            connected = connected,
            shutdown = shutdown,
        )

        public fun new(tx: UdpSocket, rx: UdpSocket, connected: Boolean, msg: String): UdpHandlerSendRecv = UdpHandlerSendRecv(tx = tx, rx = rx, msg = msg, buf = Vec.from((msg.encodeToByteArray().map { it.toUByte() })), rxBuf = Vec.fromElem(0u.toUByte(), 1024, PrimitiveLayouts.U8), connected = connected, shutdown = false)
    }
}

internal fun sendRecvUdp(tx: UdpSocket, rx: UdpSocket, connected: Boolean) {
    init()
    debug("Starting TEST_UDP_SOCKETS")
    val poll = Poll.new().unwrap()
    // ensure that the sockets are non-blocking
    val buf = MutableList(128) { 0 }
    assertWouldBlock(rx.recvFrom(buf))
    info("Registering SENDER")
    poll.registry().register(tx, SENDER, Interest.WRITABLE).unwrap()
    info("Registering LISTENER")
    poll.registry().register(rx, LISTENER, Interest.READABLE).unwrap()
    val events = Events.withCapacity(1024)
    info("Starting event loop to test with...")
    val handler = UdpHandlerSendRecv.new(tx, rx, connected, "hello world")
    while (!handler.shutdown) {
        poll.poll(events, null).unwrap()
        for (event in events) {
            if (event.isReadable()) {
                if (event.token() != null) {
                    debug("We are receiving a datagram now...")
                    val cnt =
                        if (!handler.connected) {
                            handler.rx.recvFrom(handler.rxBuf).unwrap().first
                        } else {
                            handler.rx.recv(handler.rxBuf).unwrap()
                        }
                    handler.rxBuf.setLen(cnt)
                    check(fromUtf8(handler.rxBuf.asRef()).unwrap() == handler.msg)
                    handler.shutdown = true
                }
            }
            if (event.isWritable()) {
                if (event.token() != null) {
                    val cnt1 =
                        if (!handler.connected) {
                            val addr = handler.rx.localAddr().unwrap()
                            handler.tx.sendTo(handler.buf, addr).unwrap()
                        } else {
                            handler.tx.send(handler.buf).unwrap()
                        }
                    // Advance the buffer.
                    drop(handler.buf.drain(run { val rEnd: Int = cnt1; object : RangeBounds<Int> { override fun startBound(): Bound<Int> = Bound.Unbounded(); override fun endBound(): Bound<Int> = Bound.Excluded(rEnd) } }))
                }
            }
        }
    }
}

/**
 * Returns the sender and the receiver
 */
internal fun connectedSockets(): Pair<UdpSocket, UdpSocket> {
    val tx = UdpSocket.bind(anyLocalAddress()).unwrap()
    val rx = UdpSocket.bind(anyLocalAddress()).unwrap()
    val txAddr = tx.localAddr().unwrap()
    val rxAddr = rx.localAddr().unwrap()
    check(tx.connect(rxAddr).isOk())
    check(rx.connect(txAddr).isOk())
    return Pair(tx, rx)
}

public open class UdpHandler internal constructor(
    public var tx: UdpSocket,
    public var rx: UdpSocket,
    public var msg: String,
    bufCtorArg: Vec<UByte, Global>,
    rxBufCtorArg: Vec<UByte, Global>,
    public var localhost: IpAddr,
    public var shutdown: Boolean,
) {
    public var buf: Vec<UByte, Global> = bufCtorArg
        internal set

    public var rxBuf: Vec<UByte, Global> = rxBufCtorArg
        internal set

    public open fun handleRead(arg0: Registry, token: Token) {
        if (token != null) {
            debug("We are receiving a datagram now...")
            this.rxBuf.setLen(this.rxBuf.capacity())
            when (val matchVal = this.rx.recvFrom(this.rxBuf)) {
                is Result.Ok -> {
                    val okValueVal = matchVal.okValue()
                    val cnt = okValueVal.first
                    val addr = okValueVal.second
                    this.rxBuf.setLen(cnt)
                    check(addr.ip() == this.localhost)
                }
                else -> {
                    val res = matchVal
                    error("unexpected result: $res")
                }
            }
            check(fromUtf8(this.rxBuf.asSlice()).unwrap() == this.msg)
            this.shutdown = true
        }
    }

    public open fun handleWrite(arg0: Registry, token: Token) {
        if (token != null) {
            val addr = this.rx.localAddr().unwrap()
            val cnt = this.tx.sendTo(this.buf.asRef(), addr).unwrap()
            this.buf.drain(run { val rEnd: Int = cnt; object : RangeBounds<Int> { override fun startBound(): Bound<Int> = Bound.Unbounded(); override fun endBound(): Bound<Int> = Bound.Excluded(rEnd) } })
        }
    }

    public companion object {
        public operator fun invoke(
            tx: UdpSocket,
            rx: UdpSocket,
            msg: String,
            buf: Vec<UByte, Global>,
            rxBuf: Vec<UByte, Global>,
            localhost: IpAddr,
            shutdown: Boolean,
        ): UdpHandler = UdpHandler(
            tx = tx,
            rx = rx,
            msg = msg,
            bufCtorArg = buf,
            rxBufCtorArg = rxBuf,
            localhost = localhost,
            shutdown = shutdown,
        )

        public fun new(tx: UdpSocket, rx: UdpSocket, msg: String): UdpHandler {
            val sock = UdpSocket.bind(anyLocalAddress()).unwrap()
            return UdpHandler(tx = tx, rx = rx, msg = msg, buf = Vec.from((msg.encodeToByteArray().map { it.toUByte() })), rxBuf = Vec.withCapacity<UByte>(1024, PrimitiveLayouts.U8), localhost = sock.localAddr().unwrap().ip(), shutdown = false)
        }
    }
}

public class UdpSocketTests {
    @kotlin.test.Test
    public fun assertSize() {
        // Without debug assertions enabled `TcpListener`, `TcpStream` and
        // `UdpSocket` should have the same size as the system specific socket, i.e.
        // just a file descriptor on Unix platforms.
        check(sizeOf<UdpSocket>(typeLayoutT = NativeHandleTypeLayout<UdpSocket>()) == sizeOf<io.github.kotlinmania.rustlang.std.net.UdpSocket>(typeLayoutT = NativeHandleTypeLayout<io.github.kotlinmania.rustlang.std.net.UdpSocket>()))
    }

    @kotlin.test.Test
    public fun emptyDatagram() {
        val EMPTY: List<UByte> = "".encodeToByteArray().map { it.toUByte() }
        var (poll, events) = initWithPoll()
        val s1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val s2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        poll.registry().register(s1, ID1, Interest.WRITABLE).unwrap()
        poll.registry().register(s2, ID2, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(s1.sendTo(EMPTY, s2.localAddr().unwrap()))
        val buf = MutableList(10) { 0 }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        expectRead(s2.recvFrom(buf), EMPTY, s1.localAddr().unwrap())
    }

    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<UdpSocket>()
        assertSync<UdpSocket>()
    }

    @kotlin.test.Test
    public fun unconnectedUdpSocketIpv4() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        smokeTestUnconnectedUdpSocket(socket1, socket2)
    }

    @kotlin.test.Test
    public fun unconnectedUdpSocketIpv6() {
        val socket1 = UdpSocket.bind(anyLocalIpv6Address()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalIpv6Address()).unwrap()
        smokeTestUnconnectedUdpSocket(socket1, socket2)
    }

    @kotlin.test.Test
    public fun unconnectedUdpSocketStd() {
        val socket1 = io.github.kotlinmania.rustlang.std.net.UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = io.github.kotlinmania.rustlang.std.net.UdpSocket.bind(anyLocalAddress()).unwrap()
        // `std.net.UdpSocket`s are blocking by default, so make sure they are
        // in non-blocking mode before wrapping in a Mio equivalent.
        socket1.setNonblocking(true).unwrap()
        socket2.setNonblocking(true).unwrap()
        val socket11 = UdpSocket.fromStd(socket1)
        val socket21 = UdpSocket.fromStd(socket2)
        smokeTestUnconnectedUdpSocket(socket11, socket21)
    }

    @kotlin.test.Test
    public fun setGetTtl() {
        // set TTL, get TTL, make sure it has the expected value
        val TTL: UInt = 10u
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.setTtl(TTL).unwrap()
        check(socket1.ttl().unwrap() == TTL)
        check(socket1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getTtlWithoutPreviousSet() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        // expect a get TTL to work w/o any previous setTtl
        socket1.ttl().expect("unable to get TTL for UDP socket")
    }

    @kotlin.test.Test
    public fun setGetBroadcast() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.setBroadcast(true).unwrap()
        check(socket1.broadcast().unwrap())
        socket1.setBroadcast(false).unwrap()
        check(!socket1.broadcast().unwrap())
        check(socket1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getBroadcastWithoutPreviousSet() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.broadcast().expect("unable to get broadcast for UDP socket")
    }

    @kotlin.test.Test
    public fun setGetMulticastLoopV4() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.setMulticastLoopV4(true).unwrap()
        check(socket1.multicastLoopV4().unwrap())
        socket1.setMulticastLoopV4(false).unwrap()
        check(!socket1.multicastLoopV4().unwrap())
        check(socket1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getMulticastLoopV4WithoutPreviousSet() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.multicastLoopV4().expect("unable to get multicast_loop_v4 for UDP socket")
    }

    @kotlin.test.Test
    public fun setGetMulticastTtlV4() {
        val TTL: UInt = 10u
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.setMulticastTtlV4(TTL).unwrap()
        check(socket1.multicastTtlV4().unwrap() == TTL)
        check(socket1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getMulticastTtlV4WithoutPreviousSet() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        socket1.multicastTtlV4().expect("unable to get multicast_ttl_v4 for UDP socket")
    }

    @kotlin.test.Test
    public fun setGetMulticastLoopV6() {
        val socket1 = UdpSocket.bind(anyLocalIpv6Address()).unwrap()
        socket1.setMulticastLoopV6(true).unwrap()
        check(socket1.multicastLoopV6().unwrap())
        socket1.setMulticastLoopV6(false).unwrap()
        check(!socket1.multicastLoopV6().unwrap())
        check(socket1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getMulticastLoopV6WithoutPreviousSet() {
        val socket1 = UdpSocket.bind(anyLocalIpv6Address()).unwrap()
        socket1.multicastLoopV6().expect("unable to get multicast_loop_v6 for UDP socket")
    }

    @kotlin.test.Test
    public fun connectedUdpSocketIpv4() {
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        socket1.connect(address2).unwrap()
        socket2.connect(address1).unwrap()
        smokeTestConnectedUdpSocket(socket1, socket2)
    }

    @kotlin.test.Test
    public fun connectedUdpSocketIpv6() {
        val socket1 = UdpSocket.bind(anyLocalIpv6Address()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val socket2 = UdpSocket.bind(anyLocalIpv6Address()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        socket1.connect(address2).unwrap()
        socket2.connect(address1).unwrap()
        smokeTestConnectedUdpSocket(socket1, socket2)
    }

    @kotlin.test.Test
    public fun connectedUdpSocketStd() {
        val socket1 = io.github.kotlinmania.rustlang.std.net.UdpSocket.bind(anyLocalAddress()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val socket2 = io.github.kotlinmania.rustlang.std.net.UdpSocket.bind(anyLocalAddress()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        socket1.connect(address2).unwrap()
        socket2.connect(address1).unwrap()
        // `std.net.UdpSocket`s are blocking by default, so make sure they are
        // in non-blocking mode before wrapping in a Mio equivalent.
        socket1.setNonblocking(true).unwrap()
        socket2.setNonblocking(true).unwrap()
        val socket11 = UdpSocket.fromStd(socket1)
        val socket21 = UdpSocket.fromStd(socket2)
        smokeTestConnectedUdpSocket(socket11, socket21)
    }

    @kotlin.test.Test
    public fun reconnectUdpSocketSending() {
        var (poll, events) = initWithPoll()
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket3 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val address2 = socket2.localAddr().unwrap()
        val address3 = socket3.localAddr().unwrap()
        socket1.connect(address2).unwrap()
        socket2.connect(address1).unwrap()
        socket3.connect(address1).unwrap()
        poll.registry().register(socket1, ID1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        poll.registry().register(socket2, ID2, Interest.READABLE).unwrap()
        poll.registry().register(socket3, ID3, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(socket1.send(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        expectRead(socket2.recv(buf), DATA1)
        socket1.connect(address3).unwrap()
        checkedWrite(socket1.send(DATA2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID3, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        expectRead(socket3.recv(buf), DATA2)
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
        check(socket3.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun reconnectUdpSocketReceiving() {
        var (poll, events) = initWithPoll()
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket3 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val address2 = socket2.localAddr().unwrap()
        val address3 = socket3.localAddr().unwrap()
        socket1.connect(address2).unwrap()
        socket2.connect(address1).unwrap()
        socket3.connect(address1).unwrap()
        poll.registry().register(socket1, ID1, Interest.READABLE).unwrap()
        poll.registry().register(socket2, ID2, Interest.WRITABLE).unwrap()
        poll.registry().register(socket3, ID3, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.WRITABLE), ExpectEvent.new(ID3, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(socket2.send(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        expectRead(socket1.recv(buf), DATA1)
        // this will reregister socket1 resetting the interests
        assertWouldBlock(socket1.recv(buf))
        socket1.connect(address3).unwrap()
        checkedWrite(socket3.send(DATA2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Read all data.
        // On Windows, reading part of data returns error WSAEMSGSIZE (10040).
        expectRead(socket1.recv(buf), DATA2)
        // this will reregister socket1 resetting the interests
        assertWouldBlock(socket1.recv(buf))
        // Now connect back to socket 2.
        socket1.connect(address2).unwrap()
        checkedWrite(socket2.send(DATA2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        expectRead(socket1.recv(buf), DATA2)
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
        check(socket3.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun unconnectedUdpSocketConnectedMethods() {
        var (poll, events) = initWithPoll()
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        poll.registry().register(socket1, ID1, Interest.WRITABLE).unwrap()
        poll.registry().register(socket2, ID2, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Socket is unconnected, but we're using an connected method.
        if (true) {
            assertError(socket1.send(DATA1), "address required")
        }
        if (false) {
            assertError(socket1.send(DATA1), "(os error 10057)")
        }
        // Now send some actual data.
        checkedWrite(socket1.sendTo(DATA1, address2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Receive methods don't require the socket to be connected, you just won't
        // know the sender.
        val buf = MutableList(20) { 0 }
        expectRead(socket2.peek(buf), DATA1)
        expectRead(socket2.recv(buf), DATA1)
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun connectedUdpSocketUnconnectedMethods() {
        var (poll, events) = initWithPoll()
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket3 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        val address3 = socket3.localAddr().unwrap()
        socket1.connect(address3).unwrap()
        socket3.connect(address2).unwrap()
        poll.registry().register(socket1, ID1, Interest.WRITABLE).unwrap()
        poll.registry().register(socket2, ID2, Interest.WRITABLE).unwrap()
        poll.registry().register(socket3, ID3, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Can't use `sendTo`.
        // Linux (and Android) and GNU/Hurd Windows actually allow `sendTo` even if the
        // socket is connected.
        assertError(socket1.sendTo(DATA1, address2), "already connected")
        assertError(socket1.sendTo(DATA1, address2), "Socket is connected")
        // Even if the address is the same.
        assertError(socket1.sendTo(DATA1, address3), "already connected")
        assertError(socket1.sendTo(DATA1, address3), "Socket is connected")
        checkedWrite(socket2.sendTo(DATA2, address3))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID3, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        expectRead(socket3.peekFrom(buf), DATA2, address2)
        expectRead(socket3.recvFrom(buf), DATA2, address2)
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
        check(socket3.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun udpSocketRawFd() {
        init()
        val socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address = socket.localAddr().unwrap()
        val rawFd1 = socket.asRawFd()
        val rawFd2 = socket.intoRawFd()
        check(rawFd1 == rawFd2)
        val socket1 = UdpSocket.fromRawFd(rawFd2)
        check(socket1.asRawFd() == rawFd1)
        check(socket1.localAddr().unwrap() == address)
    }

    @kotlin.test.Test
    public fun udpSocketRegister() {
        var (poll, events) = initWithPoll()
        val socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        poll.registry().register(socket, ID1, Interest.READABLE).expect("unable to register UDP socket")
        expectNoEvents(poll, events)
        // NOTE: more tests are done in the smoke tests above.
    }

    @kotlin.test.Test
    public fun udpSocketReregister() {
        var (poll, events) = initWithPoll()
        val socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address = socket.localAddr().unwrap()
        val barrier = Barrier.new(2)
        val threadHandle = sendPackets(address, 1, barrier.clone())
        poll.registry().register(socket, ID1, Interest.WRITABLE).unwrap()
        // Let the first packet be send.
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        poll.registry().reregister(socket, ID2, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        expectRead(socket.recvFrom(buf), DATA1, anywhere)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun udpSocketNoEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        val socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address = socket.localAddr().unwrap()
        val barrier = Barrier.new(2)
        val threadHandle = sendPackets(address, 1, barrier.clone())
        poll.registry().register(socket, ID1, Interest.READABLE).unwrap()
        // Let the packet be send.
        barrier.wait()
        poll.registry().deregister(socket).unwrap()
        expectNoEvents(poll, events)
        // But we do expect a packet to be send.
        val buf = MutableList(20) { 0 }
        expectRead(socket.recvFrom(buf), DATA1, anywhere)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun udpSocket() {
        init()
        val tx = UdpSocket.bind(anyLocalAddress()).unwrap()
        val rx = UdpSocket.bind(anyLocalAddress()).unwrap()
        sendRecvUdp(tx, rx, false)
    }

    @kotlin.test.Test
    public fun udpSocketSendRecv() {
        init()
        val (tx, rx) = connectedSockets()
        sendRecvUdp(tx, rx, true)
    }

    @kotlin.test.Test
    public fun udpSocketDiscard() {
        init()
        val tx = UdpSocket.bind(anyLocalAddress()).unwrap()
        val rx = UdpSocket.bind(anyLocalAddress()).unwrap()
        val udpOutside = UdpSocket.bind(anyLocalAddress()).unwrap()
        val txAddr = tx.localAddr().unwrap()
        val rxAddr = rx.localAddr().unwrap()
        check(tx.connect(rxAddr).isOk())
        check(udpOutside.connect(rxAddr).isOk())
        check(rx.connect(txAddr).isOk())
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(1024)
        poll.registry().register(udpOutside, ID1, Interest.WRITABLE).unwrap()
        // Fresh sockets are not guaranteed by POSIX to be immediately writable (and
        // aren't always on WASI), so we need to wait briefly for writability here:
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(udpOutside.send("hello world".encodeToByteArray()))
        poll.registry().register(rx, LISTENER, Interest.READABLE).unwrap()
        poll.registry().register(tx, SENDER, Interest.WRITABLE).unwrap()
        poll.poll(events, Duration.fromSecs(5uL)).unwrap()
        for (event in events) {
            if (event.isReadable()) {
                if (event.token() != null) {
                    error("Expected to no receive a packet but got something")
                }
            }
        }
    }

    // Note: This doesn't pass on android 64bit CI...
    // Figure out why!
    @kotlin.test.Test
    public fun multicast() {
        init()
        debug("Starting TEST_UDP_CONNECTIONLESS")
        val poll = Poll.new().unwrap()
        val tx = UdpSocket.bind(anyLocalAddress()).unwrap()
        val rx = UdpSocket.bind(anyLocalAddress()).unwrap()
        info("Joining group 227.1.1.100")
        val any = "0.0.0.0".parse().unwrap()
        rx.joinMulticastV4("227.1.1.100".parse().unwrap(), any).unwrap()
        info("Joining group 227.1.1.101")
        rx.joinMulticastV4("227.1.1.101".parse().unwrap(), any).unwrap()
        info("Registering SENDER")
        poll.registry().register(tx, SENDER, Interest.WRITABLE).unwrap()
        info("Registering LISTENER")
        poll.registry().register(rx, LISTENER, Interest.READABLE).unwrap()
        val events = Events.withCapacity(1024)
        val handler = UdpHandler.new(tx, rx, "hello world")
        info("Starting event loop to test with...")
        while (!handler.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.isReadable()) {
                    handler.handleRead(poll.registry(), event.token())
                }
                if (event.isWritable()) {
                    handler.handleWrite(poll.registry(), event.token())
                }
            }
        }
    }

    @kotlin.test.Test
    public fun etBehaviorRecv() {
        var (poll, events) = initWithPoll()
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        poll.registry().register(socket1, ID1, Interest.WRITABLE).expect("unable to register UDP socket")
        poll.registry().register(socket2, ID2, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        socket1.connect(address2).unwrap()
        val buf = MutableList(20) { 0 }
        checkedWrite(socket1.send(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        expectRead(socket2.recv(buf), DATA1)
        // this will reregister the socket2, resetting the interests
        assertWouldBlock(socket2.recv(buf))
        checkedWrite(socket1.send(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf1 = MutableList(20) { 0 }
        expectRead(socket2.recv(buf1), DATA1)
    }

    @kotlin.test.Test
    public fun etBehaviorRecvFrom() {
        var (poll, events) = initWithPoll()
        val socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val address2 = socket2.localAddr().unwrap()
        poll.registry().register(socket1, ID1, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
        poll.registry().register(socket2, ID2, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(socket1.sendTo(DATA1, address2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        expectRead(socket2.recvFrom(buf), DATA1, address1)
        // this will reregister the socket2, resetting the interests
        assertWouldBlock(socket2.recvFrom(buf))
        checkedWrite(socket1.sendTo(DATA1, address2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        expectRead(socket2.recvFrom(buf), DATA1, address1)
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
    }
}
