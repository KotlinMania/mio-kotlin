// port-lint: tests tests/unix_pipe.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.unixpipe

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.unix.pipe.Receiver
import io.github.kotlinmania.mio.sys.unix.pipe.Sender
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.unix.pipe
import io.github.kotlinmania.mio.unixpipe.util.ExpectEvent
import io.github.kotlinmania.mio.unixpipe.util.assertWouldBlock
import io.github.kotlinmania.mio.unixpipe.util.expectEvents
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.process.Command
import io.github.kotlinmania.rustlang.std.process.Stdio
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.spawn

public val DATA1: UByteArray = "Hello world".encodeToByteArray().toUByteArray()

public val RECEIVER: Token = Token(0)

public val SENDER: Token = Token(1)

/**
 * Expected a closed event. If `read` is true is checks for `isReadClosed`,
 * otherwise for `isWriteClosed`.
 */
public fun expectOneClosedEvent(poll: Poll, events: Events, token: Token, read: Boolean) {
    poll.poll(events, Duration.fromSecs(1uL)).unwrap()
    val iter = events.iter()
    val event = iter.next()!!
    check(event.token() == token)
    if (read) {
        check(event.isReadClosed()) { "expected closed or error, event: $event" }
    } else {
        check(event.isWriteClosed()) { "expected closed or error, event: $event" }
    }
    check(iter.next() == null)
}

public class UnixPipeTests {
    @kotlin.test.Test
    public fun smoke() {
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(8)
        var (sender, receiver) = pipe.new().unwrap()
        val buf = MutableList(20) { 0 }
        assertWouldBlock(receiver.read(buf))
        poll.registry().register(receiver, RECEIVER, Interest.READABLE).unwrap()
        poll.registry().register(sender, SENDER, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(SENDER, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val n = sender.write(DATA1).unwrap()
        check(n == DATA1.size)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(RECEIVER, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val n1 = receiver.read(buf).unwrap()
        check(n1 == DATA1.size)
        check(buf[0 until n1] == DATA1)
    }

    @kotlin.test.Test
    public fun eventWhenSenderIsDropped() {
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(8)
        var (sender, receiver) = pipe.new().unwrap()
        poll.registry().register(receiver, RECEIVER, Interest.READABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadBarrier = barrier.clone()
        val handle =
            spawn({
                val n = sender.write(DATA1).unwrap()
                check(n == DATA1.size)
                threadBarrier.wait()
                threadBarrier.wait()
                drop(sender)
                threadBarrier.wait()
            })
        barrier.wait()
        // Wait for the write to complete.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(RECEIVER, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        // Unblock the thread.
        barrier.wait()
        // Wait until the sending end is dropped.
        expectOneClosedEvent(poll, events, RECEIVER, true)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun eventWhenReceiverIsDropped() {
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(8)
        var (sender, receiver) = pipe.new().unwrap()
        poll.registry().register(sender, SENDER, Interest.WRITABLE).unwrap()
        val barrier = Barrier.new(2)
        val threadBarrier = barrier.clone()
        val handle =
            spawn({
                threadBarrier.wait()
                drop(receiver)
                threadBarrier.wait()
            })
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(SENDER, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        barrier.wait()
        // Unblock the thread.
        barrier.wait()
        // Wait until the receiving end is dropped.
        expectOneClosedEvent(poll, events, SENDER, false)
        handle.join().unwrap()
    }

    // Emscripten/wasm has no fork/exec, so no subprocesses.
    @kotlin.test.Test
    public fun fromChildProcessIo() {
        // `cat` simply echo everything that we write via standard in.
        var child =
            Command
                .new("cat")
                .stdin(Stdio.piped())
                .stdout(Stdio.piped())
                .spawn()
                .expect("failed to start `cat` command")
        val sender = Sender.from(child.stdin.take()!!)
        val receiver = Receiver.from(child.stdout.take()!!)
        val poll = Poll.new().unwrap()
        val events = Events.withCapacity(8)
        poll.registry().register(receiver, RECEIVER, Interest.READABLE).unwrap()
        poll.registry().register(sender, SENDER, Interest.WRITABLE).unwrap()
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(SENDER, Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val n = sender.write(DATA1).unwrap()
        check(n == DATA1.size)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(RECEIVER, Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(20) { 0 }
        val n1 = receiver.read(buf).unwrap()
        check(n1 == DATA1.size)
        check(buf[0 until n1] == DATA1)
        drop(sender)
        expectOneClosedEvent(poll, events, RECEIVER, true)
        child.wait().unwrap()
    }

    @kotlin.test.Test
    public fun nonblockingChildProcessIo() {
        // `cat` simply echo everything that we write via standard in.
        var child =
            Command
                .new("cat")
                .stdin(Stdio.piped())
                .stdout(Stdio.piped())
                .spawn()
                .expect("failed to start `cat` command")
        val sender = Sender.from(child.stdin.take()!!)
        val receiver = Receiver.from(child.stdout.take()!!)
        receiver.setNonblocking(true).unwrap()
        val buf = MutableList(20) { 0 }
        assertWouldBlock(receiver.read(buf))
        drop(sender)
        child.wait().unwrap()
    }
}
