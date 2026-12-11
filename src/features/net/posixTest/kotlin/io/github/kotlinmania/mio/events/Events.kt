// port-lint: tests tests/events.rs
package io.github.kotlinmania.mio.events

import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.events.util.assertSend
import io.github.kotlinmania.mio.events.util.assertSync
import io.github.kotlinmania.mio.events.util.initWithPoll
import io.github.kotlinmania.mio.net.tcp.stream.TcpStream
import io.github.kotlinmania.mio.sys.unix.selector.poll.Waker
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.time.Duration

public val WAKE_TOKEN: Token = Token(10)

public class EventsTests {
    @kotlin.test.Test
    public fun assertEventSourceImplementedFor() {
        fun <E : event.Source> assertEventSource() {}
        assertEventSource<event.Source>()
        assertEventSource<TcpStream>()
    }

    @kotlin.test.Test
    public fun eventsAll() {
        var (poll, events) = initWithPoll()
        check(events.capacity() == 16)
        check(events.isEmpty())
        val waker = Waker.new(poll.registry(), WAKE_TOKEN).unwrap()
        waker.wake().expect("unable to wake")
        poll.poll(events, Duration.fromMillis(100uL)).unwrap()
        check(!events.isEmpty())
        for (event in events.iter()) {
            check(event.token() == WAKE_TOKEN)
            check(event.isReadable())
        }
        events.clear()
        check(events.isEmpty())
    }

    @kotlin.test.Test
    public fun isEventSendSync() {
        assertSend<Event>()
        assertSync<Event>()
        assertSend<Events>()
        assertSync<Events>()
    }
}
