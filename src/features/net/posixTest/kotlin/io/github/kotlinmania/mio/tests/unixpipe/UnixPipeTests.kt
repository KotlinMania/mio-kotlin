// port-lint: tests tests/unix_pipe.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.tests.unixpipe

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
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.unix.pipe.Receiver
import io.github.kotlinmania.mio.sys.unix.pipe.Sender
import io.github.kotlinmania.mio.sys.unix.pipe.new
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.unix.pipe
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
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
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.fs.createDirAll
import io.github.kotlinmania.rustlang.std.fs.removeDirAll
import io.github.kotlinmania.rustlang.std.os.fd.AsRawFd
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.process.Command
import io.github.kotlinmania.rustlang.std.process.Stdio
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.rustlang.std.thread.functions.spawn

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

public val DATA1: UByteArray = "Hello world".encodeToByteArray().toUByteArray()

public val RECEIVER: Token = Token(0)

public val SENDER: Token = Token(1)

/**
 * Expected a closed event. If `read` is true is checks for `isReadClosed`,
 * otherwise for `isWriteClosed`.
 */
public fun expectOneClosedEvent(poll: Poll, events: Events, token: Token, read: Boolean) {
    poll.poll(events, Duration.fromSecs(1uL)).unwrap()
    var iter = events.iter()
    val event = iter.next()!!
    check(event.token() == token)
    if (read) {
        check(event.isReadClosed()) { "expected closed or error, event: $event" }
    } else {
        check(event.isWriteClosed()) { "expected closed or error, event: $event" }
    }
    check(iter.next() == null)
}

public class UnixPipeTests {
    @kotlin.test.Test
    public fun smoke() {
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(8)
        var (sender, receiver) = new().unwrap()
        val buf = MutableList(20) { 0 }
        assertWouldBlock(receiver.read(buf))
        poll.registry().register(receiver, RECEIVER, Interest.READABLE).unwrap()
        poll.registry().register(sender, SENDER, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(SENDER, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val n = sender.write(DATA1).unwrap()
        check(n == DATA1.size)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(RECEIVER, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val n1 = receiver.read(buf).unwrap()
        check(n1 == DATA1.size)
        check(buf[0 until n1] == DATA1)
    }

    @kotlin.test.Test
    public fun eventWhenSenderIsDropped() {
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(8)
        var (sender, receiver) = new().unwrap()
        poll.registry().register(receiver, RECEIVER, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadBarrier = barrier.clone()
        val handle = spawn({
            val n = sender.write(DATA1).unwrap()
            check(n == DATA1.size)
            threadBarrier.wait()
            threadBarrier.wait()
            drop(sender)
            threadBarrier.wait()
        })
        barrier.wait()
        // Wait for the write to complete.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(RECEIVER, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        // Unblock the thread.
        barrier.wait()
        // Wait until the sending end is dropped.
        expectOneClosedEvent(poll, events, RECEIVER, true)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun eventWhenReceiverIsDropped() {
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(8)
        var (sender, receiver) = new().unwrap()
        poll.registry().register(sender, SENDER, Interest.WRITABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadBarrier = barrier.clone()
        val handle = spawn({
            threadBarrier.wait()
            drop(receiver)
            threadBarrier.wait()
        })
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(SENDER, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        // Unblock the thread.
        barrier.wait()
        // Wait until the receiving end is dropped.
        expectOneClosedEvent(poll, events, SENDER, false)
        handle.join().unwrap()
    }

    // Emscripten/wasm has no fork/exec, so no subprocesses.
    @kotlin.test.Test
    public fun fromChildProcessIo() {
        // `cat` simply echo everything that we write via standard in.
        var child = Command.new("cat").stdin(Stdio.piped()).stdout(Stdio.piped()).spawn().expect("failed to start `cat` command")
        var sender = Sender.from(child.stdin.take()!!)
        var receiver = Receiver.from(child.stdout.take()!!)
        var poll = Poll.new().unwrap()
        var events = Events.withCapacity(8)
        poll.registry().register(receiver, RECEIVER, Interest.READABLE).unwrap()
        poll.registry().register(sender, SENDER, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(SENDER, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val n = sender.write(DATA1).unwrap()
        check(n == DATA1.size)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(RECEIVER, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        val n1 = receiver.read(buf).unwrap()
        check(n1 == DATA1.size)
        check(buf[0 until n1] == DATA1)
        drop(sender)
        expectOneClosedEvent(poll, events, RECEIVER, true)
        child.wait().unwrap()
    }

    @kotlin.test.Test
    public fun nonblockingChildProcessIo() {
        // `cat` simply echo everything that we write via standard in.
        var child = Command.new("cat").stdin(Stdio.piped()).stdout(Stdio.piped()).spawn().expect("failed to start `cat` command")
        val sender = Sender.from(child.stdin.take()!!)
        var receiver = Receiver.from(child.stdout.take()!!)
        receiver.setNonblocking(true).unwrap()
        val buf = MutableList(20) { 0 }
        assertWouldBlock(receiver.read(buf))
        drop(sender)
        child.wait().unwrap()
    }
}
