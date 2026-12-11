// port-lint: tests tests/waker.rs
package io.github.kotlinmania.mio.waker

import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.sys.unix.selector.epoll.Events
import io.github.kotlinmania.mio.sys.unix.selector.poll.Waker
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.waker.util.assertSend
import io.github.kotlinmania.mio.waker.util.assertSync
import io.github.kotlinmania.mio.waker.util.expectNoEvents
import io.github.kotlinmania.mio.waker.util.init
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.spawn

public fun interface FnCallback {
    public operator fun invoke()
}

internal fun expectWakerEvent(poll: Poll, events: Events, token: Token) {
    poll.poll(events, Duration.fromMillis(100uL)).unwrap()
    check(!events.isEmpty())
    for (event in events.iter()) {
        check(event.token() == token)
        check(event.isReadable())
    }
}

public class WakerTests {
    @kotlin.test.Test
    public fun isSendAndSync() {
        assertSend<Waker>()
        assertSync<Waker>()
    }

    @kotlin.test.Test
    public fun waker() {
        init()
        val poll = Poll.new().expect("unable to create new Poll instance")
        val events = Events.withCapacity(10)
        val token = Token(10)
        val waker = Waker.new(poll.registry(), token).expect("unable to create waker")
        waker.wake().expect("unable to wake")
        expectWakerEvent(poll, events, token)
    }

    @kotlin.test.Test
    public fun wakerMultipleWakeupsSameThread() {
        init()
        val poll = Poll.new().expect("unable to create new Poll instance")
        val events = Events.withCapacity(10)
        val token = Token(10)
        val waker = Waker.new(poll.registry(), token).expect("unable to create waker")
        for (unused in 0 until 3) {
            waker.wake().expect("unable to wake")
        }
        expectWakerEvent(poll, events, token)
    }

    @kotlin.test.Test
    public fun wakerWakeupDifferentThread() {
        init()
        val poll = Poll.new().expect("unable to create new Poll instance")
        val events = Events.withCapacity(10)
        val token = Token(10)
        val waker = Waker.new(poll.registry(), token).expect("unable to create waker")
        val waker1 = waker
        val waker11 = waker1
        val handle =
            spawn({
                waker11.wake().expect("unable to wake")
            })
        expectWakerEvent(poll, events, token)
        expectNoEvents(poll, events)
        handle.join().unwrap()
    }

    @kotlin.test.Test
    public fun wakerMultipleWakeupsDifferentThread() {
        init()
        val poll = Poll.new().expect("unable to create new Poll instance")
        val events = Events.withCapacity(10)
        val token = Token(10)
        val waker = Waker.new(poll.registry(), token).expect("unable to create waker")
        val waker1 = waker
        val waker11 = waker1
        val waker2 = waker11
        val handle1 =
            spawn({
                waker11.wake().expect("unable to wake")
            })
        val barrier = Barrier.new(2)
        val barrier2 = barrier.clone()
        val handle2 =
            spawn({
                barrier2.wait()
                waker2.wake().expect("unable to wake")
            })
        // Receive the event from thread 1.
        expectWakerEvent(poll, events, token)
        // Unblock thread 2.
        barrier.wait()
        // Now we need to receive another event from thread 2.
        expectWakerEvent(poll, events, token)
        expectNoEvents(poll, events)
        handle1.join().unwrap()
        handle2.join().unwrap()
    }

    @kotlin.test.Test
    public fun usingMultipleWakersPanics() {
        val panic = kotlin.test.assertFails(block = fun() {
            init()
            val poll = Poll.new().expect("unable to create new Poll instance")
            val token1 = Token(10)
            val token2 = Token(11)
            val waker1 = Waker.new(poll.registry(), token1).expect("unable to first waker")
            // This should panic.
            val waker2 = Waker.new(poll.registry(), token2).unwrap()
            drop(waker1)
            drop(waker2)
        })
        kotlin.test.assertTrue(panic.message?.contains("Only a single `Waker` can be active per `Poll` instance") == true)
    }

    @kotlin.test.Test
    public fun usingMultipleWakersPanicsDifferentClonedRegistries() {
        val panic = kotlin.test.assertFails(block = fun() {
            init()
            val poll = Poll.new().expect("unable to create new Poll instance")
            val registry1 = poll.registry().tryClone().unwrap()
            val registry2 = poll.registry().tryClone().unwrap()
            val token1 = Token(10)
            val token2 = Token(11)
            val waker1 = Waker.new(registry1, token1).expect("unable to first waker")
            // This should panic.
            val waker2 = Waker.new(registry2, token2).unwrap()
            drop(waker1)
            drop(waker2)
        })
        kotlin.test.assertTrue(panic.message?.contains("Only a single `Waker` can be active per `Poll` instance") == true)
    }
}
