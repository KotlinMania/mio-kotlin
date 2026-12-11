// port-lint: tests tests/tcp_stream.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.tcpstream

import io.github.kotlinmania.libc.MSG_OOB
import io.github.kotlinmania.libc.send
import io.github.kotlinmania.mio.Interest
import io.github.kotlinmania.mio.Token
import io.github.kotlinmania.mio.net.TcpStream
import io.github.kotlinmania.mio.tcplistener.tcpListener
import io.github.kotlinmania.mio.tcpstream.util.ExpectEvent
import io.github.kotlinmania.mio.tcpstream.util.Readiness
import io.github.kotlinmania.mio.tcpstream.util.anyLocalAddress
import io.github.kotlinmania.mio.tcpstream.util.anyLocalIpv6Address
import io.github.kotlinmania.mio.tcpstream.util.assertSend
import io.github.kotlinmania.mio.tcpstream.util.assertSocketCloseOnExec
import io.github.kotlinmania.mio.tcpstream.util.assertSocketNonBlocking
import io.github.kotlinmania.mio.tcpstream.util.assertSync
import io.github.kotlinmania.mio.tcpstream.util.assertWouldBlock
import io.github.kotlinmania.mio.tcpstream.util.expectEvents
import io.github.kotlinmania.mio.tcpstream.util.expectNoEvents
import io.github.kotlinmania.mio.tcpstream.util.init
import io.github.kotlinmania.mio.tcpstream.util.initWithPoll
import io.github.kotlinmania.mio.tcpstream.util.setLingerZero
import io.github.kotlinmania.mio.util.checkedWrite
import io.github.kotlinmania.mio.util.expectRead
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSliceMut
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.net.parser.fromStrSocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.rustlang.std.os.fd.AsRawFd
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.sync.mpsc.channel
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.WSAECONNABORTED
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.WSAESHUTDOWN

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
    val stream = makeStream(addr1).unwrap()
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
    check(stream
        .localAddr()
        .unwrap()
        .ip()
        .isLoopback())
    checkedWrite(stream.write(DATA1))
    stream.flush().unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    expectRead(stream.peek(buf), DATA1)
    expectRead(stream.read(buf), DATA1)
    check(stream.takeError().unwrap() == null)
    assertWouldBlock(stream.read(buf))
    val bufs = mutableListOf(IoSlice.new(DATA1), IoSlice.new(DATA2))
    val n = stream.writeVectored(bufs).expect("unable to write vectored to stream")
    check(n == DATA1.size + DATA2.size)
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf1 = MutableList(DATA1_LEN) { 1 }
    val buf2 = MutableList(DATA2_LEN + 1) { 2 }
    val bufs1 = mutableListOf(IoSliceMut.new(buf1), IoSliceMut.new(buf2))
    val n1 = stream.readVectored(bufs1).expect("unable to read vectored from stream")
    check(n1 == DATA1.size + DATA2.size)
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
    val threadHandle =
        spawn({
            val listener = TcpListener.bind(addr).unwrap()
            val localAddress = listener.localAddr().unwrap()
            sender.send(localAddress).unwrap()
            val buf = MutableList(128) { 0 }
            for (unused in 0 until nConnections) {
                var (stream, _) = listener.accept().unwrap()
                while (true) {
                    val n =
                        stream.read(buf).orElse({ err -> when {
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
                    checkedWrite(stream.write(buf[0 until n]))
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
    val threadHandle =
        spawn({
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

internal fun <S : AsRawFd> sendOobData(stream: S, data: List<UByte>): Result<Int, Error> =
    run {
        val res = send(stream.asRawFd(), data.asPtr(), data.size, MSG_OOB)
        if (res == -1) {
            Result.Err<Int, Error>(Error.lastOsError())
        } else {
            Result.Ok<Int, Error>(res.toInt())
        }
    }

internal fun peekUntilOk(buf: UByteArray, stream1: TcpStream, expected: Int, n: Int = buf.size) {
    while (true) {
        val res = stream1.peek(buf)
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

public class TcpStreamTests {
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
        val stream = TcpStream.connect(address).unwrap()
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
        val stream = TcpStream.connect(address).unwrap()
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
        val stream = TcpStream.connect(address).unwrap()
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
        val stream = TcpStream.connect(address).unwrap()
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
        val stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Read).unwrap()
        // Shutting down the reading side is different on each platform. For example
        // on Linux based systems we can still read.
        run {
            val buf = MutableList(20) { 0 }
            expectRead(stream.read(buf), listOf())
        }
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun shutdownWrite() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        val stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA1))
        stream.shutdown(Shutdown.Write).unwrap()
        val err = stream.write(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        // Note: we don't always receive the following event.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Read should be ok.
        val buf = MutableList(20) { 0 }
        expectRead(stream.read(buf), DATA1)
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun shutdownBoth() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        val stream = TcpStream.connect(address).unwrap()
        poll.registry().register(stream, ID1, Interest.WRITABLE.add(Interest.READABLE)).expect("unable to register TCP stream")
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Both).unwrap()
        // Shutting down the reading side is different on each platform. For example
        // on Linux based systems we can still read.
        run {
            val buf = MutableList(20) { 0 }
            expectRead(stream.read(buf), listOf())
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
            check(err.rawOsError() == WSAECONNABORTED || err.rawOsError() == WSAESHUTDOWN)
        }
        drop(stream)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun rawFd() {
        init()
        val (threadHandle, address) = startListener(1, null, false)
        val stream = TcpStream.connect(address).unwrap()
        val address1 = stream.localAddr().unwrap()
        val rawFd1 = stream.asRawFd()
        val rawFd2 = stream.intoRawFd()
        check(rawFd1 == rawFd2)
        val stream1 = TcpStream.fromRawFd(rawFd2)
        check(stream1.asRawFd() == rawFd1)
        check(stream1.localAddr().unwrap() == address1)
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun registering() {
        var (poll, events) = initWithPoll()
        val (threadHandle, address) = echoListener(anyLocalAddress(), 1)
        val stream = TcpStream.connect(address).unwrap()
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
        val stream = TcpStream.connect(address).unwrap()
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
        val stream = TcpStream.connect(address).unwrap()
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
        checkedWrite(stream.write(DATA1))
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
        val stream = TcpStream.connect(sockaddr).unwrap()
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
        val stream = TcpStream.connect(sockaddr).unwrap()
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
        val stream = TcpStream.connect(sockaddr).unwrap()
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
        val stream = TcpStream.connect(sockaddr).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        val serverStream = listener.accept().unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA1))
        // Try to read something.
        assertWouldBlock(stream.read(mutableListOf(0)))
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
        val stream = TcpStream.connect(sockaddr).unwrap()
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
        val listener = TcpListener.bind(addr).unwrap()
        val addr1 = listener.localAddr().unwrap()
        poll.registry().register(listener, Token(0), Interest.READABLE).unwrap()
        val stream = TcpStream.connect(addr1).unwrap()
        poll.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE), ExpectEvent.new(Token(1), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val (sock, _) = listener.accept().unwrap()
        // Prevent the OS from performing a graceful shutdown
        setLingerZero(sock)
        drop(sock)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(1), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun priorityEventOnOobData() {
        var (poll, events) = initWithPoll()
        val addr: SocketAddr = fromStrSocketAddr("127.0.0.1:0").unwrap()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(addr).unwrap()
        val addr1 = listener.localAddr().unwrap()
        val client = TcpStream.connect(addr1).unwrap()
        poll.registry().register(client, Token(0), Interest.READABLE or Interest.PRIORITY).unwrap()
        val (stream, _) = listener.accept().unwrap()
        // Sending out of bound data should trigger priority event.
        sendOobData(stream, DATA1).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Readiness.READABLE or Readiness.PRIORITY)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun peekOk() {
        val buf = UByteArray(2) { 0u.toUByte() }
        var (poll, events) = initWithPoll()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(anyLocalAddress()).unwrap()
        val sockaddr = listener.localAddr().unwrap()
        val threadHandle = spawn({ listener.accept().unwrap() })
        val stream1 = io.github.kotlinmania.rustlang.std.net.TcpStream.connect(sockaddr).unwrap()
        var (stream2, _) = threadHandle.join().unwrap()
        stream1.setNonblocking(true).unwrap()
        val stream11 = TcpStream.fromStd(stream1)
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
        val stream11 = TcpStream.fromStd(stream1)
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
        val stream11 = TcpStream.fromStd(stream1)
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
