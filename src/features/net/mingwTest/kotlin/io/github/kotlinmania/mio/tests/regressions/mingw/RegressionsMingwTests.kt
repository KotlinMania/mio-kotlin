// port-lint: tests tests/regressions.rs
package io.github.kotlinmania.mio.tests.regressions.mingw

import io.github.kotlinmania.envlogger.tryInit
import io.github.kotlinmania.log.error
import io.github.kotlinmania.log.warn
import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.windows.event.Events
import io.github.kotlinmania.mio.sys.windows.waker.Waker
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
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawSocket
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.rustlang.std.thread.functions.sleep
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.Linger
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCKET_ERROR
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOL_SOCKET
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SO_LINGER
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.setsockopt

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

public fun <S> assertSocketNonBlocking(arg0: S) {
    // No way to get this information...
}

public fun <S> assertSocketCloseOnExec(arg0: S) {
    // Windows doesn't have this concept.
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
        val localStorageL317C4 = stackFrame.alloc(NativeHandleTypeLayout<Linger>(), Linger(lOnoff = 1, lLinger = 0))
        val res = setsockopt(socket.asRawSocket(), SolSocket, SoLinger, (MutPtr(localStorageL317C4.rawAddress)).asConstPtr(), sizeOf(LINGER, typeLayoutT = NativeHandleTypeLayout<Linger>()))
        check(res != SocketError) { "error setting linger: ${Error.lastOsError()}" }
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

public val ID1: Token = Token(1)

public val WAKE_TOKEN: Token = Token(10)

public class RegressionsMingwTests {
    @kotlin.test.Test
    public fun issue776() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle = spawn({
            var stream = listener.accept().expect("accept").first
            // SO_RCVTIMEO not supported on GNU/Hurd
            stream.setReadTimeout(Duration.fromSecs(5uL)).expect("set_read_timeout")
            stream.read(MutableList(16) { 0u.toUByte() }).expect("read")
        })
        var poll = Poll.new().unwrap()
        var stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        var events = Events.withCapacity(16)
        while (true) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.token() == Token(1)) {
                    // connected
                    break
                }
            }
        }
        val buf = MutableList(1024) { 0 }
        run {
            val matchVal = stream.read(buf)
            when {
                matchVal is Result.Ok -> error("unexpected ok")
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> Unit
                matchVal is Result.Err -> {
                    val err = matchVal.errValue()
                    error("unexpected error: $err")
                }
                else -> error("unreachable")
            }
        }
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun issue1205() {
        var (poll, events) = initWithPoll()
        val waker = Waker.new(poll.registry(), WAKE_TOKEN).unwrap()
        // `_waker` must stay in scope in order for `Waker` events to be delivered
        // when the test polls for events. If it is not cloned, it is moved out of
        // scope in `thread.spawn` and `Poll.poll` will timeout.
        val waker1 = waker.clone()
        var listener = TcpListener.bind(anyLocalAddress()).unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        poll.poll(events, Duration.fromMillis(0uL)).unwrap()
        check(events.iter().count() == 0)
        val stream = TcpStream.connect(listener.localAddr().unwrap()).unwrap()
        poll.registry().deregister(listener).unwrap()
        // spawn a waker thread to wake the poll call below
        val handle = spawn({
            sleep(Duration.fromMillis(500uL))
            waker.wake().expect("unable to wake")
        })
        poll.poll(events, null).unwrap()
        // the poll should return only one event that being the waker event.
        // the poll should not retrieve event for the listener above because it was
        // deregistered
        check(events.iter().count() == 1)
        val wakerEvent = events.iter().next()!!
        check(wakerEvent.isReadable())
        check(wakerEvent.token() == WAKE_TOKEN)
        handle.join().unwrap()
    }
}
