// port-lint: tests tests/registering.rs
package io.github.kotlinmania.mio.registering

import io.github.kotlinmania.log.debug
import io.github.kotlinmania.log.info
import io.github.kotlinmania.log.trace
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.net.udp.UdpSocket
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.registering.util.anyLocalAddress
import io.github.kotlinmania.mio.registering.util.assertError
import io.github.kotlinmania.mio.registering.util.init
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.thread.functions.sleep

public val SERVER: Token = Token(0)

public val CLIENT: Token = Token(1)

public open class TestHandler(
    public var server: TcpListener,
    public var client: TcpStream,
    public var state: Int,
) {
    public open fun handleRead(registry: Registry, token: Token) {
        when (token) {
            SERVER -> {
                trace("handle_read; token=SERVER")
                val sock = this.server.accept().unwrap().first
                when (val matchVal = sock.write("foobar".encodeToByteArray().map { it.toUByte() })) {
                    is Result.Err -> {
                        val err = matchVal.errValue()
                        if (err.kind() != ErrorKind.WouldBlock) {
                            error("unexpected error writing to connection: $err")
                        }
                    }
                    else -> {}
                }
            }
            CLIENT -> {
                trace("handle_read; token=CLIENT")
                check(this.state == 0) { "unexpected state ${this.state}" }
                this.state = 1
                registry.reregister(this.client, CLIENT, Interest.WRITABLE).unwrap()
            }
            else -> error("unexpected token")
        }
    }

    public open fun handleWrite(registry: Registry, token: Token) {
        debug("handle_write; token={token:?}; state={:?}", this.state)
        check(token == CLIENT) { "unexpected token $token" }
        check(this.state == 1) { "unexpected state ${this.state}" }
        this.state = 2
        registry.deregister(this.client).unwrap()
        registry.deregister(this.server).unwrap()
    }

    public companion object {
        public fun new(srv: TcpListener, cli: TcpStream): TestHandler = TestHandler(server = srv, client = cli, state = 0)
    }
}

public class RegisteringTests {
    @kotlin.test.Test
    public fun registerDeregister() {
        init()
        debug("Starting TEST_REGISTER_DEREGISTER")
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(1024)
        val server = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = server.localAddr().unwrap()
        info("register server socket")
        poll.registry().register(server, SERVER, Interest.READABLE).unwrap()
        val client = TcpStream.connect(addr).unwrap()
        // Register client socket only as writable
        poll.registry().register(client, CLIENT, Interest.READABLE).unwrap()
        val handler = TestHandler.new(server, client)
        while (true) {
            poll.poll(events, null).unwrap()
            when (val matchVal = events.iter().next()) {
                null -> {}
                else -> {
                    val event = matchVal
                    if (event.isReadable()) {
                        handler.handleRead(poll.registry(), event.token())
                    }
                    if (event.isWritable()) {
                        handler.handleWrite(poll.registry(), event.token())
                        break
                    }
                }
            }
        }
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        check(events.iter().next() == null)
    }

    @kotlin.test.Test
    public fun reregisterDifferentInterestWithoutPoll() {
        val TIMEOUT: Duration = Duration.fromMillis(200uL)
        init()
        val events = Events.withCapacity(1024)
        val poll = Poll.new().unwrap()
        // Create the listener
        val l = TcpListener.bind("127.0.0.1:0".parse().unwrap()).unwrap()
        // Register the listener with `Poll`
        poll.registry().register(l, Token(0), Interest.READABLE).unwrap()
        val s1 = TcpStream.connect(l.localAddr().unwrap()).unwrap()
        poll.registry().register(s1, Token(2), Interest.READABLE).unwrap()
        sleep(TIMEOUT)
        poll.registry().reregister(l, Token(0), Interest.WRITABLE).unwrap()
        poll.poll(events, TIMEOUT).unwrap()
        check(events.iter().next() == null)
    }

    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun tcpRegisterMultipleEventLoops() {
        init()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = listener.localAddr().unwrap()
        val poll1 = Poll.new().unwrap()
        poll1.registry().register(listener, Token(0), Interest.READABLE or Interest.WRITABLE).unwrap()
        val poll2 = Poll.new().unwrap()
        // Try registering the same socket with the initial one
        val res = poll2.registry().register(listener, Token(0), Interest.READABLE or Interest.WRITABLE)
        assertError(res, "I/O source already registered with a `Registry`")
        // Try the stream
        val stream = TcpStream.connect(addr).unwrap()
        poll1.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE).unwrap()
        val res1 = poll2.registry().register(stream, Token(1), Interest.READABLE or Interest.WRITABLE)
        assertError(res1, "I/O source already registered with a `Registry`")
    }

    // Check is only present when debug assertions are enabled.
    @kotlin.test.Test
    public fun udpRegisterMultipleEventLoops() {
        init()
        val socket = UdpSocket.bind(anyLocalAddress()).unwrap()
        val poll1 = Poll.new().unwrap()
        poll1.registry().register(socket, Token(0), Interest.READABLE or Interest.WRITABLE).unwrap()
        val poll2 = Poll.new().unwrap()
        // Try registering the same socket with the initial one
        val res = poll2.registry().register(socket, Token(0), Interest.READABLE or Interest.WRITABLE)
        assertError(res, "I/O source already registered with a `Registry`")
    }

    @kotlin.test.Test
    public fun registeringAfterDeregistering() {
        init()
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(8)
        val server = TcpListener.bind(anyLocalAddress()).unwrap()
        poll.registry().register(server, SERVER, Interest.READABLE).unwrap()
        poll.registry().deregister(server).unwrap()
        poll.registry().register(server, SERVER, Interest.READABLE).unwrap()
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        check(events.isEmpty())
    }
}
