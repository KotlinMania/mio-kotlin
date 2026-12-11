// port-lint: tests tests/tcp.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.tcp

import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.*
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.tcp.util.ExpectEvent
import io.github.kotlinmania.mio.tcp.util.anyLocalAddress
import io.github.kotlinmania.mio.tcp.util.assertSend
import io.github.kotlinmania.mio.tcp.util.assertSync
import io.github.kotlinmania.mio.tcp.util.expectEvents
import io.github.kotlinmania.mio.tcp.util.expectNoEvents
import io.github.kotlinmania.mio.tcp.util.init
import io.github.kotlinmania.mio.tcp.util.initWithPoll
import io.github.kotlinmania.mio.tcp.util.setLingerZero
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.util.checkedWrite
import io.github.kotlinmania.mio.util.expectRead
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.sync.mpsc.channel
import io.github.kotlinmania.rustlang.std.thread.functions.sleep
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.time.Instant

public val LISTEN: Token = Token(0)

public val CLIENT: Token = Token(1)

public val SERVER: Token = Token(2)

public open class MyHandler(
    public var listener: TcpListener,
    public var connected: TcpStream,
    public var accepted: TcpStream?,
    public var shutdown: Boolean,
) {
    public companion object
}

public val ID1: Token = Token(1)

public val ID2: Token = Token(2)

public val ID3: Token = Token(3)

public class TcpTests {
    @kotlin.test.Test
    public fun assertSize() {
        // Without debug assertions enabled `TcpListener`, `TcpStream` and
        // `UdpSocket` should have the same size as the system specific socket, i.e.
        // just a file descriptor on Unix platforms.
        check(sizeOf<TcpListener>(typeLayoutT = NativeHandleTypeLayout<TcpListener>()) == sizeOf<io.github.kotlinmania.rustlang.std.net.TcpListener>(typeLayoutT = NativeHandleTypeLayout<io.github.kotlinmania.rustlang.std.net.TcpListener>()))
        check(sizeOf<TcpStream>(typeLayoutT = NativeHandleTypeLayout<TcpStream>()) == sizeOf<io.github.kotlinmania.rustlang.std.net.TcpStream>(typeLayoutT = NativeHandleTypeLayout<io.github.kotlinmania.rustlang.std.net.TcpStream>()))
    }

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
        val poll = Poll.new().unwrap()
        val listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE).unwrap()
        drop(listener)
        val events = Events.withCapacity(128)
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        for (event in events) {
            if (event.token() == Token(1)) {
                error("received ready() on a closed TcpListener")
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
        val handle =
            spawn({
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
        val poll = Poll.new().unwrap()
        val s = TcpStream.connect(addr).unwrap()
        poll.registry().register(s, Token(1), Interest.WRITABLE).unwrap()
        val events = Events.withCapacity(16)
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
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(16)
        val buf = UByteArray(16) { 0u.toUByte() }
        // Create listener
        val listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = listener.localAddr().unwrap()
        // Connect client
        val client = TcpStream.connect(addr).unwrap()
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
        var stream =
            run {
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
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(16)
        val (tx, rx) = channel()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                val (conn, addr1) = listener.accept().unwrap()
                rx.recv().unwrap()
                drop(conn)
            })
        val s = TcpStream.connect(addr).unwrap()
        poll.registry().register(s, Token(0), Interest.READABLE or Interest.WRITABLE).unwrap()
        var waitWritable =
            { while (true) {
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
        val poll = Poll.new().unwrap()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val client = TcpStream.connect(addr).unwrap()
        poll.registry().register(client, Token(0), Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        val (socket, _) = listener.accept().unwrap()
        run {
            val now = Instant.now()
            val events = Events.withCapacity(16)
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
        val events1 = Events.withCapacity(16)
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
                val events2 = Events.withCapacity(16)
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
                val events3 = Events.withCapacity(16)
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
        val server = TcpListener.bind(addr).unwrap()
        val addr1 = server.localAddr().unwrap()
        val poll = Poll.new().unwrap()
        poll.registry().register(server, LISTEN, Interest.READABLE).unwrap()
        val sock = TcpStream.connect(addr1).unwrap()
        poll.registry().register(sock, CLIENT, Interest.READABLE).unwrap()
        val events = Events.withCapacity(1024)
        val handler = MyHandler(listener = server, connected = sock, accepted = null, shutdown = false)
        while (!handler.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                when (event.token()) {
                    LISTEN -> {
                        val sock1 = handler.listener.accept().unwrap().first
                        poll.registry().register(sock1, SERVER, Interest.WRITABLE).unwrap()
                        handler.accepted = sock1
                    }
                    SERVER -> {
                        handler.accepted!!
                            .peerAddr()
                            .unwrap()
                        handler.accepted!!
                            .localAddr()
                            .unwrap()
                        val n =
                            handler.accepted!!
                                .write(listOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte()))
                                .unwrap()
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
        val a = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = a.localAddr().unwrap()
        val s = TcpStream.connect(addr).unwrap()
        val poll = Poll.new().unwrap()
        poll.registry().register(a, Token(1), Interest.READABLE).unwrap()
        poll.registry().register(s, Token(3), Interest.READABLE).unwrap()
        val events = Events.withCapacity(1024)
        while (events.isEmpty()) {
            poll.poll(events, null).unwrap()
        }
        check(events.iter().count() == 1)
        check((events
            .iter()
            .next())!!
            .token() == Token(1))
        val s2 = a.accept().unwrap().first
        poll.registry().register(s2, Token(2), Interest.WRITABLE).unwrap()
        val events1 = Events.withCapacity(1024)
        while (events1.isEmpty()) {
            poll.poll(events1, null).unwrap()
        }
        check(events1.iter().count() == 1)
        check((events1
            .iter()
            .next())!!
            .token() == Token(2))
        s2.writeAll(listOf(1, 2, 3, 4)).unwrap()
        drop(s2)
        poll.registry().reregister(s, Token(3), Interest.READABLE).unwrap()
        val events2 = Events.withCapacity(1024)
        while (events2.isEmpty()) {
            poll.poll(events2, null).unwrap()
        }
        check(events2.iter().count() == 1)
        check((events2
            .iter()
            .next())!!
            .token() == Token(3))
        val buf = MutableList(10) { 0 }
        expectRead(s.read(buf), listOf(1, 2, 3, 4))
    }

    @kotlin.test.Test
    public fun writeThenDeregister() {
        init()
        val a = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = a.localAddr().unwrap()
        val s = TcpStream.connect(addr).unwrap()
        val poll = Poll.new().unwrap()
        poll.registry().register(a, Token(1), Interest.READABLE).unwrap()
        poll.registry().register(s, Token(3), Interest.READABLE).unwrap()
        val events = Events.withCapacity(1024)
        while (events.isEmpty()) {
            poll.poll(events, null).unwrap()
        }
        check(events.iter().count() == 1)
        check((events
            .iter()
            .next())!!
            .token() == Token(1))
        val s2 = a.accept().unwrap().first
        poll.registry().register(s2, Token(2), Interest.WRITABLE).unwrap()
        val events1 = Events.withCapacity(1024)
        while (events1.isEmpty()) {
            poll.poll(events1, null).unwrap()
        }
        check(events1.iter().count() == 1)
        check((events1
            .iter()
            .next())!!
            .token() == Token(2))
        s2.writeAll(listOf(1, 2, 3, 4)).unwrap()
        poll.registry().deregister(s2).unwrap()
        poll.registry().reregister(s, Token(3), Interest.READABLE).unwrap()
        val events2 = Events.withCapacity(1024)
        while (events2.isEmpty()) {
            poll.poll(events2, null).unwrap()
        }
        check(events2.iter().count() == 1)
        check((events2
            .iter()
            .next())!!
            .token() == Token(3))
        val buf = MutableList(10) { 0 }
        expectRead(s.read(buf), listOf(1, 2, 3, 4))
    }

    @kotlin.test.Test
    public fun tcpNoEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        val stream = TcpStream.connect(addr).unwrap()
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
        expectRead(stream.read(buf), listOf(1, 2, 3, 4))
        checkedWrite(stream2.write(listOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte())))
        expectNoEvents(poll, events)
        sleep(Duration.fromMillis(200uL))
        expectRead(stream.read(buf), listOf(1, 2, 3, 4))
        expectNoEvents(poll, events)
    }
}

private object AcceptScope {
    public open class Data(
        public var hit: Boolean,
        public var listener: TcpListener,
        public var shutdown: Boolean,
    ) {
        public companion object
    }

    internal fun run() {
        init()
        var listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                io.github.kotlinmania.rustlang.std.net.TcpStream.connect(addr).unwrap()
            })
        val poll = Poll.new().unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE).unwrap()
        val events = Events.withCapacity(128)
        val data = Data(hit = false, listener = listener, shutdown = false)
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
    public open class Data(
        public var hit: UInt,
        public var shutdown: Boolean,
    ) {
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
        val handle =
            spawn({
                val stream = listener.accept().unwrap()
                rx.recv().unwrap()
                drop(stream)
                tx2.send(Unit).unwrap()
            })
        val poll = Poll.new().unwrap()
        val stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        val events = Events.withCapacity(128)
        val data = Data(hit = 0u, shutdown = false)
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
    ) {
        public companion object
    }

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                var stream = listener.accept().unwrap().first
                val buf = List(1024) { 0 }
                var amt = 0
                while (amt < N) {
                    amt += stream.write(buf).unwrap()
                }
            })
        val poll = Poll.new().unwrap()
        val stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE).unwrap()
        val events = Events.withCapacity(128)
        val data = Data(amt = 0, socket = stream, shutdown = false)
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
    ) {
        public companion object
    }

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                var stream = listener.accept().unwrap().first
                val buf = List(1024) { 0 }
                var amt = 0
                while (amt < N) {
                    amt += stream.write(buf).unwrap()
                }
            })
        val poll = Poll.new().unwrap()
        val stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE).unwrap()
        val events = Events.withCapacity(128)
        val data = Data(amt = 0, socket = stream, shutdown = false)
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
    ) {
        public companion object
    }

    internal fun run() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                var stream = listener.accept().unwrap().first
                val buf = MutableList(1024) { 0 }
                var amt = 0
                while (amt < N) {
                    amt += stream.read(buf).unwrap()
                }
            })
        val poll = Poll.new().unwrap()
        val stream = TcpStream.connect(addr).unwrap()
        poll.registry().register(stream, Token(1), Interest.WRITABLE).unwrap()
        val events = Events.withCapacity(128)
        val data = Data(amt = 0, socket = stream, shutdown = false)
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
    public open class Data(
        public var listener: TcpListener,
        public var shutdown: Boolean,
    ) {
        public companion object
    }

    internal fun run() {
        init()
        val poll = Poll.new().unwrap()
        var listener = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        val s = TcpStream.connect(listener.localAddr().unwrap()).unwrap()
        poll.registry().register(listener, Token(1), Interest.READABLE).unwrap()
        poll.registry().register(s, Token(2), Interest.READABLE).unwrap()
        val events = Events.withCapacity(128)
        val data = Data(listener = listener, shutdown = false)
        while (!data.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.token() == Token(1)) {
                    val s1 = data.listener.accept().unwrap().first
                    poll.registry().register(s1, Token(3), Interest.READABLE or Interest.WRITABLE).unwrap()
                    drop(s1)
                } else if (event.token() == Token(2)) {
                    data.shutdown = true
                }
            }
        }
    }
}
