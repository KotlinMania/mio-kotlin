// port-lint: tests tests/tcp.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.tests.tcp.net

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
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.read.Read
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
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.get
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
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.rustlang.std.thread.functions.sleep
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.time.Instant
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

public val LISTEN: Token = Token(0)

public val CLIENT: Token = Token(1)

public val SERVER: Token = Token(2)

public open class MyHandler(
    public var listener: TcpListener,
    public var connected: TcpStream,
    public var accepted: TcpStream?,
    public var shutdown: Boolean,
)

public val ID1: Token = Token(1)

public val ID2: Token = Token(2)

public val ID3: Token = Token(3)

public class TcpNetTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<TcpListener>()
        assertSync<TcpListener>()
        assertSend<TcpStream>()
        assertSync<TcpStream>()
    }

    @kotlin.test.Test
    public fun accept() {
        AcceptScope.run()
    }

    @kotlin.test.Test
    public fun connect() {
        ConnectScope.run()
    }

    @kotlin.test.Test
    public fun read() {
        ReadScope.run()
    }

    @kotlin.test.Test
    public fun peek() {
        PeekScope.run()
    }

    @kotlin.test.Test
    public fun write() {
        WriteScope.run()
    }

    @kotlin.test.Test
    public fun connectThenClose() {
        ConnectThenCloseScope.run()
    }

    @kotlin.test.Test
    public fun listenThenClose() {
        init()
        var poll = Poll.new().unwrap()
        var listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE).unwrap()
        drop(listener)
        var events = Events.withCapacity(128)
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        for (event in events) {
            if (event.token() == Token(1)) {
                return error("received ready() on a closed TcpListener")
            }
        }
    }

    @kotlin.test.Test
    public fun bindTwiceBad() {
        init()
        val l1 = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = l1.localAddr().unwrap()
        check(TcpListener.bind(addr).isErr())
    }

    @kotlin.test.Test
    public fun multipleWritesImmediateSuccess() {
        val N: Int = 16
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            var s = listener.accept().unwrap().first
            val b = MutableList(1024) { 0 }
            var amt = 0
            while (amt < 1024 * N) {
                for (idx in b.indices) {
                    b[idx] = 0
                }
                val n = s.read(b).unwrap()
                amt += n
                for (byte in b[0 until n].iter()) {
                    check(byte == 1)
                }
            }
        })
        var poll = Poll.new().unwrap()
        var s = TcpStream.connect(addr).unwrap()
        poll.registry().register(s, Token(1), Interest.WRITABLE).unwrap()
        var events = Events.withCapacity(16)
        // Wait for our TCP stream to connect
        while (true) {
            poll.poll(events, null).unwrap()
            for (event in events.iter()) {
                if (event.token() == Token(1) && event.isWritable()) {
                    break
                }
            }
        }
        for (unused in 0 until N) {
            s.writeAll(List(1024) { 1 }).unwrap()
        }
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun connectionResetByPeer() {
        init()
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(16)
        var buf = UByteArray(16) { 0u.toUByte() }
        // Create listener
        var listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = listener.localAddr().unwrap()
        // Connect client
        var client = TcpStream.connect(addr).unwrap()
        setLingerZero(client)
        // Register server
        poll.registry().register(listener, Token(0), Interest.READABLE).unwrap()
        // Register interest in the client
        poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        // Wait for listener to be ready
        var server: Any?
        while (true) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.token() == Token(0)) {
                    run {
                        val matchVal = listener.accept()
                        when {
                            matchVal is Result.Ok -> {
                                val okValueVal = matchVal.okValue()
                                val sock = okValueVal.first
                                server = sock
                                break
                            }
                            matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {}
                            matchVal is Result.Err -> {
                                val e = matchVal.errValue()
                                error("unexpected error $e")
                            }
                            else -> error("unreachable")
                        }
                    }
                }
            }
        }
        // Close the connection
        drop(client)
        // Wait a moment
        sleep(Duration.fromMillis(100uL))
        // Register interest in the server socket
        poll.registry().register(server, Token(3), Interest.READABLE).unwrap()
        while (true) {
            poll.poll(events, null).unwrap()
            for (event1 in events) {
                if (event1.token() == Token(3)) {
                    check(event1.isReadable())
                    run {
                        val matchVal1 = server.read(buf)
                        when {
                            matchVal1 is Result.Ok && matchVal1.okValue() == 0 -> {}
                            matchVal1 is Result.Err -> {}
                            matchVal1 is Result.Ok -> {
                                val x = matchVal1.okValue()
                                error("expected empty buffer but read $x bytes")
                            }
                            else -> error("unreachable")
                        }
                    }
                    return
                }
            }
        }
    }

    @kotlin.test.Test
    public fun connectError() {
        var (poll, events) = initWithPoll()
        // Pick a "random" port that shouldn't be in use.
        var stream = run {
            val matchVal = TcpStream.connect("127.0.0.1:58381".parse().unwrap())
            when {
                matchVal is Result.Ok -> {
                    val l = matchVal.okValue()
                    l
                }
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.ConnectionRefused -> {
                    // Connection failed synchronously.  This is not a bug, but it
                    // unfortunately doesn't get us the code coverage we want.
                    return
                }
                matchVal is Result.Err -> {
                    val e = matchVal.errValue()
                    error("TcpStream::connect unexpected error $e")
                }
                else -> error("unreachable")
            }
        }
        poll.registry().register(stream, Token(0), Interest.WRITABLE).unwrap()
        while (true) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.token() == Token(0)) {
                    // With fastopen we would be able to write
                    // Without fastopen we would be getting the connection error
                    check(event.isWritable() || event.isError())
                    // Solaris poll(2) says POLLHUP and POLLOUT are mutually exclusive.
                    check(event.isWriteClosed())
                    break
                }
            }
        }
        check(stream.takeError().unwrap() != null)
    }

    @kotlin.test.Test
    public fun writeError() {
        init()
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(16)
        val (tx, rx) = channel()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            val (conn, addr1) = listener.accept().unwrap()
            rx.recv().unwrap()
            drop(conn)
        })
        var s = TcpStream.connect(addr).unwrap()
        poll.registry().register(s, Token(0), Interest.READABLE or Interest.WRITABLE).unwrap()
        var waitWritable = { while (true) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.token() == Token(0) && event.isWritable()) {
                    break
                }
            }
        } }
        waitWritable()
        tx.send(Unit).unwrap()
        handle.join().unwrap()
        val buf = List(1024) { 0 }
        while (true) {
            run {
                val matchVal = s.write(buf)
                when {
                    matchVal is Result.Ok && matchVal.okValue() == 0 -> error("unexpected end")
                    matchVal is Result.Ok -> {}
                    matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> waitWritable()
                    matchVal is Result.Err -> {
                        val e = matchVal.errValue()
                        println("good error: $e")
                        break
                    }
                    else -> error("unreachable")
                }
            }
        }
    }

    @kotlin.test.Test
    public fun writeShutdown() {
        init()
        var poll = Poll.new().unwrap()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        var client = TcpStream.connect(addr).unwrap()
        poll.registry().register(client, Token(0), Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        val (socket, _) = listener.accept().unwrap()
        run {
            val now = Instant.now()
            var events = Events.withCapacity(16)
            var found = false
            while (!found) {
                if (now.elapsed() > Duration.fromSecs(5uL)) {
                    error("not ready")
                }
                poll.poll(events, Duration.fromSecs(1uL)).unwrap()
                for (event in events) {
                    if (false) {
                        check(event.isReadClosed())
                    } else {
                        check(!event.isReadClosed() && !event.isWriteClosed())
                    }
                    if (event.token() == Token(0) && event.isWritable()) {
                        found = true
                        break
                    }
                }
            }
        }
        var events1 = Events.withCapacity(16)
        // Polling should not have any events
        poll.poll(events1, Duration.fromMillis(100uL)).unwrap()
        val next = events1.iter().next()
        check(next == null)
        println("SHUTTING DOWN")
        // Now, shutdown the write half of the socket.
        socket.shutdown(Shutdown.Write).unwrap()
        // POLLRDHUP isn't supported on Solaris,
        if (false) {
            run {
                val now1 = Instant.now()
                var events2 = Events.withCapacity(16)
                var found1 = false
                while (!found1) {
                    if (now1.elapsed() > Duration.fromSecs(5uL)) {
                        error("not ready")
                    }
                    poll.poll(events2, Duration.fromSecs(1uL)).unwrap()
                    for (event1 in events2) {
                        if (false) {
                            check(event1.isReadClosed())
                        } else {
                            check(!event1.isReadClosed() && !event1.isWriteClosed())
                        }
                        if (event1.token() == Token(0) && event1.isReadable()) {
                            found1 = true
                            break
                        }
                    }
                }
            }
        } else {
            run {
                val now2 = Instant.now()
                var events3 = Events.withCapacity(16)
                var found2 = false
                while (!found2) {
                    if (now2.elapsed() > Duration.fromSecs(5uL)) {
                        error("not ready")
                    }
                    poll.poll(events3, Duration.fromSecs(1uL)).unwrap()
                    for (event2 in events3) {
                        if (true) {
                            check(event2.isReadClosed())
                        } else {
                            check(!event2.isReadClosed() && !event2.isWriteClosed())
                        }
                        if (event2.token() == Token(0) && event2.isReadable()) {
                            found2 = true
                            break
                        }
                    }
                }
            }
        }
    }

    @kotlin.test.Test
    public fun localAddrReady() {
        init()
        val addr = "127.0.0.1:0".parse().unwrap()
        var server = TcpListener.bind(addr).unwrap()
        val addr1 = server.localAddr().unwrap()
        var poll = Poll.new().unwrap()
        poll.registry().register(server, LISTEN, Interest.READABLE).unwrap()
        var sock = TcpStream.connect(addr1).unwrap()
        poll.registry().register(sock, CLIENT, Interest.READABLE).unwrap()
        var events = Events.withCapacity(1024)
        var handler = MyHandler(listener = server, connected = sock, accepted = null, shutdown = false)
        while (!handler.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                when (event.token()) {
                    LISTEN -> {
                        var sock1 = handler.listener.accept().unwrap().first
                        poll.registry().register(sock1, SERVER, Interest.WRITABLE).unwrap()
                        handler.accepted = sock1
                    }
                    SERVER -> {
                        handler.accepted!!.peerAddr().unwrap()
                        handler.accepted!!.localAddr().unwrap()
                        val n = handler.accepted!!.write(listOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte())).unwrap()
                        check(n == 3)
                        handler.accepted = null
                    }
                    CLIENT -> {
                        handler.connected.peerAddr().unwrap()
                        handler.connected.localAddr().unwrap()
                        handler.shutdown = true
                    }
                    else -> error("unexpected token")
                }
            }
        }
    }

    @kotlin.test.Test
    public fun writeThenDrop() {
        init()
        var a = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = a.localAddr().unwrap()
        var s = TcpStream.connect(addr).unwrap()
        var poll = Poll.new().unwrap()
        poll.registry().register(a, Token(1), Interest.READABLE).unwrap()
        poll.registry().register(s, Token(3), Interest.READABLE).unwrap()
        var events = Events.withCapacity(1024)
        while (events.isEmpty()) {
            poll.poll(events, null).unwrap()
        }
        check(events.iter().count() == 1)
        check(events.iter().next()!!.token() == Token(1))
        var s2 = a.accept().unwrap().first
        poll.registry().register(s2, Token(2), Interest.WRITABLE).unwrap()
        var events1 = Events.withCapacity(1024)
        while (events1.isEmpty()) {
            poll.poll(events1, null).unwrap()
        }
        check(events1.iter().count() == 1)
        check(events1.iter().next()!!.token() == Token(2))
        s2.writeAll(listOf(1, 2, 3, 4)).unwrap()
        drop(s2)
        poll.registry().reregister(s, Token(3), Interest.READABLE).unwrap()
        var events2 = Events.withCapacity(1024)
        while (events2.isEmpty()) {
            poll.poll(events2, null).unwrap()
        }
        check(events2.iter().count() == 1)
        check(events2.iter().next()!!.token() == Token(3))
        val buf = MutableList(10) { 0 }
        run {
            val n = s.read(buf).expect("unable to read from socket")
            val expected = listOf(1, 2, 3, 4)
            check(n == expected.size)
            check(buf.subList(0, n) == expected)
        }
    }

    @kotlin.test.Test
    public fun writeThenDeregister() {
        init()
        var a = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = a.localAddr().unwrap()
        var s = TcpStream.connect(addr).unwrap()
        var poll = Poll.new().unwrap()
        poll.registry().register(a, Token(1), Interest.READABLE).unwrap()
        poll.registry().register(s, Token(3), Interest.READABLE).unwrap()
        var events = Events.withCapacity(1024)
        while (events.isEmpty()) {
            poll.poll(events, null).unwrap()
        }
        check(events.iter().count() == 1)
        check(events.iter().next()!!.token() == Token(1))
        var s2 = a.accept().unwrap().first
        poll.registry().register(s2, Token(2), Interest.WRITABLE).unwrap()
        var events1 = Events.withCapacity(1024)
        while (events1.isEmpty()) {
            poll.poll(events1, null).unwrap()
        }
        check(events1.iter().count() == 1)
        check(events1.iter().next()!!.token() == Token(2))
        s2.writeAll(listOf(1, 2, 3, 4)).unwrap()
        poll.registry().deregister(s2).unwrap()
        poll.registry().reregister(s, Token(3), Interest.READABLE).unwrap()
        var events2 = Events.withCapacity(1024)
        while (events2.isEmpty()) {
            poll.poll(events2, null).unwrap()
        }
        check(events2.iter().count() == 1)
        check(events2.iter().next()!!.token() == Token(3))
        val buf = MutableList(10) { 0 }
        run {
            val n = s.read(buf).expect("unable to read from socket")
            val expected = listOf(1, 2, 3, 4)
            check(n == expected.size)
            check(buf.subList(0, n) == expected)
        }
    }

    @kotlin.test.Test
    public fun tcpNoEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        var listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        var stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        poll.registry().register(stream, ID3, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        var (stream2, peerAddress) = listener.accept().expect("unable to accept connection")
        check(peerAddress.ip().isLoopback())
        check(stream2.peerAddr().unwrap() == peerAddress)
        check(stream2.localAddr().unwrap() == addr)
        poll.registry().register(stream2, ID2, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream2.writeAll(listOf(1, 2, 3, 4)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID3, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        poll.registry().deregister(listener).unwrap()
        poll.registry().deregister(stream).unwrap()
        poll.registry().deregister(stream2).unwrap()
        expectNoEvents(poll, events)
        val buf = MutableList(10) { 0 }
        run {
            val n = stream.read(buf).expect("unable to read from socket")
            val expected = listOf(1, 2, 3, 4)
            check(n == expected.size)
            check(buf.subList(0, n) == expected)
        }
        run {
            val data = listOf(1, 2, 3, 4)
            val n1 = stream2.write(listOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte())).expect("unable to write to socket")
            check(n1 == data.size)
        }
        expectNoEvents(poll, events)
        sleep(Duration.fromMillis(200uL))
        run {
            val n2 = stream.read(buf).expect("unable to read from socket")
            val expected1 = listOf(1, 2, 3, 4)
            check(n2 == expected1.size)
            check(buf.subList(0, n2) == expected1)
        }
        expectNoEvents(poll, events)
    }
}

private object AcceptScope {
    public open class Data(
        public var hit: Boolean,
        public var listener: TcpListener,
        public var shutdown: Boolean,
    )

    internal fun run() {
        init()
        var listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            io.github.kotlinmania.rustlang.std.net.TcpStream.connect(addr).unwrap()
        })
        var poll = Poll.new().unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE).unwrap()
        var events = Events.withCapacity(128)
        var data = Data(hit = false, listener = listener, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                data.hit = true
                check(event.token() == Token(1))
                check(event.isReadable())
                check(data.listener.accept().isOk())
                data.shutdown = true
            }
        }
        check(data.hit)
        check(data.listener.accept().unwrapErr().kind() == ErrorKind.WouldBlock)
        handle.join().unwrap()
    }
}

private object ConnectScope {
    public open class Data(public var hit: UInt, public var shutdown: Boolean) {
        public companion object {
            public val TYPE_LAYOUT: StructTypeLayout<Data> =
                StructTypeLayout(
                    StructLayout.compute(
                        name = "Data",
                        fields = listOf(
                            FieldSpec("hit", 4L, 4L),
                            FieldSpec("shutdown", 1L, 1L),
                        ),
                        repr = ReprKind.RUST,
                    ),
                    { addr ->
                        Data(
                            (PrimitiveLayouts.U32).readNative(addr),
                            (PrimitiveLayouts.BOOL).readNative(addr + 4L),
                        )
                    },
                    { addr, value ->
                        (PrimitiveLayouts.U32).writeNative(addr, value.hit)
                        (PrimitiveLayouts.BOOL).writeNative(addr + 4L, value.shutdown)
                    },
                )

            public fun typeLayout(): StructTypeLayout<Data> = TYPE_LAYOUT
        }
    }

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val (tx, rx) = channel()
        val (tx2, rx2) = channel()
        val handle = spawn({
            val stream = listener.accept().unwrap()
            rx.recv().unwrap()
            drop(stream)
            tx2.send(Unit).unwrap()
        })
        var poll = Poll.new().unwrap()
        var stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        var events = Events.withCapacity(128)
        var data = Data(hit = 0u, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                check(event.token() == Token(1))
                when (data.hit) {
                    0u -> check(event.isWritable())
                    1u -> check(event.isReadable())
                    else -> error("panic")
                }
                data.hit += 1u
                data.shutdown = true
            }
        }
        check(data.hit == 1u)
        tx.send(Unit).unwrap()
        rx2.recv().unwrap()
        data.shutdown = false
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event1 in events) {
                check(event1.token() == Token(1))
                when (data.hit) {
                    0u -> check(event1.isWritable())
                    1u -> check(event1.isReadable())
                    else -> error("panic")
                }
                data.hit += 1u
                data.shutdown = true
            }
        }
        check(data.hit == 2u)
        handle.join().unwrap()
    }
}

private object ReadScope {
    public val N: Int = 16 * 1024 * 1024

    public open class Data(
        public var amt: Int,
        public var socket: TcpStream,
        public var shutdown: Boolean,
    )

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            var stream = listener.accept().unwrap().first
            val buf = List(1024) { 0 }
            var amt = 0
            while (amt < N) {
                amt += stream.write(buf).unwrap()
            }
        })
        var poll = Poll.new().unwrap()
        var stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE).unwrap()
        var events = Events.withCapacity(128)
        var data = Data(amt = 0, socket = stream, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                check(event.token() == Token(1))
                val buf = MutableList(1024) { 0 }
                while (true) {
                    val matchVal = data.socket.read(buf)
                    if (matchVal !is Result.Ok) break
                    val amt = matchVal.okValue()
                    data.amt += amt
                    if (data.amt >= N) {
                        data.shutdown = true
                        break
                    }
                }
            }
        }
        handle.join().unwrap()
    }
}

private object PeekScope {
    public val N: Int = 16 * 1024 * 1024

    public open class Data(
        public var amt: Int,
        public var socket: TcpStream,
        public var shutdown: Boolean,
    )

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            var stream = listener.accept().unwrap().first
            val buf = List(1024) { 0 }
            var amt = 0
            while (amt < N) {
                amt += stream.write(buf).unwrap()
            }
        })
        var poll = Poll.new().unwrap()
        var stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE).unwrap()
        var events = Events.withCapacity(128)
        var data = Data(amt = 0, socket = stream, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                check(event.token() == Token(1))
                val buf = MutableList(1024) { 0 }
                run {
                    val matchVal = data.socket.peek(buf)
                    when {
                        matchVal is Result.Ok -> Unit
                        matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                            continue
                        }
                        matchVal is Result.Err -> {
                            val err = matchVal.errValue()
                            error("unexpected error: $err")
                        }
                        else -> error("unreachable")
                    }
                }
                while (true) {
                    val matchVal1 = data.socket.read(buf)
                    if (matchVal1 !is Result.Ok) break
                    val amt = matchVal1.okValue()
                    data.amt += amt
                    if (data.amt >= N) {
                        data.shutdown = true
                        break
                    }
                }
            }
        }
        handle.join().unwrap()
    }
}

private object WriteScope {
    public val N: Int = 16 * 1024 * 1024

    public open class Data(
        public var amt: Int,
        public var socket: TcpStream,
        public var shutdown: Boolean,
    )

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            var stream = listener.accept().unwrap().first
            val buf = MutableList(1024) { 0 }
            var amt = 0
            while (amt < N) {
                amt += stream.read(buf).unwrap()
            }
        })
        var poll = Poll.new().unwrap()
        var stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.WRITABLE).unwrap()
        var events = Events.withCapacity(128)
        var data = Data(amt = 0, socket = stream, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                check(event.token() == Token(1))
                val buf = List(1024) { 0 }
                while (true) {
                    val matchVal = data.socket.write(buf)
                    if (matchVal !is Result.Ok) break
                    val amt = matchVal.okValue()
                    data.amt += amt
                    if (data.amt >= N) {
                        data.shutdown = true
                        break
                    }
                }
            }
        }
        handle.join().unwrap()
    }
}

private object ConnectThenCloseScope {
    public open class Data(public var listener: TcpListener, public var shutdown: Boolean)

    internal fun run() {
        init()
        var poll = Poll.new().unwrap()
        var listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        var s = TcpStream.connect(listener.localAddr().unwrap()).unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE).unwrap()
        poll.registry().register(s, Token(2), Interest.READABLE).unwrap()
        var events = Events.withCapacity(128)
        var data = Data(listener = listener, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.token() == Token(1)) {
                    var s1 = data.listener.accept().unwrap().first
                    poll.registry().register(s1, Token(3), Interest.READABLE or Interest.WRITABLE).unwrap()
                    drop(s1)
                } else if (event.token() == Token(2)) {
                    data.shutdown = true
                }
            }
        }
    }
}
