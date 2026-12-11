// port-lint: tests tests/tcp_stream.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.tests.tcpstream.net

import io.github.kotlinmania.envlogger.tryInit
import io.github.kotlinmania.libc.fuchsia.F_GETFL
import io.github.kotlinmania.libc.fuchsia.MSG_OOB
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOL_SOCKET
import io.github.kotlinmania.libc.fuchsia.SO_LINGER
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.send
import io.github.kotlinmania.libc.fuchsia.setsockopt
import io.github.kotlinmania.libc.unix.bsd.apple.SO_LINGER_SEC
import io.github.kotlinmania.log.error
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSliceMut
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
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.net.TcpListener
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
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.WSAECONNABORTED
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.WSAESHUTDOWN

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

// Note: replace with `DATA1.len()` once `constSliceLen` is stable.
public val DATA1_LEN: Int = 12

public val DATA2_LEN: Int = 11

public val ID1: Token = Token(0)

public val ID2: Token = Token(1)

internal fun smokeTestTcpStream(addr: SocketAddr, makeStream: (SocketAddr) -> Result<TcpStream, Error>) {
    var (poll, events) = initWithPoll()
    val (handle, addr1) = echoListener(addr, 1)
    var stream = makeStream(addr1).unwrap()
    assertSocketNonBlocking(stream)
    assertSocketCloseOnExec(stream)
    poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(16) { 0 }
    assertWouldBlock(stream.peek(buf))
    assertWouldBlock(stream.read(buf))
    // NOTE: the call to `peerAddr` must happen after we received a writable
    // event as the stream might not yet be connected.
    check(stream.peerAddr().unwrap() == addr1)
    check(stream.localAddr().unwrap().ip().isLoopback())
    run {
        val data = DATA1
        val n = stream.write(DATA1).expect("unable to write to socket")
        check(n == data.size)
    }
    stream.flush().unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    run {
        val n1 = stream.peek(buf).expect("unable to read from socket")
        val expected = DATA1
        check(n1 == expected.size)
        check(buf.subList(0, n1) == expected)
    }
    run {
        val n2 = stream.read(buf).expect("unable to read from socket")
        val expected1 = DATA1
        check(n2 == expected1.size)
        check(buf.subList(0, n2) == expected1)
    }
    check(stream.takeError().unwrap() == null)
    assertWouldBlock(stream.read(buf))
    val bufs = mutableListOf(IoSlice.new(DATA1), IoSlice.new(DATA2))
    val n3 = stream.writeVectored(bufs).expect("unable to write vectored to stream")
    check(n3 == DATA1.size + DATA2.size)
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf1 = MutableList(DATA1_LEN) { 1 }
    val buf2 = MutableList(DATA2_LEN + 1) { 2 }
    val bufs1 = mutableListOf(IoSliceMut.new(buf1), IoSliceMut.new(buf2))
    val n4 = stream.readVectored(bufs1).expect("unable to read vectored from stream")
    check(n4 == DATA1.size + DATA2.size)
    check(buf1 == DATA1)
    check(buf2[0 until DATA2.size] == DATA2)
    check(buf2[DATA2.size] == 2)
    // Last byte should be unchanged.
    // Close the connection to allow the listener to shutdown.
    drop(stream)
    handle.join().expect("unable to join thread")
}

/**
 * Start a listener that accepts `nConnections` connections on the returned
 * address. It echos back any data it reads from the connection before
 * accepting another one.
 */
internal fun echoListener(addr: SocketAddr, nConnections: Int): Pair<JoinHandle<Unit>, SocketAddr> {
    val (sender, receiver) = channel()
    val threadHandle = spawn({
        val listener = TcpListener.bind(addr).unwrap()
        val localAddress = listener.localAddr().unwrap()
        sender.send(localAddress).unwrap()
        val buf = MutableList(128) { 0 }
        for (unused in 0 until nConnections) {
            var (stream, _) = listener.accept().unwrap()
            while (true) {
                val n = stream.read(buf).orElse({ err -> when {
                    when (err.kind()) {
                        ErrorKind.ConnectionReset, ErrorKind.ConnectionAborted -> true
                        else -> false
                    } -> {
                        Result.Ok(0)
                    }
                    else -> {
                        val err1 = err
                        Result.Err(err1)
                    }
                } }).expect("error reading")
                if (n == 0) {
                    break
                }
                run {
                    val data = buf[0 until n]
                    val n1 = stream.write(buf[0 until n]).expect("unable to write to socket")
                    check(n1 == data.len())
                }
            }
        }
    })
    return Pair(threadHandle, receiver.recv().unwrap())
}

/**
 * Start a listener that accepts `nConnections` connections on the returned
 * address. If a barrier is provided it will wait on it before closing the
 * connection.
 */
internal fun startListener(nConnections: Int, barrier: Barrier?, shutdownWrite: Boolean): Pair<JoinHandle<Unit>, SocketAddr> {
    val (sender, receiver) = channel()
    val threadHandle = spawn({
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val localAddress = listener.localAddr().unwrap()
        sender.send(localAddress).unwrap()
        for (unused in 0 until nConnections) {
            val (stream, _) = listener.accept().unwrap()
            if (barrier != null) {
                val barrier1 = barrier
                barrier1.wait()
                if (shutdownWrite) {
                    stream.shutdown(Shutdown.Write).unwrap()
                    barrier1.wait()
                }
            }
            drop(stream)
        }
    })
    return Pair(threadHandle, receiver.recv().unwrap())
}

internal fun <S : AsRawFd> sendOobData(stream: S, data: List<UByte>): Result<Int, Error> {
    return run {
        val res = send(stream.asRawFd(), data.asPtr(), data.size, MSG_OOB)
        if (res == -1) {
            Result.Err<Int, Error>(Error.lastOsError())
        } else {
            Result.Ok<Int, Error>(res.toInt())
        }
    }
}

internal fun peekUntilOk(buf: UByteArray, stream1: TcpStream, expected: Int, n: Int = buf.size) {
    while (true) {
        val res = stream1.peek(buf.toMutableList())
        when {
            res is Result.Ok -> {
                val x = res.okValue()
                check(x == expected)
                break
            }
            res is Result.Err && res.errValue().kind() == ErrorKind.WouldBlock -> {
                continue
            }
            else -> error("Unexpected error: $res")
        }
    }
}

public class TcpStreamNetTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<TcpStream>()
        assertSync<TcpStream>()
    }

    @kotlin.test.Test
    public fun tcpStreamIpv4() {
        smokeTestTcpStream(anyLocalAddress(), TcpStream::connect)
    }

    @kotlin.test.Test
    public fun tcpStreamIpv6() {
        smokeTestTcpStream(anyLocalIpv6Address(), TcpStream::connect)
    }

    @kotlin.test.Test
    public fun tcpStreamStd() {
        smokeTestTcpStream(anyLocalAddress(), { addr: SocketAddr ->
            val stream = io.github.kotlinmania.rustlang.std.net.TcpStream.connect(addr).unwrap()
            stream.setNonblocking(true).unwrap()
            Result.Ok<TcpStream, Error>(TcpStream.fromStd(stream))
        })
    }

    @kotlin.test.Test
    public fun setGetTtl() {
        // set TTL, get TTL, make sure it has the expected value
        val TTL: UInt = 10u
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (threadHandle, address) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(address).unwrap()
        // on Windows: the stream must be connected before setting the ttl, otherwise
        // it is unspecified behavior, register and expect a WRITABLE here to make sure
        // the stream is connected
        poll.registry().register(stream, ID1, Interest.WRITABLE).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.setTtl(TTL).unwrap()
        check(stream.ttl().unwrap() == TTL)
        check(stream.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun getTtlWithoutPreviousSet() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (threadHandle, address) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(address).unwrap()
        // on Windows: the stream must be connected before getting the ttl, otherwise
        // it is unspecified behavior, register and expect a WRITABLE here to make sure
        // the stream is connected
        poll.registry().register(stream, ID1, Interest.WRITABLE).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // expect a get TTL to work w/o any previous setTtl
        stream.ttl().expect("unable to get TTL for TCP stream")
        check(stream.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun setGetNodelay() {
        // set nodelay, get nodelay, make sure it has the expected value
        val NO_DELAY: Boolean = true
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (threadHandle, address) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(address).unwrap()
        // on Windows: the stream must be connected before setting the nodelay, otherwise
        // it is unspecified behavior, register and expect a WRITABLE here to make sure
        // the stream is connected
        poll.registry().register(stream, ID1, Interest.WRITABLE).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.setNodelay(NO_DELAY).unwrap()
        check(stream.nodelay().unwrap() == NO_DELAY)
        check(stream.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun getNodelayWithoutPreviousSet() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (threadHandle, address) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(address).unwrap()
        // on Windows: the stream must be connected before setting the nodelay, otherwise
        // it is unspecified behavior, register and expect a WRITABLE here to make sure
        // the stream is connected
        poll.registry().register(stream, ID1, Interest.WRITABLE).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // expect a get nodelay to work w/o any previous set nodelay
        stream.nodelay().expect("Unable to get nodelay for TCP stream")
        check(stream.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun shutdownRead() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        var stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = DATA2
            val n = stream.write(DATA2).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Read).unwrap()
        // Shutting down the reading side is different on each platform. For example
        // on Linux based systems we can still read.
        run {
            val buf = MutableList(20) { 0 }
            run {
                val n1 = stream.read(buf).expect("unable to read from socket")
                val expected = listOf()
                check(n1 == expected.len())
                check(buf.subList(0, n1) == expected)
            }
        }
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun shutdownWrite() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        var stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = DATA1
            val n = stream.write(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        stream.shutdown(Shutdown.Write).unwrap()
        val err = stream.write(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        // Note: we don't always receive the following event.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Read should be ok.
        val buf = MutableList(20) { 0 }
        run {
            val n1 = stream.read(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
        }
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun shutdownBoth() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        var stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = DATA1
            val n = stream.write(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Both).unwrap()
        // Shutting down the reading side is different on each platform. For example
        // on Linux based systems we can still read.
        run {
            val buf = MutableList(20) { 0 }
            run {
                val n1 = stream.read(buf).expect("unable to read from socket")
                val expected = listOf()
                check(n1 == expected.len())
                check(buf.subList(0, n1) == expected)
            }
        }
        val err = stream.write(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        // 10053 WSAECONNABORTED (seen on Windows, maps to `io.ErrorKind.ConnectionAborted`).
        // 10058 WSAESHUTDOWN (seen in Wine, maps to `io.ErrorKind.BrokenPipe`
        // from Rust 1.97 onwards (https://github.com/rust-lang/rust/pull/156063)
        // and to `io.Error.Uncategorized` before).
        //
        // Both errors seem reasonable: we have closed the writing side, it's
        // reasonable to receive an error for writing to the writing side, but the
        // other party has also closed the socket, so it's reasonable to get an
        // error because the other side went away.
        run {
            check(err.rawOsError() == Wsaeconnaborted || err.rawOsError() == Wsaeshutdown)
        }
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun registering() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        var stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE).expect("unable to register TCP stream")
        expectNoEvents(poll, events)
        // NOTE: more tests are done in the smoke tests above.
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun reregistering() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        var stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE).expect("unable to register TCP stream")
        poll.registry().reregister(stream, ID2, Interest.WRITABLE).expect("unable to reregister TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        check(stream.peerAddr().unwrap() == address)
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun noEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        var stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        poll.registry().deregister(stream).expect("unable to deregister TCP stream")
        expectNoEvents(poll, events)
        // We do expect to be connected.
        check(stream.peerAddr().unwrap() == address)
        // Also, write should work
        val buf = MutableList(16) { 0 }
        run {
            assertWouldBlock(stream.peek(buf))
        }
        assertWouldBlock(stream.read(buf))
        run {
            val data = DATA1
            val n = stream.write(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        stream.flush().unwrap()
        expectNoEvents(poll, events)
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun tcpShutdownClientReadCloseEvent() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (handle, sockaddr) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(sockaddr).unwrap()
        val interests = Interest.READABLE or Interest.WRITABLE
        poll.registry().register(stream, ID1, interests).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Read).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().expect("failed to join thread")
    }

    @kotlin.test.Test
    public fun tcpShutdownClientWriteCloseEvent() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (handle, sockaddr) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(sockaddr).unwrap()
        val interests = Interest.READABLE or Interest.WRITABLE
        poll.registry().register(stream, ID1, interests).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Write).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.WRITE_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().expect("failed to join thread")
    }

    @kotlin.test.Test
    public fun tcpShutdownServerWriteCloseEvent() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (handle, sockaddr) = startListener(1, barrier.clone(), true)
        var stream = TcpStream.connect(sockaddr).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().expect("failed to join thread")
    }

    @kotlin.test.Test
    public fun tcpResetCloseEvent() {
        var (poll, events) = initWithPoll()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val sockaddr = listener.localAddr().unwrap()
        var stream = TcpStream.connect(sockaddr).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        val serverStream = listener.accept().unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val data = DATA1
            val n = stream.write(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        // Try to read something.
        assertWouldBlock(stream.read(mutableListOf(0u.toUByte())))
        // Server goes away.
        drop(serverStream)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        // Make sure we quiesce. `expectNoEvents` seems to flake sometimes on mac/freebsd.
        while (true) {
            poll.poll(events, Duration.fromMillis(100uL)).expect("poll failed")
            if (events.iter().count() == 0) {
                break
            }
        }
    }

    @kotlin.test.Test
    public fun tcpShutdownClientBothCloseEvent() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (handle, sockaddr) = startListener(1, barrier.clone(), false)
        var stream = TcpStream.connect(sockaddr).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Both).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.WRITE_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().expect("failed to join thread")
    }

    @kotlin.test.Test
    public fun hupEventOnDisconnect() {
        var (poll, events) = initWithPoll()
        val addr = "127.0.0.1:0".parse().unwrap()
        var listener = TcpListener.bind(addr).unwrap()
        val addr1 = listener.localAddr().unwrap()
        poll.registry().register(listener, Token(0), Interest.READABLE).unwrap()
        var stream = TcpStream.connect(addr1).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE), ExpectEvent.new(Token(1), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val (sock, _) = listener.accept().unwrap()
        // Prevent the OS from performing a graceful shutdown
        setLingerZero(sock)
        drop(sock)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(1), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun peekOk() {
        var buf = UByteArray(2) { 0u.toUByte() }
        var (poll, events) = initWithPoll()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(anyLocalAddress()).unwrap()
        val sockaddr = listener.localAddr().unwrap()
        val threadHandle = spawn({ listener.accept().unwrap() })
        val stream1 = io.github.kotlinmania.rustlang.std.net.TcpStream.connect(sockaddr).unwrap()
        var (stream2, _) = threadHandle.join().unwrap()
        stream1.setNonblocking(true).unwrap()
        var stream11 = TcpStream.fromStd(stream1)
        poll.registry().register(stream11, ID1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
        check(stream2.write(listOf(0)).unwrap() == 1)
        // peek multiple times until we get a byte
        peekUntilOk(buf, stream11, 1, 2)
        // a successful peek shouldn't remove readable interest
        // so we should still get a readable event
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun peekWouldBlock() {
        val buf = MutableList(1) { 0 }
        var (poll, events) = initWithPoll()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(anyLocalAddress()).unwrap()
        val sockaddr = listener.localAddr().unwrap()
        val threadHandle = spawn({ listener.accept().unwrap() })
        val stream1 = io.github.kotlinmania.rustlang.std.net.TcpStream.connect(sockaddr).unwrap()
        var (stream2, _) = threadHandle.join().unwrap()
        stream1.setNonblocking(true).unwrap()
        var stream11 = TcpStream.fromStd(stream1)
        poll.registry().register(stream11, ID1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
        check(stream2.write(listOf(0)).unwrap() == 1)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        check(stream11.read(buf).unwrap() == 1)
        assertWouldBlock(stream11.peek(buf))
        check(stream2.write(listOf(0, 1, 2, 3)).unwrap() == 4)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun readPeekWouldBlock() {
        val buf = MutableList(1) { 0 }
        var (poll, events) = initWithPoll()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(anyLocalAddress()).unwrap()
        val sockaddr = listener.localAddr().unwrap()
        val threadHandle = spawn({ listener.accept().unwrap() })
        val stream1 = io.github.kotlinmania.rustlang.std.net.TcpStream.connect(sockaddr).unwrap()
        var (stream2, _) = threadHandle.join().unwrap()
        stream1.setNonblocking(true).unwrap()
        var stream11 = TcpStream.fromStd(stream1)
        poll.registry().register(stream11, ID1, Interest.READABLE).unwrap()
        assertWouldBlock(stream11.read(buf))
        check(stream2.write(listOf(0)).unwrap() == 1)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        check(stream11.read(buf).unwrap() == 1)
        assertWouldBlock(stream11.peek(buf))
        check(stream2.write(listOf(1)).unwrap() == 1)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Readiness.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }
}
