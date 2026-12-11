// port-lint: tests tests/close_on_drop.rs
package io.github.kotlinmania.mio.closeondrop

import io.github.kotlinmania.log.debug
import io.github.kotlinmania.mio.closeondrop.TestState.AfterRead
import io.github.kotlinmania.mio.closeondrop.TestState.Initial
import io.github.kotlinmania.mio.closeondrop.util.anyLocalAddress
import io.github.kotlinmania.mio.closeondrop.util.init
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.result.Result

public val SERVER: Token = Token(0)

public val CLIENT: Token = Token(1)

public sealed class TestState {
    public data object Initial : TestState()
    public data object AfterRead : TestState()

    public fun rustEquals(other: TestState): Boolean = this == other

    private fun kmDiscriminant(): Int =
        when (this) {
            Initial -> 0
            AfterRead -> 1
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

public open class TestHandler(
    public var srv: TcpListener,
    public var cli: TcpStream,
    public var state: TestState,
    public var shutdown: Boolean,
) {
    public open fun handleRead(registry: Registry, tok: Token) {
        debug("readable; tok={tok:?}")
        when (tok) {
            SERVER -> {
                debug("server connection ready for accept")
                this.srv.accept().unwrap()
            }
            CLIENT -> {
                debug("client readable")
                when (this.state) {
                    TestState.Initial -> {
                        val buf = MutableList(4096) { 0 }
                        debug("GOT={:?}", this.cli.read(buf))
                        this.state = AfterRead
                    }
                    TestState.AfterRead -> {}
                }
                val buf1 = MutableList(1024) { 0 }
                run {
                    val matchVal = this.cli.read(buf1)
                    when {
                        matchVal is Result.Ok && matchVal.okValue() == 0 -> this.shutdown = true
                        matchVal is Result.Ok -> error("the client socket should not be readable")
                        matchVal is Result.Err -> {
                            val e = matchVal.errValue()
                            error("Unexpected error $e")
                        }
                        else -> error("unreachable")
                    }
                }
            }
            else -> error("received unknown token $tok")
        }
        registry.reregister(this.cli, CLIENT, Interest.READABLE).unwrap()
    }

    public open fun handleWrite(registry: Registry, tok: Token) {
        when (tok) {
            SERVER -> error("received writable for token 0")
            CLIENT -> {
                debug("client connected")
                registry.reregister(this.cli, CLIENT, Interest.READABLE).unwrap()
            }
            else -> error("received unknown token $tok")
        }
    }

    public companion object {
        public fun new(srv: TcpListener, cli: TcpStream): TestHandler = TestHandler(srv = srv, cli = cli, state = Initial, shutdown = false)
    }
}

public class CloseOnDropTests {
    @kotlin.test.Test
    public fun closeOnDrop() {
        init()
        debug("Starting TEST_CLOSE_ON_DROP")
        val poll = Poll.new().unwrap()
        // == Create & setup server socket
        val srv = TcpListener.bind(anyLocalAddress()).unwrap()
        val addr = srv.localAddr().unwrap()
        poll.registry().register(srv, SERVER, Interest.READABLE).unwrap()
        // == Create & setup client socket
        val sock = TcpStream.connect(addr).unwrap()
        poll.registry().register(sock, CLIENT, Interest.WRITABLE).unwrap()
        // == Create storage for events
        val events = Events.withCapacity(1024)
        // == Setup test handler
        val handler = TestHandler.new(srv, sock)
        // == Run test
        while (!handler.shutdown) {
            poll.poll(events, null).unwrap()
            for (event in events) {
                if (event.isReadable()) {
                    handler.handleRead(poll.registry(), event.token())
                }
                if (event.isWritable()) {
                    handler.handleWrite(poll.registry(), event.token())
                }
            }
        }
        check(handler.state == AfterRead) { "actual=${handler.state}" }
    }
}
