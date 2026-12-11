// port-lint: tests tests/unix_stream.rs
package io.github.kotlinmania.mio.unixstream

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.uds.stream.UnixStream
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.unixstream.util.ExpectEvent
import io.github.kotlinmania.mio.unixstream.util.Readiness
import io.github.kotlinmania.mio.unixstream.util.assertSend
import io.github.kotlinmania.mio.unixstream.util.assertSocketCloseOnExec
import io.github.kotlinmania.mio.unixstream.util.assertSocketNonBlocking
import io.github.kotlinmania.mio.unixstream.util.assertSync
import io.github.kotlinmania.mio.unixstream.util.assertWouldBlock
import io.github.kotlinmania.mio.unixstream.util.expectEvents
import io.github.kotlinmania.mio.unixstream.util.expectNoEvents
import io.github.kotlinmania.mio.unixstream.util.init
import io.github.kotlinmania.mio.unixstream.util.initWithPoll
import io.github.kotlinmania.mio.unixstream.util.tempFile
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
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.net.Shutdown
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener
import io.github.kotlinmania.rustlang.std.path.Path
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.sync.mpsc.channel
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle

public val DATA1: List<UByte> = "Hello same host!".encodeToByteArray().map { it.toUByte() }

public val DATA2: List<UByte> = "Why hello mio!".encodeToByteArray().map { it.toUByte() }

public val DATA1_LEN: Int = 16

public val DATA2_LEN: Int = 14

public val DEFAULT_BUF_SIZE: Int = 64

public val TOKEN_1: Token = Token(0)

public val TOKEN_2: Token = Token(1)

internal fun smokeTest(connectStream: (Path) -> Result<UnixStream, Error>, testName: String) {
    var (poll, events) = initWithPoll()
    val (handle, remoteAddr) = newEchoListener(1, testName)
    val path = remoteAddr.asPathname().expect("failed to get pathname")
    val stream = connectStream(path).unwrap()
    assertSocketNonBlocking(stream)
    assertSocketCloseOnExec(stream)
    poll.registry().register(stream, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(stream.read(buf))
    checkedWrite(stream.write(DATA1))
    stream.flush().unwrap()
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    expectRead(stream.read(buf), DATA1)
    check(stream.takeError().unwrap() == null)
    assertWouldBlock(stream.read(buf))
    val bufs = mutableListOf(IoSlice.new(DATA1), IoSlice.new(DATA2))
    val wrote = stream.writeVectored(bufs).unwrap()
    check(wrote == DATA1_LEN + DATA2_LEN)
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    val buf1 = MutableList(DATA1_LEN) { 1 }
    val buf2 = MutableList(DATA2_LEN + 1) { 2 }
    val bufs1 = mutableListOf(IoSliceMut.new(buf1), IoSliceMut.new(buf2))
    val read = stream.readVectored(bufs1).unwrap()
    check(read == DATA1_LEN + DATA2_LEN)
    check(buf1 == DATA1)
    check(buf2[0 until DATA2.size] == DATA2)
    // Last byte should be unchanged
    check(buf2[DATA2.size] == 2)
    // Close the connection to allow the remote to shutdown
    drop(stream)
    handle.join().unwrap()
}

internal fun newEchoListener(connections: Int, testName: String): Pair<JoinHandle<Unit>, SocketAddr> {
    val (addrSender, addrReceiver) = channel()
    val handle =
        spawn({
            val path = tempFile(testName)
            val listener = UnixListener.bind(path).unwrap()
            val localAddr = listener.localAddr().unwrap()
            addrSender.send(localAddr).unwrap()
            for (unused in 0 until connections) {
                var (stream, _) = listener.accept().unwrap()
                // On Linux based system it will cause a connection reset
                // error when the reading side of the peer connection is
                // shutdown, we don't consider it an actual here.
                var (read, written) = Pair(0, 0)
                val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
                while (true) {
                    val n =
                        run {
                            val matchVal = stream.read(buf)
                            when {
                                matchVal is Result.Ok -> {
                                    val amount = matchVal.okValue()
                                    read += amount
                                    amount
                                }
                                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                                    continue
                                }
                                matchVal is Result.Err && when (matchVal.errValue().kind()) {
                                    ErrorKind.ConnectionReset, ErrorKind.ConnectionAborted -> true
                                    else -> false
                                } -> {
                                    break
                                }
                                matchVal is Result.Err -> {
                                    val err = matchVal.errValue()
                                    error("$err")
                                }
                                else -> error("unreachable")
                            }
                        }
                    if (n == 0) {
                        break
                    }
                    run {
                        val matchVal1 = stream.write(buf[0 until n])
                        when {
                            matchVal1 is Result.Ok -> {
                                val amount1 = matchVal1.okValue()
                                written += amount1
                            }
                            matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.WouldBlock -> {
                                continue
                            }
                            matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.BrokenPipe -> {
                                break
                            }
                            matchVal1 is Result.Err -> {
                                val err1 = matchVal1.errValue()
                                error("$err1")
                            }
                            else -> error("unreachable")
                        }
                    }
                }
                check(read == written)
            }
        })
    return Pair(handle, addrReceiver.recv().unwrap())
}

internal fun newNoopListener(connections: Int, barrier: Barrier, testName: String): Pair<JoinHandle<Unit>, SocketAddr> {
    val (sender, receiver) = channel()
    val handle =
        spawn({
            val path = tempFile(testName)
            val listener = UnixListener.bind(path).unwrap()
            val localAddr = listener.localAddr().unwrap()
            sender.send(localAddr).unwrap()
            for (unused in 0 until connections) {
                val (stream, _) = listener.accept().unwrap()
                barrier.wait()
                stream.shutdown(Shutdown.Write).unwrap()
                barrier.wait()
                drop(stream)
            }
        })
    return Pair(handle, receiver.recv().unwrap())
}

public class UnixStreamTests {
    @kotlin.test.Test
    public fun unixStreamSendAndSync() {
        assertSend<UnixStream>()
        assertSync<UnixStream>()
    }

    @kotlin.test.Test
    public fun unixStreamSmoke() {
        smokeTest({ path: Path -> UnixStream.connect(path) }, "unix_stream_smoke")
    }

    @kotlin.test.Test
    public fun unixStreamConnect() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_stream_connect")
        val listener = UnixListener.bind(path.clone()).unwrap()
        val stream = UnixStream.connect(path).unwrap()
        val barrierClone = barrier.clone()
        val handle =
            spawn({
                val (stream1, _) = listener.accept().unwrap()
                barrierClone.wait()
                drop(stream1)
            })
        poll.registry().register(stream, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamConnectAddr() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_stream_connect_addr")
        val listener = UnixListener.bind(path.clone()).unwrap()
        val mioListener = io.github.kotlinmania.mio.net.uds.listener.UnixListener.fromStd(listener)
        val localAddr = mioListener.localAddr().unwrap()
        val stream = UnixStream.connectAddr(localAddr).unwrap()
        val barrierClone = barrier.clone()
        val handle =
            spawn({
                val (stream1, _) = mioListener.accept().unwrap()
                barrierClone.wait()
                drop(stream1)
            })
        poll.registry().register(stream, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamFromStd() {
        smokeTest({ path: Path ->
            val local = io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream.connect(path).unwrap()
            // `std.os.unix.net.UnixStream`s are blocking by default, so make sure
            // it is in non-blocking mode before wrapping in a Mio equivalent.
            local.setNonblocking(true).unwrap()
            Result.Ok<UnixStream, Error>(UnixStream.fromStd(local))
        }, "unix_stream_from_std")
    }

    // Emscripten has no `socketpair(2)`.
    @kotlin.test.Test
    public fun unixStreamPair() {
        var (poll, events) = initWithPoll()
        var (s1, s2) = UnixStream.pair().unwrap()
        poll.registry().register(s1, TOKEN_1, Interest.READABLE or Interest.WRITABLE).unwrap()
        poll.registry().register(s2, TOKEN_2, Interest.READABLE or Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
        assertWouldBlock(s1.read(buf))
        checkedWrite(s1.write(DATA1))
        s1.flush().unwrap()
        expectRead(s2.read(buf), DATA1)
        assertWouldBlock(s2.read(buf))
        checkedWrite(s2.write(DATA2))
        s2.flush().unwrap()
        expectRead(s1.read(buf), DATA2)
        assertWouldBlock(s2.read(buf))
    }

    @kotlin.test.Test
    public fun unixStreamPeerAddr() {
        init()
        val (handle, expectedAddr) = newEchoListener(1, "unix_stream_peer_addr")
        val expectedPath = expectedAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(expectedPath).unwrap()
        check(stream
            .peerAddr()
            .unwrap()
            .asPathname()
            .unwrap() == expectedPath)
        check(stream
            .localAddr()
            .unwrap()
            .asPathname() == null)
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamShutdownRead() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_shutdown_read")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Read).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        // Shutting down the reading side is different on each platform. For example
        // on Linux based systems we can still read.
        run {
            val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
            expectRead(stream.read(buf), listOf())
        }
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamShutdownWrite() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_shutdown_write")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Write).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.WRITE_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        val err = stream.write(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        // Read should be ok
        val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
        expectRead(stream.read(buf), DATA1)
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamShutdownBoth() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_shutdown_both")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        checkedWrite(stream.write(DATA1))
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        stream.shutdown(Shutdown.Both).unwrap()
        // Solaris never returns POLLHUP  for sockets.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.WRITE_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        // Shutting down the reading side is different on each platform. For example
        // on Linux based systems we can still read.
        run {
            val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
            expectRead(stream.read(buf), listOf())
        }
        val err = stream.write(DATA2).unwrapErr()
        check(err.kind() == ErrorKind.BrokenPipe)
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamShutdownListenerWrite() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val (handle, remoteAddr) = newNoopListener(1, barrier.clone(), "unix_stream_shutdown_listener_write")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE.add(Interest.WRITABLE)).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Readiness.READ_CLOSED)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamRegister() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_register")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamReregister() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_reregister")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.READABLE).unwrap()
        poll.registry().reregister(stream, TOKEN_1, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixStreamDeregister() {
        var (poll, events) = initWithPoll()
        val (handle, remoteAddr) = newEchoListener(1, "unix_stream_deregister")
        val path = remoteAddr.asPathname().expect("failed to get pathname")
        val stream = UnixStream.connect(path).unwrap()
        poll.registry().register(stream, TOKEN_1, Interest.WRITABLE).unwrap()
        poll.registry().deregister(stream).unwrap()
        expectNoEvents(poll, events)
        // Close the connection to allow the remote to shutdown
        drop(stream)
        handle.join().unwrap()
    }
}
