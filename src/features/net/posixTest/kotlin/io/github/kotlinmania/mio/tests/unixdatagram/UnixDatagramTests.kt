// port-lint: tests tests/unix_datagram.rs
package io.github.kotlinmania.mio.tests.unixdatagram

import io.github.kotlinmania.envlogger.tryInit
import io.github.kotlinmania.libc.unix.FD_CLOEXEC
import io.github.kotlinmania.libc.unix.Linger
import io.github.kotlinmania.libc.unix.bsd.apple.SO_LINGER_SEC
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.F_GETFD
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.F_GETFL
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.SO_LINGER
import io.github.kotlinmania.libc.unix.fcntl
import io.github.kotlinmania.libc.unix.linuxlike.linux.gnu.b64.aarch64.O_NONBLOCK
import io.github.kotlinmania.libc.unix.newlib.aarch64.SOL_SOCKET
import io.github.kotlinmania.libc.unix.setsockopt
import io.github.kotlinmania.log.error
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.net.uds.datagram.UnixDatagram
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.parser.fromStrSocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ops.bit.BitOr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.os.fd.AsRawFd
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.once.Once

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
        val flags = fcntl(socket.asRawFd(), F_GETFD)
        check(flags and FD_CLOEXEC != 0) { "socket flag CLOEXEC not set" }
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
        val localStorageL285C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_LINGER_SEC, SO_LINGER, (ConstPtr(localStorageL285C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<Linger>(typeLayoutT = NativeHandleTypeLayout<Linger>()).toUInt())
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

public val DATA1: List<UByte> = "Hello same host!".encodeToByteArray().map { it.toUByte() }

public val DATA2: List<UByte> = "Why hello mio!".encodeToByteArray().map { it.toUByte() }

public val DEFAULT_BUF_SIZE: Int = 64

public val TOKEN_1: Token = Token(0)

public val TOKEN_2: Token = Token(1)

internal fun smokeTestUnconnected(datagram1: UnixDatagram, datagram2: UnixDatagram) {
    var (poll, events) = initWithPoll()
    assertSocketNonBlocking(datagram1)
    assertSocketCloseOnExec(datagram1)
    assertSocketNonBlocking(datagram2)
    assertSocketCloseOnExec(datagram2)
    // "getting pathname isn't supported on GNU/Hurd")]
    val addr1 = datagram1.localAddr().unwrap()
    val addr2 = datagram2.localAddr().unwrap()
    val path1 = addr1.asPathname().expect("failed to get pathname")
    val path2 = addr2.asPathname().expect("failed to get pathname")
    poll.registry().register(datagram1, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    poll.registry().register(datagram2, TOKEN_2, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE), ExpectEvent.new(TOKEN_2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(datagram1.recvFrom(buf))
    assertWouldBlock(datagram2.recvFrom(buf))
    run {
        val data = DATA1
        val n = datagram1.sendTo(DATA1, path2).expect("unable to write to socket")
        check(n == data.size)
    }
    run {
        val data1 = DATA2
        val n1 = datagram2.sendTo(DATA2, path1).expect("unable to write to socket")
        check(n1 == data1.size)
    }
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE), ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    run {
        val (n2, path) = datagram1.recvFrom(buf).expect("unable to read from socket")
        val expected = DATA2
        val source = path2
        check(n2 == expected.size)
        check(buf.subList(0, n2) == expected)
        check(path.asPathname().expect("failed to get path name") == source)
    }
    run {
        val (n3, path3) = datagram2.recvFrom(buf).expect("unable to read from socket")
        val expected1 = DATA1
        val source1 = path1
        check(n3 == expected1.size)
        check(buf.subList(0, n3) == expected1)
        check(path3.asPathname().expect("failed to get path name") == source1)
    }
    check(datagram1.takeError().unwrap() == null)
    check(datagram2.takeError().unwrap() == null)
}

internal fun smokeTestConnected(datagram1: UnixDatagram, datagram2: UnixDatagram) {
    var (poll, events) = initWithPoll()
    assertSocketNonBlocking(datagram1)
    assertSocketCloseOnExec(datagram1)
    assertSocketNonBlocking(datagram2)
    assertSocketCloseOnExec(datagram2)
    // "getting pathname isn't supported on GNU/Hurd")]
    run {
        val localAddr1 = datagram1.localAddr().unwrap()
        val peerAddr1 = datagram1.peerAddr().unwrap()
        val localAddr2 = datagram2.localAddr().unwrap()
        val peerAddr2 = datagram2.peerAddr().unwrap()
        check(localAddr1.asPathname().expect("failed to get pathname") == peerAddr2.asPathname().expect("failed to get pathname"))
        check(localAddr2.asPathname().expect("failed to get pathname") == peerAddr1.asPathname().expect("failed to get pathname"))
    }
    poll.registry().register(datagram1, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    poll.registry().register(datagram2, TOKEN_2, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE), ExpectEvent.new(TOKEN_2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(datagram1.recv(buf))
    assertWouldBlock(datagram2.recv(buf))
    run {
        val data = DATA1
        val n = datagram1.send(DATA1).expect("unable to write to socket")
        check(n == data.size)
    }
    run {
        val data1 = DATA2
        val n1 = datagram2.send(DATA2).expect("unable to write to socket")
        check(n1 == data1.size)
    }
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE), ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    run {
        val n2 = datagram1.recv(buf).expect("unable to read from socket")
        val expected = DATA2
        check(n2 == expected.size)
        check(buf.subList(0, n2) == expected)
    }
    run {
        val n3 = datagram2.recv(buf).expect("unable to read from socket")
        val expected1 = DATA1
        check(n3 == expected1.size)
        check(buf.subList(0, n3) == expected1)
    }
    check(datagram1.takeError().unwrap() == null)
    check(datagram2.takeError().unwrap() == null)
}

public class UnixDatagramTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<UnixDatagram>()
        assertSync<UnixDatagram>()
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeUnconnected() {
        init()
        val path1 = tempFile("unix_datagram_smoke_unconnected1")
        val path2 = tempFile("unix_datagram_smoke_unconnected2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        smokeTestUnconnected(datagram1, datagram2)
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeConnected() {
        init()
        val path1 = tempFile("unix_datagram_smoke_connected1")
        val path2 = tempFile("unix_datagram_smoke_connected2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        datagram1.connect(path2).unwrap()
        datagram2.connect(path1).unwrap()
        smokeTestConnected(datagram1, datagram2)
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeUnconnectedFromStd() {
        init()
        val path1 = tempFile("unix_datagram_smoke_unconnected_from_std1")
        val path2 = tempFile("unix_datagram_smoke_unconnected_from_std2")
        val datagram1 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path1).unwrap()
        val datagram2 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path2).unwrap()
        datagram1.setNonblocking(true).unwrap()
        datagram2.setNonblocking(true).unwrap()
        val datagram11 = UnixDatagram.fromStd(datagram1)
        val datagram21 = UnixDatagram.fromStd(datagram2)
        smokeTestUnconnected(datagram11, datagram21)
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeConnectedFromStd() {
        init()
        val path1 = tempFile("unix_datagram_smoke_connected_from_std1")
        val path2 = tempFile("unix_datagram_smoke_connected_from_std2")
        val datagram1 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path1).unwrap()
        val datagram2 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path2).unwrap()
        datagram1.connect(path2).unwrap()
        datagram2.connect(path1).unwrap()
        datagram1.setNonblocking(true).unwrap()
        datagram2.setNonblocking(true).unwrap()
        val datagram11 = UnixDatagram.fromStd(datagram1)
        val datagram21 = UnixDatagram.fromStd(datagram2)
        smokeTestConnected(datagram11, datagram21)
    }

    @kotlin.test.Test
    public fun unixDatagramConnect() {
        init()
        val path1 = tempFile("unix_datagram_connect1")
        val path2 = tempFile("unix_datagram_connect2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram1Local = datagram1.localAddr().unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        val datagram2Local = datagram2.localAddr().unwrap()
        datagram1.connect(datagram1Local.asPathname().expect("failed to get pathname")).unwrap()
        datagram2.connect(datagram2Local.asPathname().expect("failed to get pathname")).unwrap()
    }

    @kotlin.test.Test
    public fun unixDatagramPair() {
        var (poll, events) = initWithPoll()
        var (datagram1, datagram2) = UnixDatagram.pair().unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        poll.registry().register(datagram2, TOKEN_2, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE), ExpectEvent.new(TOKEN_2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
        assertWouldBlock(datagram1.recv(buf))
        assertWouldBlock(datagram2.recv(buf))
        run {
            val data = DATA1
            val n = datagram1.send(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        run {
            val data1 = DATA2
            val n1 = datagram2.send(DATA2).expect("unable to write to socket")
            check(n1 == data1.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE), ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val n2 = datagram1.recv(buf).expect("unable to read from socket")
            val expected = DATA2
            check(n2 == expected.size)
            check(buf.subList(0, n2) == expected)
        }
        run {
            val n3 = datagram2.recv(buf).expect("unable to read from socket")
            val expected1 = DATA1
            check(n3 == expected1.size)
            check(buf.subList(0, n3) == expected1)
        }
        check(datagram1.takeError().unwrap() == null)
        check(datagram2.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun unixDatagramShutdown() {
        var (poll, events) = initWithPoll()
        val path1 = tempFile("unix_datagram_shutdown1")
        val path2 = tempFile("unix_datagram_shutdown2")
        var datagram1 = UnixDatagram.bind(path1).unwrap()
        var datagram2 = UnixDatagram.bind(path2).unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        poll.registry().register(datagram2, TOKEN_2, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        datagram1.connect(path2).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = DATA1
            val n = datagram1.send(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        datagram1.shutdown(Shutdown.Read).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        datagram1.shutdown(Shutdown.Write).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.WRITE_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        val err = datagram1.send(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        check(datagram1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun unixDatagramRegister() {
        var (poll, events) = initWithPoll()
        val path = tempFile("unix_datagram_register")
        var datagram = UnixDatagram.bind(path).unwrap()
        poll.registry().register(datagram, TOKEN_1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
    }

    @kotlin.test.Test
    public fun unixDatagramReregister() {
        var (poll, events) = initWithPoll()
        val path1 = tempFile("unix_datagram_reregister1")
        val path2 = tempFile("unix_datagram_reregister2")
        var datagram1 = UnixDatagram.bind(path1).unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.READABLE).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        datagram2.connect(path1).unwrap()
        poll.registry().reregister(datagram1, TOKEN_1, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun unixDatagramDeregister() {
        var (poll, events) = initWithPoll()
        val path1 = tempFile("unix_datagram_deregister1")
        val path2 = tempFile("unix_datagram_deregister2")
        var datagram1 = UnixDatagram.bind(path1).unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.WRITABLE).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        datagram2.connect(path1).unwrap()
        poll.registry().deregister(datagram1).unwrap()
        expectNoEvents(poll, events)
    }
}
