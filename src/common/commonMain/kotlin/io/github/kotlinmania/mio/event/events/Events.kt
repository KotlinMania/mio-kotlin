// port-lint: source event/events.rs
package io.github.kotlinmania.mio.event.events

import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugListNew
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

/**
 * A collection of readiness events.
 *
 * `Events` is passed as an argument to [Poll.poll] and will be used to
 * receive any new readiness events received since the last poll. Usually, a
 * single `Events` instance is created at the same time as a [Poll] and
 * reused on each call to [Poll.poll].
 *
 * See [Poll] for more documentation on polling.
 *
 * [Poll.poll]: ../struct.Poll.html#method.poll
 * [Poll]: ../struct.Poll.html
 *
 * # Examples
 *
 * # use std.error.Error;
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * use mio::(Events, Poll);
 * use std.time.Duration;
 *
 * let mut events = Events.withCapacity(1024);
 * let mut poll = Poll.new()?;
 * #
 * # assert(events.isEmpty());
 *
 * // Register `event.Source`s with `poll`.
 *
 * poll.poll(events, Some(Duration.fromMillis(100)))?;
 *
 * for event in events.iter() (
 *     println("Got an event for (:?)", event.token());
 * )
 * #     Ok(())
 * # )
 * ```kotlin
 */
public open class Events(
    public var inner: io.github.kotlinmania.mio.sys.windows.event.Events,
) {
    /**
     * Returns the number of `Event` values that `self` can hold.
     *
     * ```kotlin
     * import mio.Events
     *
     * val events = Events.withCapacity(1024)
     * check(1024 == events.capacity())
     * ```
     */
    public open fun capacity(): Int = this.inner.capacity()

    /**
     * Returns `true` if `self` contains no `Event` values.
     *
     * # Examples
     *
     * ```kotlin
     * import mio.Events
     *
     * val events = Events.withCapacity(1024)
     * check(events.isEmpty())
     * ```
     */
    public open fun isEmpty(): Boolean = this.inner.isEmpty()

    /**
     * Returns an iterator over the `Event` values.
     *
     * # Examples
     *
     * # use std.error.Error;
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio::(Events, Poll);
     * use std.time.Duration;
     *
     * let mut events = Events.withCapacity(1024);
     * let mut poll = Poll.new()?;
     *
     * // Register handles with `poll`.
     *
     * poll.poll(events, Some(Duration.fromMillis(100)))?;
     *
     * for event in events.iter() (
     *     println("Got an event for (:?)", event.token());
     * )
     * #     Ok(())
     * # )
     * ```kotlin
     */
    public open fun iter(): Iter = Iter(inner = this, pos = 0)

    /**
     * Clearing all `Event` values from container explicitly.
     *
     * # Notes
     *
     * Events are cleared before every `poll`, so it is not required to call
     * this manually.
     *
     * # Examples
     *
     * # use std.error.Error;
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio::(Events, Poll);
     * use std.time.Duration;
     *
     * let mut events = Events.withCapacity(1024);
     * let mut poll = Poll.new()?;
     *
     * // Register handles with `poll`.
     *
     * poll.poll(events, Some(Duration.fromMillis(100)))?;
     *
     * // Clear all events.
     * events.clear();
     * assert(events.isEmpty());
     * #     Ok(())
     * # )
     * ```kotlin
     */
    public open fun clear() {
        this.inner.clear()
    }

    /**
     * Returns the inner `sys.Events`.
     */
    public open fun sys(): kotlin.reflect.KMutableProperty0<io.github.kotlinmania.mio.sys.windows.event.Events> {
        return this::inner
    }

    public open fun intoIter(): Iter = this.iter()

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugListNew(f).entries(this).finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        /**
         * Return a new `Events` capable of holding up to `capacity` events.
         *
         * # Examples
         *
         * ```kotlin
         * import mio.Events
         *
         * val events = Events.withCapacity(1024)
         * check(1024 == events.capacity())
         * ```
         */
        public fun withCapacity(capacity: Int): Events = Events(inner = io.github.kotlinmania.mio.sys.windows.event.Events.withCapacity(capacity))
    }
}

/**
 * [Events] iterator.
 *
 * This struct is created by the [iter] method on [Events].
 *
 * [Events]: struct.Events.html
 * [iter]: struct.Events.html#method.iter
 *
 * # Examples
 *
 * # use std.error.Error;
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * use mio::(Events, Poll);
 * use std.time.Duration;
 *
 * let mut events = Events.withCapacity(1024);
 * let mut poll = Poll.new()?;
 *
 * // Register handles with `poll`.
 *
 * poll.poll(events, Some(Duration.fromMillis(100)))?;
 *
 * for event in events.iter() (
 *     println("Got an event for (:?)", event.token());
 * )
 * #     Ok(())
 * # )
 * ```kotlin
 */
public open class Iter(
    public var inner: Events,
    public var pos: Int,
) : Iterable<Event> {
    override fun iterator(): Iterator<Event> =
        object : AbstractIterator<Event>() {
            override fun computeNext() {
                when (val v = this@Iter.next()) {
                    null -> done()
                    else -> setNext(v)
                }
            }
        }

    public open fun clone(): Iter = Iter(inner, pos)

    override fun toString(): String = "Iter(inner=$inner, pos=$pos)"

    public open fun next(): Event? {
        val ret = this.inner.inner.get(this.pos)?.let({ Event.fromSysEventRef(it) })
        this.pos += 1
        return ret
    }

    public open fun sizeHint(): Pair<Int, Int?> {
        val size = this.inner.inner.len()
        return Pair(size, size)
    }

    public open fun count(): Int = this.inner.inner.len()

    public companion object
}
