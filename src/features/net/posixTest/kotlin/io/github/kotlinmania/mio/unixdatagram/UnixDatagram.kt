// port-lint: tests tests/unix_datagram.rs
package io.github.kotlinmania.mio.unixdatagram

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.uds.datagram.UnixDatagram
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.unixdatagram.util.ExpectEvent
import io.github.kotlinmania.mio.unixdatagram.util.Readiness
import io.github.kotlinmania.mio.unixdatagram.util.assertSend
import io.github.kotlinmania.mio.unixdatagram.util.assertSocketCloseOnExec
import io.github.kotlinmania.mio.unixdatagram.util.assertSocketNonBlocking
import io.github.kotlinmania.mio.unixdatagram.util.assertSync
import io.github.kotlinmania.mio.unixdatagram.util.assertWouldBlock
import io.github.kotlinmania.mio.unixdatagram.util.expectEvents
import io.github.kotlinmania.mio.unixdatagram.util.expectNoEvents
import io.github.kotlinmania.mio.unixdatagram.util.init
import io.github.kotlinmania.mio.unixdatagram.util.initWithPoll
import io.github.kotlinmania.mio.unixdatagram.util.tempFile
import io.github.kotlinmania.mio.util.checkedWrite
import io.github.kotlinmania.mio.util.expectRead
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.std.net.Shutdown

public val DATA1: List<UByte> = "Hello same host!".encodeToByteArray().map { it.toUByte() }

public val DATA2: List<UByte> = "Why hello mio!".encodeToByteArray().map { it.toUByte() }

public val DEFAULT_BUF_SIZE: Int = 64

public val TOKEN_1: Token = Token(0)

public val TOKEN_2: Token = Token(1)

internal fun smokeTestUnconnected(datagram1: UnixDatagram, datagram2: UnixDatagram) {
    var (poll, events) = initWithPoll()
    assertSocketNonBlocking(datagram1)
    assertSocketCloseOnExec(datagram1)
    assertSocketNonBlocking(datagram2)
    assertSocketCloseOnExec(datagram2)
    // "getting pathname isn't supported on GNU/Hurd")]
    val addr1 = datagram1.localAddr().unwrap()
    val addr2 = datagram2.localAddr().unwrap()
    val path1 = addr1.asPathname().expect("failed to get pathname")
    val path2 = addr2.asPathname().expect("failed to get pathname")
    poll.registry().register(datagram1, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    poll.registry().register(datagram2, TOKEN_2, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE), ExpectEvent.new(TOKEN_2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(datagram1.recvFrom(buf))
    assertWouldBlock(datagram2.recvFrom(buf))
    checkedWrite(datagram1.sendTo(DATA1, path2))
    checkedWrite(datagram2.sendTo(DATA2, path1))
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE), ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    expectRead(datagram1.recvFrom(buf), DATA2, path, path2)
    expectRead(datagram2.recvFrom(buf), DATA1, path, path1)
    check(datagram1.takeError().unwrap() == null)
    check(datagram2.takeError().unwrap() == null)
}

internal fun smokeTestConnected(datagram1: UnixDatagram, datagram2: UnixDatagram) {
    var (poll, events) = initWithPoll()
    assertSocketNonBlocking(datagram1)
    assertSocketCloseOnExec(datagram1)
    assertSocketNonBlocking(datagram2)
    assertSocketCloseOnExec(datagram2)
    // "getting pathname isn't supported on GNU/Hurd")]
    run {
        val localAddr1 = datagram1.localAddr().unwrap()
        val peerAddr1 = datagram1.peerAddr().unwrap()
        val localAddr2 = datagram2.localAddr().unwrap()
        val peerAddr2 = datagram2.peerAddr().unwrap()
        check(localAddr1.asPathname().expect("failed to get pathname") == peerAddr2.asPathname().expect("failed to get pathname"))
        check(localAddr2.asPathname().expect("failed to get pathname") == peerAddr1.asPathname().expect("failed to get pathname"))
    }
    poll.registry().register(datagram1, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    poll.registry().register(datagram2, TOKEN_2, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE), ExpectEvent.new(TOKEN_2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(datagram1.recv(buf))
    assertWouldBlock(datagram2.recv(buf))
    checkedWrite(datagram1.send(DATA1))
    checkedWrite(datagram2.send(DATA2))
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE), ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    expectRead(datagram1.recv(buf), DATA2)
    expectRead(datagram2.recv(buf), DATA1)
    check(datagram1.takeError().unwrap() == null)
    check(datagram2.takeError().unwrap() == null)
}

public class UnixDatagramTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<UnixDatagram>()
        assertSync<UnixDatagram>()
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeUnconnected() {
        init()
        val path1 = tempFile("unix_datagram_smoke_unconnected1")
        val path2 = tempFile("unix_datagram_smoke_unconnected2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        smokeTestUnconnected(datagram1, datagram2)
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeConnected() {
        init()
        val path1 = tempFile("unix_datagram_smoke_connected1")
        val path2 = tempFile("unix_datagram_smoke_connected2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        datagram1.connect(path2).unwrap()
        datagram2.connect(path1).unwrap()
        smokeTestConnected(datagram1, datagram2)
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeUnconnectedFromStd() {
        init()
        val path1 = tempFile("unix_datagram_smoke_unconnected_from_std1")
        val path2 = tempFile("unix_datagram_smoke_unconnected_from_std2")
        val datagram1 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path1).unwrap()
        val datagram2 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path2).unwrap()
        datagram1.setNonblocking(true).unwrap()
        datagram2.setNonblocking(true).unwrap()
        val datagram11 = UnixDatagram.fromStd(datagram1)
        val datagram21 = UnixDatagram.fromStd(datagram2)
        smokeTestUnconnected(datagram11, datagram21)
    }

    @kotlin.test.Test
    public fun unixDatagramSmokeConnectedFromStd() {
        init()
        val path1 = tempFile("unix_datagram_smoke_connected_from_std1")
        val path2 = tempFile("unix_datagram_smoke_connected_from_std2")
        val datagram1 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path1).unwrap()
        val datagram2 = io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram.bind(path2).unwrap()
        datagram1.connect(path2).unwrap()
        datagram2.connect(path1).unwrap()
        datagram1.setNonblocking(true).unwrap()
        datagram2.setNonblocking(true).unwrap()
        val datagram11 = UnixDatagram.fromStd(datagram1)
        val datagram21 = UnixDatagram.fromStd(datagram2)
        smokeTestConnected(datagram11, datagram21)
    }

    @kotlin.test.Test
    public fun unixDatagramConnect() {
        init()
        val path1 = tempFile("unix_datagram_connect1")
        val path2 = tempFile("unix_datagram_connect2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram1Local = datagram1.localAddr().unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        val datagram2Local = datagram2.localAddr().unwrap()
        datagram1.connect(datagram1Local.asPathname().expect("failed to get pathname")).unwrap()
        datagram2.connect(datagram2Local.asPathname().expect("failed to get pathname")).unwrap()
    }

    @kotlin.test.Test
    public fun unixDatagramPair() {
        var (poll, events) = initWithPoll()
        var (datagram1, datagram2) = UnixDatagram.pair().unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        poll.registry().register(datagram2, TOKEN_2, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE), ExpectEvent.new(TOKEN_2, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
        assertWouldBlock(datagram1.recv(buf))
        assertWouldBlock(datagram2.recv(buf))
        checkedWrite(datagram1.send(DATA1))
        checkedWrite(datagram2.send(DATA2))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE), ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        expectRead(datagram1.recv(buf), DATA2)
        expectRead(datagram2.recv(buf), DATA1)
        check(datagram1.takeError().unwrap() == null)
        check(datagram2.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun unixDatagramShutdown() {
        var (poll, events) = initWithPoll()
        val path1 = tempFile("unix_datagram_shutdown1")
        val path2 = tempFile("unix_datagram_shutdown2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        poll.registry().register(datagram2, TOKEN_2, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        datagram1.connect(path2).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(datagram1.send(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_2, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        datagram1.shutdown(Shutdown.Read).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        datagram1.shutdown(Shutdown.Write).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.WRITE_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        val err = datagram1.send(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        check(datagram1.takeError().unwrap() == null)
    }

    @kotlin.test.Test
    public fun unixDatagramRegister() {
        var (poll, events) = initWithPoll()
        val path = tempFile("unix_datagram_register")
        val datagram = UnixDatagram.bind(path).unwrap()
        poll.registry().register(datagram, TOKEN_1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
    }

    @kotlin.test.Test
    public fun unixDatagramReregister() {
        var (poll, events) = initWithPoll()
        val path1 = tempFile("unix_datagram_reregister1")
        val path2 = tempFile("unix_datagram_reregister2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.READABLE).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        datagram2.connect(path1).unwrap()
        poll.registry().reregister(datagram1, TOKEN_1, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    @kotlin.test.Test
    public fun unixDatagramDeregister() {
        var (poll, events) = initWithPoll()
        val path1 = tempFile("unix_datagram_deregister1")
        val path2 = tempFile("unix_datagram_deregister2")
        val datagram1 = UnixDatagram.bind(path1).unwrap()
        poll.registry().register(datagram1, TOKEN_1, Interest.WRITABLE).unwrap()
        val datagram2 = UnixDatagram.bind(path2).unwrap()
        datagram2.connect(path1).unwrap()
        poll.registry().deregister(datagram1).unwrap()
        expectNoEvents(poll, events)
    }
}
