// port-lint: tests tests/regressions.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.regressions

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.tcp.listener.TcpListener
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.net.uds.datagram.UnixDatagram
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.regressions.util.anyLocalAddress
import io.github.kotlinmania.mio.regressions.util.init
import io.github.kotlinmania.mio.regressions.util.initWithPoll
import io.github.kotlinmania.mio.regressions.util.tempFile
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.sys.unix.selector.poll.Waker
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.thread.functions.sleep
import io.github.kotlinmania.rustlang.std.thread.functions.spawn

public val ID1: Token = Token(1)

public val WAKE_TOKEN: Token = Token(10)

public class RegressionsTests {
    @kotlin.test.Test
    public fun issue776() {
        init()
        val listener = io.github.kotlinmania.rustlang.std.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = listener.localAddr().unwrap()
        val handle =
            spawn({
                var stream = listener.accept().expect("accept").first
                // SO_RCVTIMEO not supported on GNU/Hurd
                stream.setReadTimeout(Duration.fromSecs(5uL)).expect("set_read_timeout")
                stream.read(MutableList(16) { 0u.toUByte() }).expect("read")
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
    public fun issue1205() {
        var (poll, events) = initWithPoll()
        val waker = Waker.new(poll.registry(), WAKE_TOKEN).unwrap()
        // `_waker` must stay in scope in order for `Waker` events to be delivered
        // when the test polls for events. If it is not cloned, it is moved out of
        // scope in `thread.spawn` and `Poll.poll` will timeout.
        waker.clone()
        val listener = TcpListener.bind(anyLocalAddress()).unwrap()
        poll.registry().register(listener, ID1, Interest.READABLE).unwrap()
        poll.poll(events, Duration.fromMillis(0uL)).unwrap()
        check(events.iter().count() == 0)
        TcpStream.connect(listener.localAddr().unwrap()).unwrap()
        poll.registry().deregister(listener).unwrap()
        // spawn a waker thread to wake the poll call below
        val handle =
            spawn({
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

    @kotlin.test.Test
    public fun issue1403() {
        init()
        val path = tempFile("issue_1403")
        val datagram1 = UnixDatagram.bind(path).unwrap()
        val datagram2 = UnixDatagram.unbound().unwrap()
        val buf = UByteArray(1024) { 1u.toUByte() }
        val n = datagram2.sendTo(buf.asList(), path).unwrap()
        val (got, addr) = datagram1.recvFrom(buf.toMutableList()).unwrap()
        check(got == n)
        check(addr.asPathname() == null)
    }
}
