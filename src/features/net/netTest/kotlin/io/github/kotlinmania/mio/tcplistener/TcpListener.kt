// port-lint: tests tests/tcp_listener.rs
package io.github.kotlinmania.mio.tcplistener

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.tcplistener.util.ExpectEvent
import io.github.kotlinmania.mio.tcplistener.util.anyLocalAddress
import io.github.kotlinmania.mio.tcplistener.util.anyLocalIpv6Address
import io.github.kotlinmania.mio.tcplistener.util.assertSend
import io.github.kotlinmania.mio.tcplistener.util.assertSocketCloseOnExec
import io.github.kotlinmania.mio.tcplistener.util.assertSocketNonBlocking
import io.github.kotlinmania.mio.tcplistener.util.assertSync
import io.github.kotlinmania.mio.tcplistener.util.assertWouldBlock
import io.github.kotlinmania.mio.tcplistener.util.expectEvents
import io.github.kotlinmania.mio.tcplistener.util.expectNoEvents
import io.github.kotlinmania.mio.tcplistener.util.init
import io.github.kotlinmania.mio.tcplistener.util.initWithPoll
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.net.TcpStream
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle

public val ID1: Token = Token(0)

public val ID2: Token = Token(1)

internal fun smokeTestTcpListener(addr: SocketAddr, makeListener: (SocketAddr) -> Result<TcpListener, Error>) {
    var (poll, events) = initWithPoll()
    val listener = makeListener(addr).unwrap()
    val address = listener.localAddr().unwrap()
    assertSocketNonBlocking(listener)
    assertSocketCloseOnExec(listener)
    poll.registry().register(listener, ID1, Interest.READABLE).expect("unable to register TCP listener")
    val barrier = Barrier.new(2)
    val threadHandle = startConnections(address, 1, barrier.clone())
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    // Expect a single connection.
    var (stream, peerAddress) = listener.accept().expect("unable to accept connection")
    check(peerAddress.ip().isLoopback())
    check(stream.peerAddr().unwrap() == peerAddress)
    check(stream.localAddr().unwrap() == address)
    // Expect the stream to be non-blocking.
    val buf = MutableList(20) { 0 }
    assertWouldBlock(stream.read(buf))
    // Expect no more connections.
    assertWouldBlock(listener.accept())
    check(listener.takeError().unwrap() == null)
    barrier.wait()
    threadHandle.join().expect("unable to join thread")
}

/**
 * Start `nConnections` connections to `address`. If a `barrier` is provided
 * it will wait on it after each connection is made before it is dropped.
 */
internal fun startConnections(address: SocketAddr, nConnections: Int, barrier: Barrier): JoinHandle<Unit> =
    spawn({
        for (unused in 0 until nConnections) {
            val conn = TcpStream.connect(address).unwrap()
            barrier.wait()
            drop(conn)
        }
    })

public class TcpListenerTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<TcpListener>()
        assertSync<TcpListener>()
    }

    @kotlin.test.Test
    public fun tcpListener() {
        smokeTestTcpListener(anyLocalAddress(), TcpListener::bind)
    }

    @kotlin.test.Test
    public fun tcpListenerIpv6() {
        smokeTestTcpListener(anyLocalIpv6Address(), TcpListener::bind)
    }

    @kotlin.test.Test
    public fun tcpListenerStd() {
        smokeTestTcpListener(anyLocalAddress(), { addr: SocketAddr ->
            val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind(addr).unwrap()
            listener.setNonblocking(true).unwrap()
            Result.Ok<TcpListener, Error>(TcpListener.fromStd(listener))
        })
    }

    @kotlin.test.Test
    public fun setGetTtl() {
        // set TTL, get TTL, make sure it has the expected value
        val TTL: UInt = 10u
        init()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        listener.setTtl(TTL).unwrap()
        check(listener.ttl().unwrap() == TTL)
        check(listener.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun getTtlWithoutPreviousSet() {
        init()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        // expect a get TTL to work w/o any previous setTtl
        listener.ttl().expect("unable to get TTL for TCP listener")
        check(listener.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun rawFd() {
        init()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        val rawFd1 = listener.asRawFd()
        val rawFd2 = listener.intoRawFd()
        check(rawFd1 == rawFd2)
        val listener1 = TcpListener.fromRawFd(rawFd2)
        check(listener1.asRawFd() == rawFd1)
        check(listener1.localAddr().unwrap() == address)
    }

    @kotlin.test.Test
    public fun registering() {
        var (poll, events) = initWithPoll()
        val stream = TcpListener.bind(anyLocalAddress()).unwrap()
        poll.registry().register(stream, ID1, Interest.READABLE).expect("unable to register TCP listener")
        expectNoEvents(poll, events)
        // NOTE: more tests are done in the smoke tests above.
    }

    @kotlin.test.Test
    public fun reregister() {
        var (poll, events) = initWithPoll()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        poll.registry().reregister(listener, ID2, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadHandle = startConnections(address, 1, barrier.clone())
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(ID2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val (stream, peerAddress) = listener.accept().expect("unable to accept connection")
        check(peerAddress.ip().isLoopback())
        check(stream.peerAddr().unwrap() == peerAddress)
        check(stream.localAddr().unwrap() == address)
        assertWouldBlock(listener.accept())
        check(listener.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    @kotlin.test.Test
    public fun noEventsAfterDeregister() {
        var (poll, events) = initWithPoll()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadHandle = startConnections(address, 1, barrier.clone())
        poll.registry().deregister(listener).unwrap()
        expectNoEvents(poll, events)
        // Should still be able to accept the connection.
        val (stream, peerAddress) = listener.accept().expect("unable to accept connection")
        check(peerAddress.ip().isLoopback())
        check(stream.peerAddr().unwrap() == peerAddress)
        check(stream.localAddr().unwrap() == address)
        assertWouldBlock(listener.accept())
        check(listener.takeError().unwrap() == null)
        barrier.wait()
        threadHandle.join().expect("unable to join thread")
    }

    /**
     * This tests reregister on successful accept works
     */
    @kotlin.test.Test
    public fun tcpListenerTwoStreams() {
        var (poll1, events) = initWithPoll()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val address = listener.localAddr().unwrap()
        val barrier = Barrier.new(3)
        val threadHandle1 = startConnections(address, 1, barrier.clone())
        poll1.registry().register(listener, ID1, Interest.READABLE).unwrap()
        expectEvents(poll1, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val (stream, peerAddress) = listener.accept().expect("unable to accept connection")
            check(peerAddress.ip().isLoopback())
            check(stream.peerAddr().unwrap() == peerAddress)
            check(stream.localAddr().unwrap() == address)
        }
        assertWouldBlock(listener.accept())
        val threadHandle2 = startConnections(address, 1, barrier.clone())
        expectEvents(poll1, events, Vec.from(listOf(ExpectEvent.new(ID1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val (stream1, peerAddress1) = listener.accept().expect("unable to accept connection")
            check(peerAddress1.ip().isLoopback())
            check(stream1.peerAddr().unwrap() == peerAddress1)
            check(stream1.localAddr().unwrap() == address)
        }
        expectNoEvents(poll1, events)
        barrier.wait()
        threadHandle1.join().expect("unable to join thread")
        threadHandle2.join().expect("unable to join thread")
    }
}
