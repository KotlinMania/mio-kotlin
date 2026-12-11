// port-lint: tests tests/poll.rs
package io.github.kotlinmania.mio.poll

import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.net.udp.UdpSocket
import io.github.kotlinmania.mio.poll.util.ExpectEvent
import io.github.kotlinmania.mio.poll.util.anyLocalAddress
import io.github.kotlinmania.mio.poll.util.assertSend
import io.github.kotlinmania.mio.poll.util.assertSync
import io.github.kotlinmania.mio.poll.util.assertWouldBlock
import io.github.kotlinmania.mio.poll.util.expectEvents
import io.github.kotlinmania.mio.poll.util.expectNoEvents
import io.github.kotlinmania.mio.poll.util.init
import io.github.kotlinmania.mio.poll.util.initWithPoll
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.sleep
import io.github.kotlinmania.rustlang.std.thread.functions.spawn

public val ID1: Token = Token(1)

public val ID2: Token = Token(2)

public val ID3: Token = Token(3)

/**
 * Call all registration operations, ending with `source` being registered with `token` and `finalInterests`.
 */
public fun registryOpsFlow(registry: Registry, source: Source, token: Token, initInterests: Interest, finalInterests: Interest): Result<Unit, Error> {
    registry.register(source, token, initInterests).unwrap()
    registry.deregister(source).unwrap()
    registry.register(source, token, initInterests).unwrap()
    return registry.reregister(source, token, finalInterests)
}

public open class TestEventSource internal constructor(
    registrationsCtorArg: Vec<Pair<Token, Interest>, Global>,
    reregistrationsCtorArg: Vec<Pair<Token, Interest>, Global>,
    public var deregisterCount: Int,
) : Source {
    public var registrations: Vec<Pair<Token, Interest>, Global> = registrationsCtorArg
        internal set

    public var reregistrations: Vec<Pair<Token, Interest>, Global> = reregistrationsCtorArg
        internal set

    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> {
        this.registrations.push(Pair(token, interests))
        return Result.Ok<Unit, Error>(Unit)
    }

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> {
        this.reregistrations.push(Pair(token, interests))
        return Result.Ok<Unit, Error>(Unit)
    }

    public override fun deregister(registry: Registry): Result<Unit, Error> {
        this.deregisterCount += 1
        return Result.Ok<Unit, Error>(Unit)
    }

    public companion object {
        public operator fun invoke(
            registrations: Vec<Pair<Token, Interest>, Global>,
            reregistrations: Vec<Pair<Token, Interest>, Global>,
            deregisterCount: Int,
        ): TestEventSource = TestEventSource(
            registrationsCtorArg = registrations,
            reregistrationsCtorArg = reregistrations,
            deregisterCount = deregisterCount,
        )

        public fun new(): TestEventSource = TestEventSource(registrations = Vec.new<Pair<Token, Interest>>(NativeHandleTypeLayout<Pair<Token, Interest>>()), reregistrations = Vec.new<Pair<Token, Interest>>(NativeHandleTypeLayout<Pair<Token, Interest>>()), deregisterCount = 0)
    }
}

public open class ErroneousTestEventSource : Source {
    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = Result.Err<Unit, Error>(Error.new(ErrorKind.Other, "register"))

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = Result.Err<Unit, Error>(Error.new(ErrorKind.Other, "reregister"))

    public override fun deregister(registry: Registry): Result<Unit, Error> = Result.Err<Unit, Error>(Error.new(ErrorKind.Other, "deregister"))

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<ErroneousTestEventSource> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "ErroneousTestEventSource",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    ErroneousTestEventSource()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<ErroneousTestEventSource> = TYPE_LAYOUT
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
        check(err.toString().contains(expectedMsg)) { "wanted: $err, got: $expectedMsg" }
    } }
}

public class PollTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<Events>()
        assertSync<Events>()
        assertSync<Poll>()
        assertSend<Poll>()
        assertSync<Registry>()
        assertSend<Registry>()
    }

    @kotlin.test.Test
    public fun runOnceWithNothing() {
        init()
        val events = Events.withCapacity(16)
        val poll = Poll.new().unwrap()
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
    }

    @kotlin.test.Test
    public fun addThenDrop() {
        init()
        val events = Events.withCapacity(16)
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val poll = Poll.new().unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        drop(listener)
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
    }

    @kotlin.test.Test
    public fun zeroDurationPollsEvents() {
        init()
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(16)
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        val streams: Vec<TcpStream, Global> =
            Vec.from((0 until 3).map({ n ->
                var stream = TcpStream.connect(addr).unwrap()
                poll.registry().register(stream, Token(n), Interest.WRITABLE).unwrap()
                stream
            }).toList(), NativeHandleTypeLayout<TcpStream>())
        // Ensure the TcpStreams have some time to connection and for the events to
        // show up.
        sleep(Duration.fromMillis(10uL))
        // Even when passing a zero duration timeout we still want do the system
        // call.
        poll.poll(events, Duration.fromNanos(0uL)).unwrap()
        check(!events.isEmpty())
        // Both need to live until here.
        drop(streams)
        drop(listener)
    }

    @kotlin.test.Test
    public fun pollClosesFd() {
        init()
        for (unused in 0 until 2000) {
            val poll = Poll.new().unwrap()
            val events = Events.withCapacity(4)
            poll.poll(events, Duration.fromMillis(0uL)).unwrap()
            drop(poll)
        }
    }

    @kotlin.test.Test
    public fun readinessIsReregisteredAfterWouldBlock() {
        // Solaris event ports disassociate an fd after delivering an event. Ensure
        // readiness is observed again after the source is drained to WouldBlock.
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        val client = io.github.kotlinmania.rustlang.std.net.TcpStream.connect(addr).unwrap()
        var (server, _) = listener.accept().unwrap()
        client.setNonblocking(true).unwrap()
        val client1 = TcpStream.fromStd(client)
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(8)
        poll.registry().register(client1, ID1, Interest.READABLE).unwrap()
        server.writeAll("hello".encodeToByteArray()).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(16) { 0 }
        check(client1.read(buf).unwrap() == 5)
        assertWouldBlock(client1.read(buf))
        expectNoEvents(poll, events)
        server.writeAll("again".encodeToByteArray()).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun dropCancelsInterestAndShutsDown() {
        init()
        val listener = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                var stream =
                    (listener
                        .incoming()
                        .next())!!
                        .unwrap()
                // SO_RCVTIMEO not supported on GNU/Hurd
                stream.setReadTimeout(Duration.fromSecs(5uL)).expect("set_read_timeout")
                run {
                    val matchVal = stream.read(MutableList(16) { 0 })
                    when {
                        matchVal is Result.Ok && matchVal.okValue() == 0 -> Unit
                        matchVal is Result.Ok -> {
                            val n = matchVal.okValue()
                            error("unexpected read of $n bytes")
                        }
                        matchVal is Result.Err -> {
                            val err = matchVal.errValue()
                            if (err.kind() != ErrorKind.UnexpectedEof) {
                                error("$err")
                            }
                        }
                        else -> error("unreachable")
                    }
                }
            })
        val poll = Poll.new().unwrap()
        val stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        val events = Events.withCapacity(16)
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
    public fun registryBehindArc() {
        // `Registry` should work behind an `Arc`, being `Sync` and `Send`.
        init()
        val poll = Poll.new().unwrap()
        val registry = poll.registry().tryClone().unwrap()
        val events = Events.withCapacity(128)
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        val barrier = Barrier.new(3)
        val registry2 = registry
        val registry3 = registry
        val barrier2 = barrier
        val barrier3 = barrier
        val handle1 =
            spawn({
                registry2.register(listener, Token(0), Interest.READABLE).unwrap()
                barrier2.wait()
            })
        val handle2 =
            spawn({
                var stream = TcpStream.connect(addr).unwrap()
                registry3.register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
                barrier3.wait()
            })
        poll.poll(events, Duration.fromMillis(1000uL)).unwrap()
        check(events.iter().count() >= 1)
        // Let the threads return.
        barrier.wait()
        handle1.join().unwrap()
        handle2.join().unwrap()
    }

    @kotlin.test.Test
    public fun registryOperationsAreThreadSafe() {
        var (poll, events) = initWithPoll()
        val registry = poll.registry().tryClone().unwrap()
        val registry1 = registry
        val registry2 = registry
        val registry3 = registry
        val barrier = Barrier.new(4)
        val barrier1 = barrier
        val barrier2 = barrier
        val barrier3 = barrier
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        // Expect that multiple register/deregister/reregister work fine on multiple
        // threads. Main thread will wait before the expectEvents for all other 3
        // threads to do their work. Otherwise expectEvents timeout might be too short
        // for all threads to complete, and call might fail.
        val handle1 =
            spawn({
                registryOpsFlow(registry1, listener, ID1, Interest.READABLE, Interest.READABLE).unwrap()
                barrier1.wait()
                barrier1.wait()
            })
        val handle2 =
            spawn({
                var udpSocket = UdpSocket.bind(anyLocalAddress()).unwrap()
                registryOpsFlow(registry2, udpSocket, ID2, Interest.WRITABLE, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
                barrier2.wait()
                barrier2.wait()
            })
        val handle3 =
            spawn({
                var stream = TcpStream.connect(addr).unwrap()
                registryOpsFlow(registry3, stream, ID3, Interest.READABLE, Interest.READABLE or Interest.WRITABLE).unwrap()
                barrier3.wait()
                barrier3.wait()
            })
        // wait for threads to finish before expectEvents
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE), ExpectEvent.new(ID2, Interest.WRITABLE), ExpectEvent.new(ID3, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Let the threads return.
        barrier.wait()
        handle1.join().unwrap()
        handle2.join().unwrap()
        handle3.join().unwrap()
    }

    @kotlin.test.Test
    public fun registerDuringPoll() {
        var (poll, events) = initWithPoll()
        val registry = poll.registry().tryClone().unwrap()
        val barrier = Barrier.new(2)
        val barrier1 = barrier
        val handle1 =
            spawn({
                var stream = UdpSocket.bind(anyLocalAddress()).unwrap()
                barrier1.wait()
                // Get closer to "trying" to register during a poll by doing a short
                // sleep before register to give main thread enough time to start
                // waiting the 5 sec long poll.
                sleep(Duration.fromMillis(200uL))
                registry.register(stream, ID1, Interest.WRITABLE).unwrap()
                barrier1.wait()
                drop(stream)
            })
        // Unlock the thread, allow it to register the `UdpSocket`.
        barrier.wait()
        // Concurrently (at least we attempt to) call `Poll.poll`.
        poll.poll(events, Duration.fromSecs(5uL)).unwrap()
        val iter = events.iter()
        val event = (iter.next() ?: error("expect an event"))
        check(event.token() == ID1)
        check(event.isWritable())
        check(iter.next() == null) { "unexpected extra event" }
        barrier.wait()
        handle1.join().unwrap()
    }

    // This test checks the following reregister constraints:
    // - `reregister` arguments fully override the previous values. In other
    // words, if a socket is registered with `READABLE` interest and the call
    // to `reregister` specifies `WRITABLE`, then read interest is no longer
    // requested for the handle.
    // - `reregister` can use the same token as `register`
    // - `reregister` can use different token from `register`
    // - multiple `reregister` are ok
    @kotlin.test.Test
    public fun reregisterInterestTokenUsage() {
        var (poll, events) = initWithPoll()
        val udpSocket = UdpSocket.bind(anyLocalAddress()).unwrap()
        poll.registry().register(udpSocket, ID1, Interest.READABLE).expect("unable to register listener")
        poll.registry().reregister(udpSocket, ID1, Interest.READABLE).expect("unable to register listener")
        poll.registry().reregister(udpSocket, ID2, Interest.WRITABLE).expect("unable to register listener")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    // This test checks the following register constraint:
    // The event source must **not** have been previously registered with this
    // instance of `Poll`, otherwise the behavior is unspecified.
    //
    // This test is done on Windows and epoll platforms where registering a
    // source twice is defined behavior that fail with an error code.
    //
    // On kqueue platforms registering twice (not *re*registering) works, but that
    // is not a test goal, so it is not tested.
    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun doubleRegisterDifferentToken() {
        init()
        val poll = Poll.new().unwrap()
        val listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        poll.registry().register(listener, Token(0), Interest.READABLE).unwrap()
        assertError(poll.registry().register(listener, Token(1), Interest.READABLE), "already registered")
    }

    @kotlin.test.Test
    public fun pollOkAfterCancellingPendingOps() {
        var (poll, events) = initWithPoll()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        val registry = poll.registry().tryClone().unwrap()
        val registry1 = registry
        val barrier = Barrier.new(2)
        val barrier1 = barrier
        registry.register(listener, ID1, Interest.READABLE).unwrap()
        // Call a dummy poll just to submit an afd poll request
        poll.poll(events, Duration.fromMillis(0uL)).unwrap()
        // This reregister will cancel the previous pending poll op.
        // The token is different from the register done above, so it can ensure
        // the proper event got returned expectEvents below.
        registry.reregister(listener, ID2, Interest.READABLE).unwrap()
        val handle =
            spawn({
                var stream = TcpStream.connect(address).unwrap()
                barrier1.wait()
                registry1.register(stream, ID3, Interest.WRITABLE).unwrap()
                barrier1.wait()
            })
        // listener ready to accept stream? getting `READABLE` here means the
        // cancelled poll op was cleared, another poll request was submitted
        // which resulted in returning this event
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        listener.accept().unwrap()
        barrier.wait()
        // for the sake of completeness check stream `WRITABLE`
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID3, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().expect("unable to join thread")
    }

    // This test checks the following reregister constraint:
    // The event source must have previously been registered with this instance
    // of `Poll`, otherwise the behavior is unspecified.
    //
    // This test is done on Windows and epoll platforms where reregistering a
    // source without a previous register is defined behavior that fail with an
    // error code.
    //
    // On kqueue platforms reregistering w/o registering works but that's not a
    // test goal, so it is not tested.
    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun reregisterWithoutRegister() {
        val poll = Poll.new().expect("unable to create Poll instance")
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        assertError(poll.registry().reregister(listener, ID1, Interest.READABLE), "not registered")
    }

    // This test checks the following register/deregister constraint:
    // The event source must have previously been registered with this instance
    // of `Poll`, otherwise the behavior is unspecified.
    //
    // This test is done on Windows and epoll platforms where deregistering a
    // source without a previous register is defined behavior that fail with an
    // error code.
    //
    // On kqueue platforms deregistering w/o registering works but that's not a
    // test goal, so it is not tested.
    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun deregisterWithoutRegister() {
        val poll = Poll.new().expect("unable to create Poll instance")
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        assertError(poll.registry().deregister(listener), "not registered")
    }

    @kotlin.test.Test
    public fun pollRegistration() {
        init()
        val poll = Poll.new().unwrap()
        val registry = poll.registry()
        val source = TestEventSource.new()
        val token = Token(0)
        val interests = Interest.READABLE
        registry.register(source, token, interests).unwrap()
        check(source.registrations.len() == 1)
        check(source.registrations.first() == Pair(token, interests))
        check(source.reregistrations.isEmpty())
        check(source.deregisterCount == 0)
        val reToken = Token(0)
        val reInterests = Interest.READABLE
        registry.reregister(source, reToken, reInterests).unwrap()
        check(source.registrations.len() == 1)
        check(source.reregistrations.len() == 1)
        check(source.reregistrations.first() == Pair(reToken, reInterests))
        check(source.deregisterCount == 0)
        registry.deregister(source).unwrap()
        check(source.registrations.len() == 1)
        check(source.reregistrations.len() == 1)
        check(source.deregisterCount == 1)
    }

    @kotlin.test.Test
    public fun pollErroneousRegistration() {
        init()
        val poll = Poll.new().unwrap()
        val registry = poll.registry()
        val source = ErroneousTestEventSource()
        val token = Token(0)
        val interests = Interest.READABLE
        assertError(registry.register(source, token, interests), "register")
        assertError(registry.reregister(source, token, interests), "reregister")
        assertError(registry.deregister(source), "deregister")
    }
}
