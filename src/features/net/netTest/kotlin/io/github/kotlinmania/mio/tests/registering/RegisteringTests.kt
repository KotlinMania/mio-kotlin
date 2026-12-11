// port-lint: tests tests/registering.rs
package io.github.kotlinmania.mio.tests.registering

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
import io.github.kotlinmania.log.trace
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.net.udp.UdpSocket
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.io.write.Write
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
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.os.fd.AsRawFd
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.rustlang.std.thread.functions.sleep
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
        val localStorageL280C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), io.github.kotlinmania.libc.fuchsia.Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_LINGER_SEC, SO_LINGER, (ConstPtr(localStorageL280C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<io.github.kotlinmania.libc.fuchsia.Linger>(typeLayoutT = NativeHandleTypeLayout<io.github.kotlinmania.libc.fuchsia.Linger>()).toUInt())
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

public val SERVER: Token = Token(0)

public val CLIENT: Token = Token(1)

public open class TestHandler(
    public var server: TcpListener,
    public var client: TcpStream,
    public var state: Int,
) {
    public open fun handleRead(registry: Registry, token: Token) {
        when (token) {
            SERVER -> {
                trace("handle_read; token=SERVER")
                var sock = this.server.accept().unwrap().first
                when (val matchVal = sock.write("foobar".encodeToByteArray().map { it.toUByte() })) {
                    is Result.Err -> {
                        val err = matchVal.errValue()
                        if (err.kind() != ErrorKind.WouldBlock) {
                            error("unexpected error writing to connection: $err")
                        }
                    }
                    else -> {}
                }
            }
            CLIENT -> {
                trace("handle_read; token=CLIENT")
                check(this.state == 0) { "unexpected state ${this.state}" }
                this.state = 1
                registry.reregister(this.client, CLIENT, Interest.WRITABLE).unwrap()
            }
            else -> error("unexpected token")
        }
    }

    public open fun handleWrite(registry: Registry, token: Token) {
        debug("handle_write; token={token:?}; state={:?}", this.state)
        check(token == CLIENT) { "unexpected token $token" }
        check(this.state == 1) { "unexpected state ${this.state}" }
        this.state = 2
        registry.deregister(this.client).unwrap()
        registry.deregister(this.server).unwrap()
    }

    public companion object {
        public fun new(srv: TcpListener, cli: TcpStream): TestHandler {
            return TestHandler(server = srv, client = cli, state = 0)
        }
    }
}

public class RegisteringTests {
    @kotlin.test.Test
    public fun registerDeregister() {
        init()
        debug("Starting TEST_REGISTER_DEREGISTER")
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(1024)
        var server = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = server.localAddr().unwrap()
        info("register server socket")
        poll.registry().register(server, SERVER, Interest.READABLE).unwrap()
        var client = TcpStream.connect(addr).unwrap()
        // Register client socket only as writable
        poll.registry().register(client, CLIENT, Interest.READABLE).unwrap()
        var handler = TestHandler.new(server, client)
        while (true) {
            poll.poll(events, null).unwrap()
            when (val matchVal = events.iter().next()) {
                null -> {}
                else -> {
                    val event = matchVal
                    if (event.isReadable()) {
                        handler.handleRead(poll.registry(), event.token())
                    }
                    if (event.isWritable()) {
                        handler.handleWrite(poll.registry(), event.token())
                        break
                    }
                }
            }
        }
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        check(events.iter().next() == null)
    }

    @kotlin.test.Test
    public fun reregisterDifferentInterestWithoutPoll() {
        val TIMEOUT: Duration = Duration.fromMillis(200uL)
        init()
        var events = Events.withCapacity(1024)
        var poll = Poll.new().unwrap()
        // Create the listener
        var l = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        // Register the listener with `Poll`
        poll.registry().register(l, Token(0), Interest.READABLE).unwrap()
        var s1 = TcpStream.connect(l.localAddr().unwrap()).unwrap()
        poll.registry().register(s1, Token(2), Interest.READABLE).unwrap()
        sleep(TIMEOUT)
        poll.registry().reregister(l, Token(0), Interest.WRITABLE).unwrap()
        poll.poll(events, TIMEOUT).unwrap()
        check(events.iter().next() == null)
    }

    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun tcpRegisterMultipleEventLoops() {
        init()
        var listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        val poll1 = Poll.new().unwrap()
        poll1.registry().register(listener, Token(0), Interest.READABLE or Interest.WRITABLE).unwrap()
        val poll2 = Poll.new().unwrap()
        // Try registering the same socket with the initial one
        val res = poll2.registry().register(listener, Token(0), Interest.READABLE or Interest.WRITABLE)
        assertError(res, "I/O source already registered with a `Registry`")
        // Try the stream
        var stream = TcpStream.connect(addr).unwrap()
        poll1.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        val res1 = poll2.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE)
        assertError(res1, "I/O source already registered with a `Registry`")
    }

    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun udpRegisterMultipleEventLoops() {
        init()
        var socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        val poll1 = Poll.new().unwrap()
        poll1.registry().register(socket, Token(0), Interest.READABLE or Interest.WRITABLE).unwrap()
        val poll2 = Poll.new().unwrap()
        // Try registering the same socket with the initial one
        val res = poll2.registry().register(socket, Token(0), Interest.READABLE or Interest.WRITABLE)
        assertError(res, "I/O source already registered with a `Registry`")
    }

    @kotlin.test.Test
    public fun registeringAfterDeregistering() {
        init()
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(8)
        var server = TcpListener.bind(anyLocalAddress()).unwrap()
        poll.registry().register(server, SERVER, Interest.READABLE).unwrap()
        poll.registry().deregister(server).unwrap()
        poll.registry().register(server, SERVER, Interest.READABLE).unwrap()
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        check(events.isEmpty())
    }
}
