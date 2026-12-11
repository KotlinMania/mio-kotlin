// port-lint: tests tests/tcp_stream.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.tests.tcpstream.linux

import io.github.kotlinmania.envlogger.tryInit
import io.github.kotlinmania.libc.unix.FD_CLOEXEC
import io.github.kotlinmania.libc.unix.Linger
import io.github.kotlinmania.libc.unix.bsd.apple.SO_LINGER_SEC
import io.github.kotlinmania.libc.unix.fcntl
import io.github.kotlinmania.libc.unix.linuxlike.F_GETFD
import io.github.kotlinmania.libc.unix.linuxlike.F_GETFL
import io.github.kotlinmania.libc.unix.linuxlike.MSG_OOB
import io.github.kotlinmania.libc.unix.linuxlike.linux.arch.generic.SOL_SOCKET
import io.github.kotlinmania.libc.unix.linuxlike.linux.arch.generic.SO_LINGER
import io.github.kotlinmania.libc.unix.linuxlike.linux.gnu.b64.aarch64.O_NONBLOCK
import io.github.kotlinmania.libc.unix.send
import io.github.kotlinmania.libc.unix.setsockopt
import io.github.kotlinmania.log.error
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.vec.Vec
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
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle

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
        val localStorageL282C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_LINGER_SEC, SO_LINGER, (ConstPtr(localStorageL282C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<Linger>(typeLayoutT = NativeHandleTypeLayout<Linger>()).toUInt())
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

public class TcpStreamLinuxTests {
    @kotlin.test.Test
    public fun priorityEventOnOobData() {
        var (poll, events) = initWithPoll()
        val addr: SocketAddr = fromStrSocketAddr("127.0.0.1:0").unwrap()
        val listener = TcpListener.bind(addr).unwrap()
        val addr1 = listener.localAddr().unwrap()
        var client = TcpStream.connect(addr1).unwrap()
        poll.registry().register(client, Token(0), Interest.READABLE or Interest.PRIORITY).unwrap()
        val (stream, _) = listener.accept().unwrap()
        // Sending out of bound data should trigger priority event.
        sendOobData(stream, DATA1).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Readiness.READABLE or Readiness.PRIORITY)), NativeHandleTypeLayout<ExpectEvent>()))
    }
}
