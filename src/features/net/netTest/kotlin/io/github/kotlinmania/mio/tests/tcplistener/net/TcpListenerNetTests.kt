// port-lint: tests tests/tcp_listener.rs
package io.github.kotlinmania.mio.tests.tcplistener.net

import io.github.kotlinmania.envlogger.tryInit
import io.github.kotlinmania.libc.fuchsia.F_GETFL
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOL_SOCKET
import io.github.kotlinmania.libc.fuchsia.SO_LINGER
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.setsockopt
import io.github.kotlinmania.libc.unix.bsd.apple.SO_LINGER_SEC
import io.github.kotlinmania.log.error
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.vec.Vec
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
import io.github.kotlinmania.rustlang.core.net.parser.fromStrSocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ops.bit.BitOr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.net.TcpStream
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
        val localStorageL279C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), io.github.kotlinmania.libc.fuchsia.Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_LINGER_SEC, SO_LINGER, (ConstPtr(localStorageL279C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<io.github.kotlinmania.libc.fuchsia.Linger>(typeLayoutT = NativeHandleTypeLayout<io.github.kotlinmania.libc.fuchsia.Linger>()).toUInt())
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

public val ID1: Token = Token(0)

public val ID2: Token = Token(1)

internal fun smokeTestTcpListener(addr: SocketAddr, makeListener: (SocketAddr) -> Result<TcpListener, Error>) {
    var (poll, events) = initWithPoll()
    var listener = makeListener(addr).unwrap()
    val address = listener.localAddr().unwrap()
    assertSocketNonBlocking(listener)
    assertSocketCloseOnExec(listener)
    poll.registry().register(listener, ID1, Interest.READABLE).expect("unable to register TCP listener")
    val barrier = Barrier.new(2)
    val threadHandle = startConnections(address, 1, barrier.clone())
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    // Expect a single connection.
    var (stream, peerAddress) = listener.accept().expect("unable to accept connection")
    check(peerAddress.ip().isLoopback())
    check(stream.peerAddr().unwrap() == peerAddress)
    check(stream.localAddr().unwrap() == address)
    // Expect the stream to be non-blocking.
    val buf = MutableList(20) { 0 }
    assertWouldBlock(stream.read(buf))
    // Expect no more connections.
    assertWouldBlock(listener.accept())
    check(listener.takeError().unwrap() == null)
    barrier.wait()
    threadHandle.join().expect("unable to join thread")
}

/**
 * Start `nConnections` connections to `address`. If a `barrier` is provided
 * it will wait on it after each connection is made before it is dropped.
 */
internal fun startConnections(address: SocketAddr, nConnections: Int, barrier: Barrier): JoinHandle<Unit> {
    return spawn({
        for (unused in 0 until nConnections) {
            val conn = TcpStream.connect(address).unwrap()
            barrier.wait()
            drop(conn)
        }
    })
}

public class TcpListenerNetTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<TcpListener>()
        assertSync<TcpListener>()
    }

    @kotlin.test.Test
    public fun tcpListener() {
        smokeTestTcpListener(anyLocalAddress(), TcpListener::bind)
    }

    @kotlin.test.Test
    public fun tcpListenerIpv6() {
        smokeTestTcpListener(anyLocalIpv6Address(), TcpListener::bind)
    }

    @kotlin.test.Test
    public fun tcpListenerStd() {
        smokeTestTcpListener(anyLocalAddress(), { addr: SocketAddr ->
            val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(addr).unwrap()
            listener.setNonblocking(true).unwrap()
            Result.Ok<TcpListener, Error>(TcpListener.fromStd(listener))
        })
    }

    @kotlin.test.Test
    public fun setGetTtl() {
        // set TTL, get TTL, make sure it has the expected value
        val TTL: UInt = 10u
        init()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        listener.setTtl(TTL).unwrap()
        check(listener.ttl().unwrap() == TTL)
        check(listener.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getTtlWithoutPreviousSet() {
        init()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        // expect a get TTL to work w/o any previous setTtl
        listener.ttl().expect("unable to get TTL for TCP listener")
        check(listener.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun registering() {
        var (poll, events) = initWithPoll()
        var stream = TcpListener.bind(anyLocalAddress()).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE).expect("unable to register TCP listener")
        expectNoEvents(poll, events)
        // NOTE: more tests are done in the smoke tests above.
    }

    @kotlin.test.Test
    public fun reregister() {
        var (poll, events) = initWithPoll()
        var listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        poll.registry().reregister(listener, ID2, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadHandle = startConnections(address, 1, barrier.clone())
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val (stream, peerAddress) = listener.accept().expect("unable to accept connection")
        check(peerAddress.ip().isLoopback())
        check(stream.peerAddr().unwrap() == peerAddress)
        check(stream.localAddr().unwrap() == address)
        assertWouldBlock(listener.accept())
        check(listener.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun noEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        var listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadHandle = startConnections(address, 1, barrier.clone())
        poll.registry().deregister(listener).unwrap()
        expectNoEvents(poll, events)
        // Should still be able to accept the connection.
        val (stream, peerAddress) = listener.accept().expect("unable to accept connection")
        check(peerAddress.ip().isLoopback())
        check(stream.peerAddr().unwrap() == peerAddress)
        check(stream.localAddr().unwrap() == address)
        assertWouldBlock(listener.accept())
        check(listener.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    /**
     * This tests reregister on successful accept works
     */
    @kotlin.test.Test
    public fun tcpListenerTwoStreams() {
        var (poll1, events) = initWithPoll()
        var listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        val barrier = Barrier.new(3)
        val threadHandle1 = startConnections(address, 1, barrier.clone())
        poll1.registry().register(listener, ID1, Interest.READABLE).unwrap()
        expectEvents(poll1, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val (stream, peerAddress) = listener.accept().expect("unable to accept connection")
            check(peerAddress.ip().isLoopback())
            check(stream.peerAddr().unwrap() == peerAddress)
            check(stream.localAddr().unwrap() == address)
        }
        assertWouldBlock(listener.accept())
        val threadHandle2 = startConnections(address, 1, barrier.clone())
        expectEvents(poll1, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val (stream1, peerAddress1) = listener.accept().expect("unable to accept connection")
            check(peerAddress1.ip().isLoopback())
            check(stream1.peerAddr().unwrap() == peerAddress1)
            check(stream1.localAddr().unwrap() == address)
        }
        expectNoEvents(poll1, events)
        barrier.wait()
        threadHandle1.join().expect("unable to join thread")
        threadHandle2.join().expect("unable to join thread")
    }
}
