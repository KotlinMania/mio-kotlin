// port-lint: source waker.rs
package io.github.kotlinmania.mio.waker

import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result

/**
 * Waker allows cross-thread waking of [Poll].
 *
 * When created it will cause events with [readable] readiness and the
 * provided `token` if [wake] is called, possibly from another thread.
 *
 * [Poll]: struct.Poll.html
 * [readable]: ./event/struct.Event.html#method.isReadable
 * [wake]: struct.Waker.html#method.wake
 *
 * # Notes
 *
 * `Waker` events are only guaranteed to be delivered while the `Waker` value
 * is alive.
 *
 * Only a single `Waker` can be active per [Poll], if multiple threads need
 * access to the `Waker` it can be shared via for example an `Arc`. What
 * happens if multiple `Waker`s are registered with the same `Poll` is
 * unspecified.
 *
 * # Implementation notes
 *
 * On platforms that support kqueue this will use the `EVFILT_USER` event
 * filter, see [implementation notes of `Poll`] to see what platforms support
 * kqueue. On Linux it uses [eventfd].
 *
 * [implementation notes of `Poll`]: struct.Poll.html#implementation-notes
 * [eventfd]: https://man7.org/linux/man-pages/man2/eventfd.2.html
 *
 * # Examples
 *
 * Wake a [Poll] instance from another thread.
 *
 * # fn main() -> Result<(), Holder<dynamic std.error.Error>> (
 * use std.thread;
 * use std.time.Duration;
 * use std.sync.Arc;
 *
 * use mio::(Events, Token, Poll, Waker);
 *
 * const WAKE_TOKEN: Token = Token(10);
 *
 * let mut poll = Poll.new()?;
 * let mut events = Events.withCapacity(2);
 *
 * let waker = Arc.new(Waker.new(poll.registry(), WAKE_TOKEN)?);
 *
 * // We need to keep the Waker alive, so we'll create a clone for the
 * // thread we create below.
 * let waker1 = waker.clone();
 * let handle = thread.spawn(move || (
 *     // Working hard, or hardly working?
 *     thread.sleep(Duration.fromMillis(500));
 *
 *     // Now we'll wake the queue on the other thread.
 *     waker1.wake().expect("unable to wake");
 * ));
 *
 * // On our current thread we'll poll for events, without a timeout.
 * poll.poll(events, None)?;
 *
 * // After about 500 milliseconds we should be awoken by the other thread and
 * // get a single event.
 * assert(!events.isEmpty());
 * let wakerEvent = events.iter().next().unwrap();
 * assert(wakerEvent.isReadable());
 * assertEq(wakerEvent.token(), WAKE_TOKEN);
 * # handle.join().unwrap();
 * #     Ok(())
 * # )
 * ```kotlin
 */
public open class Waker(
    public var inner: io.github.kotlinmania.mio.sys.windows.waker.Waker,
) {
    override fun toString(): String = "Waker(inner=$inner)"

    /**
     * Wake up the [Poll] associated with this `Waker`.
     *
     * [Poll]: struct.Poll.html
     */
    public open fun wake(): Result<Unit, Error> = this.inner.wake()

    public companion object {
        /**
         * Create a new `Waker`.
         */
        public fun new(registry: Registry, token: Token): Result<Waker, Error> {
            registry.registerWaker()
            return io.github.kotlinmania.mio.sys.windows.waker.Waker.new(registry.selector(), token).map({ inner -> Waker(inner = inner) })
        }
    }
}
