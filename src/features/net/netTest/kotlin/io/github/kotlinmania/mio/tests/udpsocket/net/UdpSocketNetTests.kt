// port-lint: tests tests/udp_socket.rs
package io.github.kotlinmania.mio.tests.udpsocket.net

import io.github.kotlinmania.envlogger.tryInit
import io.github.kotlinmania.libc.fuchsia.F_GETFL
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOL_SOCKET
import io.github.kotlinmania.libc.fuchsia.SO_LINGER
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.setsockopt
import io.github.kotlinmania.libc.unix.bsd.apple.SO_LINGER_SEC
import io.github.kotlinmania.log.debug
import io.github.kotlinmania.log.error
import io.github.kotlinmania.log.info
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.net.udp.UdpSocket
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.parser.fromStrSocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ops.bit.BitOr
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.asRef
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.str.fromUtf8
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.os.fd.AsRawFd
import io.github.kotlinmania.rustlang.std.os.fd.FromRawFd
import io.github.kotlinmania.rustlang.std.os.fd.IntoRawFd
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.Linger
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCKET_ERROR

public fun init() {
    val INIT: Once = Once.new()
    INIT.callOnce({
        tryInit().expect("unable to initialise logger")
        // Each test is run in a sandbox on WASI (and `tempDir`
        // doesn't work as of this writing, anyway), so no need to
        // clean up here.
        run {
            // Remove all temporary files from previous test runs.
            val dir = tempDir()
            removeDirAll(dir)
            createDirAll(dir).expect("unable to create temporary directory")
        }
    })
}

public fun initWithPoll(): Pair<Poll, Events> {
    init()
    val poll = Poll.new().expect("unable to create Poll instance")
    val events = Events.withCapacity(16)
    return Pair(poll, events)
}

public fun <T> assertSync() {}

public fun <T> assertSend() {}

/**
 * An event that is expected to show up when `Poll` is polled, see
 * `expectEvents`.
 */
public open class ExpectEvent(public var token: Token, public var readiness: Readiness) {
    override fun toString(): String = "ExpectEvent(token=$token, readiness=$readiness)"

    public open fun matches(event: Event): Boolean {
        return event.token() == this.token && this.readiness.matches(event)
    }

    public companion object {
        public fun new(token: Token, readiness: Readiness): ExpectEvent {
            return ExpectEvent(token = token, readiness = readiness)
        }
    }
}

public open class Readiness(public var value: Int) : BitOr<Readiness, Readiness> {
    public var field0: Int
        get() = value
        set(v) {
            value = v
        }

    override fun toString(): String = "Readiness(value=$value)"

    public open fun matches(event: Event): Boolean {
        // If we expect a readiness then also match on the event.
        // In maths terms that is p -> q, which is the same  as !p || q.
        return (!this.isMatch(READABLE) || event.isReadable()) && (!this.isMatch(WRITABLE) || event.isWritable()) && (!this.isMatch(AIO) || event.isAio()) && (!this.isMatch(LIO) || event.isLio()) && (!this.isMatch(ERROR) || event.isError()) && (!this.isMatch(READ_CLOSED) || event.isReadClosed()) && (!this.isMatch(WRITE_CLOSED) || event.isWriteClosed()) && (!this.isMatch(PRIORITY) || event.isPriority())
    }

    /**
     * Usage: `self.is(READABLE)`.
     */
    public open fun isMatch(value: Int): Boolean {
        return this.value and value != 0
    }

    public override fun bitor(rhs: Readiness): Readiness {
        return Readiness(this.value or rhs.value)
    }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Readiness> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Readiness",
                    fields = listOf(
                        FieldSpec("value", 4L, 4L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Readiness(
                        (PrimitiveLayouts.USIZE32).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.USIZE32).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<Readiness> = TYPE_LAYOUT

        public val READABLE: Readiness
            get() = Readiness(READABLE)

        public val WRITABLE: Readiness
            get() = Readiness(WRITABLE)

        public val AIO: Readiness
            get() = Readiness(AIO)

        public val LIO: Readiness
            get() = Readiness(LIO)

        public val ERROR: Readiness
            get() = Readiness(ERROR)

        public val READ_CLOSED: Readiness
            get() = Readiness(READ_CLOSED)

        public val WRITE_CLOSED: Readiness
            get() = Readiness(WRITE_CLOSED)

        public val PRIORITY: Readiness
            get() = Readiness(PRIORITY)

        public fun from(interests: Interest): Readiness {
            var readiness = Readiness(0)
            if (interests.isReadable()) {
                readiness.value = readiness.value or READABLE
            }
            if (interests.isWritable()) {
                readiness.value = readiness.value or WRITABLE
            }
            if (interests.isAio()) {
                readiness.value = readiness.value or AIO
            }
            if (interests.isLio()) {
                readiness.value = readiness.value or LIO
            }
            return readiness
        }
    }
}

public val READABLE: Int = 0x1

public val WRITABLE: Int = 0x2

public val AIO: Int = 0x4

public val LIO: Int = 0x8

public val ERROR: Int = 0x10

public val READ_CLOSED: Int = 0x20

public val WRITE_CLOSED: Int = 0x40

public val PRIORITY: Int = 0x80

public fun expectEvents(poll: Poll, events: Events, expected: Vec<ExpectEvent, Global>) {
    // In a lot of calls we expect more then one event, but it could be that
    // poll returns the first event only in a single call. To be a bit more
    // lenient we'll poll a couple of times.
    for (unused in 0 until 3) {
        poll.poll(events, Duration.fromMillis(500uL)).expect("unable to poll")
        for (event in events.iter()) {
            val index = expected.indexOfFirst({ expected1 -> expected1.matches(event) }).takeIf { it >= 0 }
            if (index != null) {
                val index1 = index
                expected.swapRemove(index1)
            } else {
                // Must accept sporadic events.
                warn("got unexpected event: {event:?}")
            }
        }
        if (expected.isEmpty()) {
            return
        }
    }
    check(expected.isEmpty()) { "the following expected events were not found: $expected" }
}

public fun expectNoEvents(poll: Poll, events: Events) {
    poll.poll(events, Duration.fromMillis(50uL)).expect("unable to poll")
    if (!events.isEmpty()) {
        for (event in events.iter()) {
            error("unexpected event: {event:?}")
        }
        error("received events, but didn't expect any, see above")
    }
}

/**
 * Assert that `result` is an error and the formatted error (via
 * `fmt.Display`) equals `expectedMsg`.
 */
public fun <T, E> assertError(result: Result<T, E>, expectedMsg: String) {
    when (result) { is Result.Ok<*, *> -> {
        error("unexpected OK result")
    }; is Result.Err<*, *> -> {
        val err = result.errValue()
        check(err.toString().contains(expectedMsg)) { "wanted: $expectedMsg, got: $err" }
    } }
}

/**
 * Assert that the provided result is an `io.Error` with kind `WouldBlock`.
 */
public fun <T> assertWouldBlock(result: Result<T, Error>) {
    when {
        result is Result.Ok -> error("unexpected OK result, expected a `WouldBlock` error")
        result is Result.Err && result.errValue().kind() == ErrorKind.WouldBlock -> {}
        result is Result.Err -> {
            val err = result.errValue()
            error("unexpected error result: $err")
        }
        else -> error("unreachable")
    }
}

/**
 * Assert that `NONBLOCK` is set on `socket`.
 */
public fun <S> assertSocketNonBlocking(socket: S) where S : AsRawFd {
    val flags = fcntl(socket.asRawFd(), F_GETFL)
    check(flags and O_NONBLOCK != 0) { "socket not non-blocking" }
}

/**
 * Assert that `CLOEXEC` is set on `socket`.
 */
public fun <S> assertSocketCloseOnExec(socket: S) where S : AsRawFd {
    run {
        // WASI does not current support `exec` or `FD_CLOEXEC`
    }
}

/**
 * Bind to any port on localhost.
 */
public fun anyLocalAddress(): SocketAddr {
    return fromStrSocketAddr("127.0.0.1:0").unwrap()
}

/**
 * Bind to any port on localhost, using a IPv6 address.
 */
public fun anyLocalIpv6Address(): SocketAddr {
    return fromStrSocketAddr("[::1]:0").unwrap()
}

public fun setLingerZero(socket: TcpStream) {
    withStackFrame { stackFrame ->
        val localStorageL282C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), io.github.kotlinmania.libc.fuchsia.Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_LINGER_SEC, SO_LINGER, (ConstPtr(localStorageL282C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<io.github.kotlinmania.libc.fuchsia.Linger>(typeLayoutT = NativeHandleTypeLayout<io.github.kotlinmania.libc.fuchsia.Linger>()).toUInt())
        check(res == 0)
    }
}

/**
 * Returns a path to a temporary file using `name` as filename.
 */
public fun tempFile(name: String): PathBuf {
    var path = tempDir()
    path.push(name)
    return path
}

/**
 * Returns the temporary directory for Mio test files.
 */
internal fun tempDir(): PathBuf {
    var path = io.github.kotlinmania.rustlang.std.env.tempDir()
    path.push("mio_tests")
    return path
}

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
    run {
        val data = DATA1
        val n = socket1.sendTo(DATA1, address2).expect("unable to write to socket")
        check(n == data.size)
    }
    run {
        val data1 = DATA2
        val n1 = socket2.sendTo(DATA2, address1).expect("unable to write to socket")
        check(n1 == data1.size)
    }
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE), ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    run {
        run {
            val (n2, address) = socket1.peekFrom(buf).expect("unable to read from socket")
            val expected = DATA2
            val source = address2
            check(n2 == expected.size)
            check(buf.subList(0, n2) == expected)
            check(address == source)
        }
        run {
            val (n3, address3) = socket2.peekFrom(buf).expect("unable to read from socket")
            val expected1 = DATA1
            val source1 = address1
            check(n3 == expected1.size)
            check(buf.subList(0, n3) == expected1)
            check(address3 == source1)
        }
    }
    run {
        val (n4, address4) = socket1.recvFrom(buf).expect("unable to read from socket")
        val expected2 = DATA2
        val source2 = address2
        check(n4 == expected2.size)
        check(buf.subList(0, n4) == expected2)
        check(address4 == source2)
    }
    run {
        val (n5, address5) = socket2.recvFrom(buf).expect("unable to read from socket")
        val expected3 = DATA1
        val source3 = address1
        check(n5 == expected3.size)
        check(buf.subList(0, n5) == expected3)
        check(address5 == source3)
    }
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
    run {
        val data = DATA1
        val n = socket1.send(DATA1).expect("unable to write to socket")
        check(n == data.size)
    }
    run {
        val data1 = DATA2
        val n1 = socket2.send(DATA2).expect("unable to write to socket")
        check(n1 == data1.size)
    }
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE), ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf1 = MutableList(20) { 0 }
    run {
        run {
            val n2 = socket1.peek(buf1).expect("unable to read from socket")
            val expected = DATA2
            check(n2 == expected.size)
            check(buf1.subList(0, n2) == expected)
        }
        run {
            val n3 = socket2.peek(buf1).expect("unable to read from socket")
            val expected1 = DATA1
            check(n3 == expected1.size)
            check(buf1.subList(0, n3) == expected1)
        }
    }
    run {
        val n4 = socket1.recv(buf1).expect("unable to read from socket")
        val expected2 = DATA2
        check(n4 == expected2.size)
        check(buf1.subList(0, n4) == expected2)
    }
    run {
        val n5 = socket2.recv(buf1).expect("unable to read from socket")
        val expected3 = DATA1
        check(n5 == expected3.size)
        check(buf1.subList(0, n5) == expected3)
    }
    check(socket1.takeError().unwrap() == null)
    check(socket2.takeError().unwrap() == null)
}

/**
 * Sends `nPackets` packets to `address`, over UDP, after the `barrier` is
 * waited (before each send) on in another thread.
 */
internal fun sendPackets(address: SocketAddr, nPackets: Int, barrier: Barrier): JoinHandle<Unit> {
    return spawn({
        val socket = io.github.kotlinmania.rustlang.std.net.UdpSocket.bind(anyLocalAddress()).unwrap()
        for (unused in 0 until nPackets) {
            barrier.wait()
            run {
                val data = DATA1
                val n = socket.sendTo(DATA1, address).expect("unable to write to socket")
                check(n == data.size)
            }
        }
    })
}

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

        public fun new(tx: UdpSocket, rx: UdpSocket, connected: Boolean, msg: String): UdpHandlerSendRecv {
            return UdpHandlerSendRecv(tx = tx, rx = rx, msg = msg, buf = Vec.from((msg.encodeToByteArray().map { it.toUByte() })), rxBuf = Vec.fromElem(0u.toUByte(), 1024, PrimitiveLayouts.U8), connected = connected, shutdown = false)
        }
    }
}

internal fun sendRecvUdp(tx: UdpSocket, rx: UdpSocket, connected: Boolean) {
    init()
    debug("Starting TEST_UDP_SOCKETS")
    var poll = Poll.new().unwrap()
    // ensure that the sockets are non-blocking
    val buf = MutableList(128) { 0 }
    assertWouldBlock(rx.recvFrom(buf))
    info("Registering SENDER")
    poll.registry().register(tx, SENDER, Interest.WRITABLE).unwrap()
    info("Registering LISTENER")
    poll.registry().register(rx, LISTENER, Interest.READABLE).unwrap()
    var events = Events.withCapacity(1024)
    info("Starting event loop to test with...")
    var handler = UdpHandlerSendRecv.new(tx, rx, connected, "hello world")
    while (!handler.shutdown) {
        poll.poll(events, null).unwrap()
        for (event in events) {
            if (event.isReadable()) {
                if (event.token() != null) {
                    debug("We are receiving a datagram now...")
                    val cnt = if (!handler.connected) {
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
                    val cnt1 = if (!handler.connected) {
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

public class UdpSocketNetTests {
    @kotlin.test.Test
    public fun emptyDatagram() {
        val EMPTY: List<UByte> = "".encodeToByteArray().map { it.toUByte() }
        var (poll, events) = initWithPoll()
        var s1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var s2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        poll.registry().register(s1, ID1, Interest.WRITABLE).unwrap()
        poll.registry().register(s2, ID2, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = EMPTY
            val n = s1.sendTo(EMPTY, s2.localAddr().unwrap()).expect("unable to write to socket")
            check(n == data.size)
        }
        val buf = MutableList(10) { 0 }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val (n1, address) = s2.recvFrom(buf).expect("unable to read from socket")
            val expected = EMPTY
            val source = s1.localAddr().unwrap()
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
            check(address == source)
        }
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
        var socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket3 = UdpSocket.bind(anyLocalAddress()).unwrap()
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
        run {
            val data = DATA1
            val n = socket1.send(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        run {
            val n1 = socket2.recv(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
        }
        socket1.connect(address3).unwrap()
        run {
            val data1 = DATA2
            val n2 = socket1.send(DATA2).expect("unable to write to socket")
            check(n2 == data1.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID3, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val n3 = socket3.recv(buf).expect("unable to read from socket")
            val expected1 = DATA2
            check(n3 == expected1.size)
            check(buf.subList(0, n3) == expected1)
        }
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
        check(socket3.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun reconnectUdpSocketReceiving() {
        var (poll, events) = initWithPoll()
        var socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket3 = UdpSocket.bind(anyLocalAddress()).unwrap()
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
        run {
            val data = DATA1
            val n = socket2.send(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        run {
            val n1 = socket1.recv(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
        }
        // this will reregister socket1 resetting the interests
        assertWouldBlock(socket1.recv(buf))
        socket1.connect(address3).unwrap()
        run {
            val data1 = DATA2
            val n2 = socket3.send(DATA2).expect("unable to write to socket")
            check(n2 == data1.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val n3 = socket1.recv(buf).expect("unable to read from socket")
            val expected1 = DATA2
            check(n3 == expected1.size)
            check(buf.subList(0, n3) == expected1)
        }
        // this will reregister socket1 resetting the interests
        assertWouldBlock(socket1.recv(buf))
        // Now connect back to socket 2.
        socket1.connect(address2).unwrap()
        run {
            val data2 = DATA2
            val n4 = socket2.send(DATA2).expect("unable to write to socket")
            check(n4 == data2.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val n5 = socket1.recv(buf).expect("unable to read from socket")
            val expected2 = DATA2
            check(n5 == expected2.size)
            check(buf.subList(0, n5) == expected2)
        }
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
        check(socket3.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun unconnectedUdpSocketConnectedMethods() {
        var (poll, events) = initWithPoll()
        var socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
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
        run {
            val data = DATA1
            val n = socket1.sendTo(DATA1, address2).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Receive methods don't require the socket to be connected, you just won't
        // know the sender.
        val buf = MutableList(20) { 0 }
        run {
            val n1 = socket2.peek(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
        }
        run {
            val n2 = socket2.recv(buf).expect("unable to read from socket")
            val expected1 = DATA1
            check(n2 == expected1.size)
            check(buf.subList(0, n2) == expected1)
        }
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun connectedUdpSocketUnconnectedMethods() {
        var (poll, events) = initWithPoll()
        var socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket3 = UdpSocket.bind(anyLocalAddress()).unwrap()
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
        run {
            val data = DATA2
            val n = socket2.sendTo(DATA2, address3).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID3, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        run {
            val (n1, address) = socket3.peekFrom(buf).expect("unable to read from socket")
            val expected = DATA2
            val source = address2
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
            check(address == source)
        }
        run {
            val (n2, address1) = socket3.recvFrom(buf).expect("unable to read from socket")
            val expected1 = DATA2
            val source1 = address2
            check(n2 == expected1.size)
            check(buf.subList(0, n2) == expected1)
            check(address1 == source1)
        }
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
        check(socket3.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun udpSocketRegister() {
        var (poll, events) = initWithPoll()
        var socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        poll.registry().register(socket, ID1, Interest.READABLE).expect("unable to register UDP socket")
        expectNoEvents(poll, events)
        // NOTE: more tests are done in the smoke tests above.
    }

    @kotlin.test.Test
    public fun udpSocketReregister() {
        var (poll, events) = initWithPoll()
        var socket = UdpSocket.bind(anyLocalAddress()).unwrap()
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
        run {
            val (n, address1) = socket.recvFrom(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n == expected.size)
            check(buf.subList(0, n) == expected)
        }
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun udpSocketNoEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        var socket = UdpSocket.bind(anyLocalAddress()).unwrap()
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
        run {
            val (n, address1) = socket.recvFrom(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n == expected.size)
            check(buf.subList(0, n) == expected)
        }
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
        var tx = UdpSocket.bind(anyLocalAddress()).unwrap()
        var rx = UdpSocket.bind(anyLocalAddress()).unwrap()
        var udpOutside = UdpSocket.bind(anyLocalAddress()).unwrap()
        val txAddr = tx.localAddr().unwrap()
        val rxAddr = rx.localAddr().unwrap()
        check(tx.connect(rxAddr).isOk())
        check(udpOutside.connect(rxAddr).isOk())
        check(rx.connect(txAddr).isOk())
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(1024)
        poll.registry().register(udpOutside, ID1, Interest.WRITABLE).unwrap()
        // Fresh sockets are not guaranteed by POSIX to be immediately writable (and
        // aren't always on WASI), so we need to wait briefly for writability here:
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = "hello world".encodeToByteArray()
            val n = udpOutside.send("hello world".encodeToByteArray()).expect("unable to write to socket")
            check(n == data.size)
        }
        poll.registry().register(rx, LISTENER, Interest.READABLE).unwrap()
        poll.registry().register(tx, SENDER, Interest.WRITABLE).unwrap()
        poll.poll(events, Duration.fromSecs(5uL)).unwrap()
        for (event in events) {
            if (event.isReadable()) {
                if (event.token() != null) {
                    return error("Expected to no receive a packet but got something")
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
        var poll = Poll.new().unwrap()
        var tx = UdpSocket.bind(anyLocalAddress()).unwrap()
        var rx = UdpSocket.bind(anyLocalAddress()).unwrap()
        info("Joining group 227.1.1.100")
        val any = "0.0.0.0".parse().unwrap()
        rx.joinMulticastV4("227.1.1.100".parse().unwrap(), any).unwrap()
        info("Joining group 227.1.1.101")
        rx.joinMulticastV4("227.1.1.101".parse().unwrap(), any).unwrap()
        info("Registering SENDER")
        poll.registry().register(tx, SENDER, Interest.WRITABLE).unwrap()
        info("Registering LISTENER")
        poll.registry().register(rx, LISTENER, Interest.READABLE).unwrap()
        var events = Events.withCapacity(1024)
        var handler = UdpHandler.new(tx, rx, "hello world")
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
        var socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address2 = socket2.localAddr().unwrap()
        poll.registry().register(socket1, ID1, Interest.WRITABLE).expect("unable to register UDP socket")
        poll.registry().register(socket2, ID2, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        socket1.connect(address2).unwrap()
        val buf = MutableList(20) { 0 }
        run {
            val data = DATA1
            val n = socket1.send(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val n1 = socket2.recv(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
        }
        // this will reregister the socket2, resetting the interests
        assertWouldBlock(socket2.recv(buf))
        run {
            val data1 = DATA1
            val n2 = socket1.send(DATA1).expect("unable to write to socket")
            check(n2 == data1.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf1 = MutableList(20) { 0 }
        run {
            val n3 = socket2.recv(buf1).expect("unable to read from socket")
            val expected1 = DATA1
            check(n3 == expected1.size)
            check(buf1.subList(0, n3) == expected1)
        }
    }

    @kotlin.test.Test
    public fun etBehaviorRecvFrom() {
        var (poll, events) = initWithPoll()
        var socket1 = UdpSocket.bind(anyLocalAddress()).unwrap()
        var socket2 = UdpSocket.bind(anyLocalAddress()).unwrap()
        val address1 = socket1.localAddr().unwrap()
        val address2 = socket2.localAddr().unwrap()
        poll.registry().register(socket1, ID1, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
        poll.registry().register(socket2, ID2, Interest.READABLE.add(Interest.WRITABLE)).expect("unable to register UDP socket")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE), ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = DATA1
            val n = socket1.sendTo(DATA1, address2).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        run {
            val (n1, address) = socket2.recvFrom(buf).expect("unable to read from socket")
            val expected = DATA1
            val source = address1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
            check(address == source)
        }
        // this will reregister the socket2, resetting the interests
        assertWouldBlock(socket2.recvFrom(buf))
        run {
            val data1 = DATA1
            val n2 = socket1.sendTo(DATA1, address2).expect("unable to write to socket")
            check(n2 == data1.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val (n3, address3) = socket2.recvFrom(buf).expect("unable to read from socket")
            val expected1 = DATA1
            val source1 = address1
            check(n3 == expected1.size)
            check(buf.subList(0, n3) == expected1)
            check(address3 == source1)
        }
        check(socket1.takeError().unwrap() == null)
        check(socket2.takeError().unwrap() == null)
    }
}
