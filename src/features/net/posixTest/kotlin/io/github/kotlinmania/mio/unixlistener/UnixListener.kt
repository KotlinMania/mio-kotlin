// port-lint: tests tests/unix_listener.rs
package io.github.kotlinmania.mio.unixlistener

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.net.uds.listener.UnixListener
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.unixlistener.util.ExpectEvent
import io.github.kotlinmania.mio.unixlistener.util.assertSend
import io.github.kotlinmania.mio.unixlistener.util.assertSocketCloseOnExec
import io.github.kotlinmania.mio.unixlistener.util.assertSocketNonBlocking
import io.github.kotlinmania.mio.unixlistener.util.assertSync
import io.github.kotlinmania.mio.unixlistener.util.assertWouldBlock
import io.github.kotlinmania.mio.unixlistener.util.expectEvents
import io.github.kotlinmania.mio.unixlistener.util.expectNoEvents
import io.github.kotlinmania.mio.unixlistener.util.initWithPoll
import io.github.kotlinmania.mio.unixlistener.util.tempFile
import io.github.kotlinmania.rand.random
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.linux.net.SocketAddrExt
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream
import io.github.kotlinmania.rustlang.std.path.Path
import io.github.kotlinmania.rustlang.std.path.PathBuf
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle

public val DEFAULT_BUF_SIZE: Int = 64

public val TOKEN_1: Token = Token(0)

internal fun smokeTest(newListener: (Path) -> Result<UnixListener, Error>, testName: String) {
    var (poll, events) = initWithPoll()
    val barrier = Barrier.new(2)
    val path = tempFile(testName)
    val listener = newListener(path).unwrap()
    assertSocketNonBlocking(listener)
    assertSocketCloseOnExec(listener)
    poll.registry().register(listener, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
    expectNoEvents(poll, events)
    val handle = openConnections(path, 1, barrier.clone())
    expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    var (stream, _) = listener.accept().unwrap()
    val buf = MutableList(DEFAULT_BUF_SIZE) { 0 }
    assertWouldBlock(stream.read(buf))
    assertWouldBlock(listener.accept())
    check(listener.takeError().unwrap() == null)
    barrier.wait()
    handle.join().unwrap()
}

internal fun openConnections(path: PathBuf, nConnections: Int, barrier: Barrier): JoinHandle<Unit> =
    spawn({
        for (unused in 0 until nConnections) {
            val conn = UnixStream.connect(path.clone()).unwrap()
            barrier.wait()
            drop(conn)
        }
    })

public class UnixListenerTests {
    @kotlin.test.Test
    public fun unixListenerSendAndSync() {
        assertSend<UnixListener>()
        assertSync<UnixListener>()
    }

    @kotlin.test.Test
    public fun unixListenerSmoke() {
        smokeTest({ path: Path -> UnixListener.bind(path) }, "unix_listener_smoke")
    }

    @kotlin.test.Test
    public fun unixListenerFromStd() {
        smokeTest({ path: Path ->
            val listener = io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener.bind(path).unwrap()
            // `std.os.unix.net.UnixStream`s are blocking by default, so make sure
            // it is in non-blocking mode before wrapping in a Mio equivalent.
            listener.setNonblocking(true).unwrap()
            Result.Ok<UnixListener, Error>(UnixListener.fromStd(listener))
        }, "unix_listener_from_std")
    }

    @kotlin.test.Test
    public fun unixListenerLocalAddr() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_listener_local_addr")
        val listener = UnixListener.bind(path).unwrap()
        poll.registry().register(listener, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        val handle = openConnections(path.clone(), 1, barrier.clone())
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val (stream, expectedAddr) = listener.accept().unwrap()
        // getting pathname isn't supported on GNU/Hurd
        check(stream
            .localAddr()
            .unwrap()
            .asPathname()
            .unwrap() == path)
        check(expectedAddr.asPathname() == null)
        barrier.wait()
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixListenerRegister() {
        var (poll, events) = initWithPoll()
        val path = tempFile("unix_listener_register")
        val listener = UnixListener.bind(path).unwrap()
        poll.registry().register(listener, TOKEN_1, Interest.READABLE).unwrap()
        expectNoEvents(poll, events)
    }

    @kotlin.test.Test
    public fun unixListenerReregister() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_listener_reregister")
        val listener = UnixListener.bind(path).unwrap()
        poll.registry().register(listener, TOKEN_1, Interest.WRITABLE).unwrap()
        val handle = openConnections(path, 1, barrier.clone())
        expectNoEvents(poll, events)
        poll.registry().reregister(listener, TOKEN_1, Interest.READABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixListenerReregistersAfterWouldBlock() {
        var (poll, events) = initWithPoll()
        val path = tempFile("unix_listener_reregisters_after_would_block")
        val listener = UnixListener.bind(path).unwrap()
        poll.registry().register(listener, TOKEN_1, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val handle =
            spawn(run {
                val barrier1 = barrier.clone();
                {
                    val first = UnixStream.connect(path).unwrap()
                    barrier1.wait()
                    barrier1.wait()
                    val second = UnixStream.connect(path).unwrap()
                    drop(Pair(first, second))
                }
            })
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        listener.accept().unwrap()
        barrier.wait()
        assertWouldBlock(listener.accept())
        barrier.wait()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        listener.accept().unwrap()
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixListenerDeregister() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val path = tempFile("unix_listener_deregister")
        val listener = UnixListener.bind(path).unwrap()
        poll.registry().register(listener, TOKEN_1, Interest.READABLE).unwrap()
        val handle = openConnections(path, 1, barrier.clone())
        poll.registry().deregister(listener).unwrap()
        expectNoEvents(poll, events)
        barrier.wait()
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun unixListenerAbstractNamespace() {
        var (poll, events) = initWithPoll()
        val barrier = Barrier.new(2)
        val num: ULong = random()
        val name = RustAllocString.from("mio-abstract-uds-$num")
        val address = SocketAddr.fromAbstractName(name.asBytes()).unwrap()
        val listener = UnixListener.bindAddr(address).unwrap()
        check(listener.localAddr().unwrap().asAbstractName() == address.asAbstractName())
        poll.registry().register(listener, TOKEN_1, Interest.WRITABLE.add(Interest.READABLE)).unwrap()
        expectNoEvents(poll, events)
        val barrier2 = barrier.clone()
        val handle =
            spawn({
                val conn = UnixStream.connectAddr(address).unwrap()
                barrier2.wait()
                drop(conn)
            })
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(TOKEN_1, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val (_, address1) = listener.accept().unwrap()
        check(address1.isUnnamed())
        barrier.wait()
        handle.join().unwrap()
    }
}
