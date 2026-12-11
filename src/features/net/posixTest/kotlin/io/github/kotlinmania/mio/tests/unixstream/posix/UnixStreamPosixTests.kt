// port-lint: tests tests/unix_stream.rs
package io.github.kotlinmania.mio.tests.unixstream.posix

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
import io.github.kotlinmania.mio.net.uds.stream.UnixStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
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
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.os.fd.AsRawFd
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener
import io.github.kotlinmania.rustlang.std.path.Path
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
        val localStorageL281C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_LINGER_SEC, SO_LINGER, (ConstPtr(localStorageL281C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<Linger>(typeLayoutT = NativeHandleTypeLayout<Linger>()).toUInt())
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

public val DATA1_LEN: Int = 16

public val DATA2_LEN: Int = 14

public val DEFAULT_BUF_SIZE: Int = 64

public val TOKEN_1: Token = Token(0)

public val TOKEN_2: Token = Token(1)

internal fun smokeTest(connectStream: (Path) -> Result<UnixStream, Error>, testName: String) {
    var (poll, events) = initWithPoll()
    val (handle, remoteAddr) = newEchoListener(1, testName)
    val path = remoteAddr.asPathname().expect("failed to get pathname")
    var stream = connectStream(path).unwrap()
    assertSocketNonBlocking(stream)
    assertSocketCloseOnExec(stream)
    poll.registry().register(stream, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(stream.read(buf))
    run {
        val data = DATA1
        val n = stream.write(DATA1).expect("unable to write to socket")
        check(n == data.size)
    }
    stream.flush().unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    run {
        val n1 = stream.read(buf).expect("unable to read from socket")
        val expected = DATA1
        check(n1 == expected.size)
        check(buf.subList(0, n1) == expected)
    }
    check(stream.takeError().unwrap() == null)
    assertWouldBlock(stream.read(buf))
    val bufs = mutableListOf(IoSlice.new(DATA1), IoSlice.new(DATA2))
    val wrote = stream.writeVectored(bufs).unwrap()
    check(wrote == DATA1_LEN + DATA2_LEN)
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf1 = MutableList(DATA1_LEN) { 1 }
    val buf2 = MutableList(DATA2_LEN + 1) { 2 }
    val bufs1 = mutableListOf(IoSliceMut.new(buf1), IoSliceMut.new(buf2))
    val read = stream.readVectored(bufs1).unwrap()
    check(read == DATA1_LEN + DATA2_LEN)
    check(buf1 == DATA1)
    check(buf2[0 until DATA2.size] == DATA2)
    // Last byte should be unchanged
    check(buf2[DATA2.size] == 2)
    // Close the connection to allow the remote to shutdown
    drop(stream)
    handle.join().unwrap()
}

internal fun newEchoListener(connections: Int, testName: String): Pair<JoinHandle<Unit>, SocketAddr> {
    val (addrSender, addrReceiver) = channel()
    val handle = spawn({
        val path = tempFile(testName)
        val listener = UnixListener.bind(path).unwrap()
        val localAddr = listener.localAddr().unwrap()
        addrSender.send(localAddr).unwrap()
        for (unused in 0 until connections) {
            var (stream, _) = listener.accept().unwrap()
            // On Linux based system it will cause a connection reset
            // error when the reading side of the peer connection is
            // shutdown, we don't consider it an actual here.
            var (read, written) = Pair(0, 0)
            val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
            while (true) {
                val n = run {
                    val matchVal = stream.read(buf)
                    when {
                        matchVal is Result.Ok -> {
                            val amount = matchVal.okValue()
                            read += amount
                            amount
                        }
                        matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                            continue
                        }
                        matchVal is Result.Err && when (matchVal.errValue().kind()) {
                            ErrorKind.ConnectionReset, ErrorKind.ConnectionAborted -> true
                            else -> false
                        } -> {
                            break
                        }
                        matchVal is Result.Err -> {
                            val err = matchVal.errValue()
                            error("$err")
                        }
                        else -> error("unreachable")
                    }
                }
                if (n == 0) {
                    break
                }
                run {
                    val matchVal1 = stream.write(buf[0 until n])
                    when {
                        matchVal1 is Result.Ok -> {
                            val amount1 = matchVal1.okValue()
                            written += amount1
                        }
                        matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.WouldBlock -> {
                            continue
                        }
                        matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.BrokenPipe -> {
                            break
                        }
                        matchVal1 is Result.Err -> {
                            val err1 = matchVal1.errValue()
                            error("$err1")
                        }
                        else -> error("unreachable")
                    }
                }
            }
            check(read == written)
        }
    })
    return Pair(handle, addrReceiver.recv().unwrap())
}

internal fun newNoopListener(connections: Int, barrier: Barrier, testName: String): Pair<JoinHandle<Unit>, SocketAddr> {
    val (sender, receiver) = channel()
    val handle = spawn({
        val path = tempFile(testName)
        val listener = UnixListener.bind(path).unwrap()
        val localAddr = listener.localAddr().unwrap()
        sender.send(localAddr).unwrap()
        for (unused in 0 until connections) {
            val (stream, _) = listener.accept().unwrap()
            barrier.wait()
            stream.shutdown(Shutdown.Write).unwrap()
            barrier.wait()
            drop(stream)
        }
    })
    return Pair(handle, receiver.recv().unwrap())
}

public class UnixStreamPosixTests {
    @kotlin.test.Test
    public fun unixStreamSendAndSync() {
        assertSend<UnixStream>()
        assertSync<UnixStream>()
    }

    @kotlin.test.Test
    public fun unixStreamSmoke() {
        smokeTest({ path: Path -> UnixStream.connect(path) }, "unix_stream_smoke")
    }

    @kotlin.test.Test
    public fun unixStreamConnect() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_stream_connect")
        val listener = UnixListener.bind(path.clone()).unwrap()
        var stream = UnixStream.connect(path).unwrap()
        val barrierClone = barrier.clone()
        val handle = spawn({
            val (stream1, _) = listener.accept().unwrap()
            barrierClone.wait()
            drop(stream1)
        })
        poll.registry().register(stream, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamConnectAddr() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_stream_connect_addr")
        val listener = UnixListener.bind(path.clone()).unwrap()
        val mioListener = io.github.kotlinmania.mio.net.uds.listener.UnixListener.fromStd(listener)
        val localAddr = mioListener.localAddr().unwrap()
        var stream = UnixStream.connectAddr(localAddr).unwrap()
        val barrierClone = barrier.clone()
        val handle = spawn({
            val (stream1, _) = mioListener.accept().unwrap()
            barrierClone.wait()
            drop(stream1)
        })
        poll.registry().register(stream, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamFromStd() {
        smokeTest({ path: Path ->
            val local = io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream.connect(path).unwrap()
            // `std.os.unix.net.UnixStream`s are blocking by default, so make sure
            // it is in non-blocking mode before wrapping in a Mio equivalent.
            local.setNonblocking(true).unwrap()
            Result.Ok<UnixStream, Error>(UnixStream.fromStd(local))
        }, "unix_stream_from_std")
    }

    // Emscripten has no `socketpair(2)`.
    @kotlin.test.Test
    public fun unixStreamPair() {
        var (poll, events) = initWithPoll()
        var (s1, s2) = UnixStream.pair().unwrap()
        poll.registry().register(s1, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        poll.registry().register(s2, TOKEN_2, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
        assertWouldBlock(s1.read(buf))
        run {
            val data = DATA1
            val n = s1.write(DATA1).expect("unable to write to socket")
            check(n == data.size)
        }
        s1.flush().unwrap()
        run {
            val n1 = s2.read(buf).expect("unable to read from socket")
            val expected = DATA1
            check(n1 == expected.size)
            check(buf.subList(0, n1) == expected)
        }
        assertWouldBlock(s2.read(buf))
        run {
            val data1 = DATA2
            val n2 = s2.write(DATA2).expect("unable to write to socket")
            check(n2 == data1.size)
        }
        s2.flush().unwrap()
        run {
            val n3 = s1.read(buf).expect("unable to read from socket")
            val expected1 = DATA2
            check(n3 == expected1.size)
            check(buf.subList(0, n3) == expected1)
        }
        assertWouldBlock(s2.read(buf))
    }

    @kotlin.test.Test
    public fun unixStreamShutdownListenerWrite() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (handle, remoteAddr) = newNoopListener(1, barrier.clone(), "unix_stream_shutdown_listener_write")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        var stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamRegister() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_register")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        var stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamReregister() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_reregister")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        var stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE).unwrap()
        poll.registry().reregister(stream, TOKEN_1, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }
}
