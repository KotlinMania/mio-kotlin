// port-lint: source event/event.rs
package io.github.kotlinmania.mio.event.event

import io.github.kotlinmania.mio.sys.windows.event.debugDetails
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.result.Result

/**
 * A readiness event.
 *
 * `Event` is a readiness state paired with a [Token]. It is returned by
 * [Poll.poll].
 *
 * For more documentation on polling and events, see [Poll].
 *
 * [Poll.poll]: ../struct.Poll.html#method.poll
 * [Poll]: ../struct.Poll.html
 * [Token]: ../struct.Token.html
 */
public open class Event internal constructor(
    public val fieldStorage: MutPtr,
    public val fieldLayout: TypeLayout<io.github.kotlinmania.mio.sys.windows.event.Event> = NativeHandleTypeLayout(),
) {
    public var inner: io.github.kotlinmania.mio.sys.windows.event.Event
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(inner: io.github.kotlinmania.mio.sys.windows.event.Event, fieldLayout: TypeLayout<io.github.kotlinmania.mio.sys.windows.event.Event> = NativeHandleTypeLayout()) : this(allocateNativeCell(inner, fieldLayout), fieldLayout)

    public fun pointerLayout(): TypeLayout<Event> = TransparentTypeLayout(fieldLayout, { ptr, layout -> Event(ptr, layout) }, { it.inner })

    public open fun clone(): Event = Event(inner, fieldLayout)

    /**
     * Returns the event's token.
     */
    public open fun token(): Token = io.github.kotlinmania.mio.sys.windows.event.token(this.inner)

    /**
     * Returns true if the event contains readable readiness.
     *
     * # Notes
     *
     * Out-of-band (OOB) data also triggers readable events. But most
     * applications don't actually read OOB data, this could leave an
     * application open to a Denial-of-Service (Dos) attack, see
     * <https://github.com/sandstorm-io/sandstorm-website/blob/58f93346028c0576e8147627667328eaaf4be9fa/_posts/2015-04-08-osx-security-bug.md>.
     * However because Mio uses edge-triggers it will not result in an infinite
     * loop as described in the article above.
     */
    public open fun isReadable(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isReadable(this.inner)

    /**
     * Returns true if the event contains writable readiness.
     */
    public open fun isWritable(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isWritable(this.inner)

    /**
     * Returns true if the event contains error readiness.
     *
     * Error events occur when the socket enters an error state. In this case,
     * the socket will also receive a readable or writable event. Reading or
     * writing to the socket will result in an error.
     *
     * # Notes
     *
     * Method is available on all platforms, but not all platforms trigger the
     * error event.
     *
     * The table below shows what flags are checked on what OS.
     *
     * | [OS selector] | Flag(s) checked |
     * |---------------|-----------------|
     * | [epoll]       | `EPOLLERR`      |
     * | [kqueue]      | `EV_ERROR` and `EV_EOF` with `fflags` set to `0`. |
     *
     * [OS selector]: ../struct.Poll.html#implementation-notes
     * [epoll]: https://man7.org/linux/man-pages/man7/epoll.7.html
     * [kqueue]: https://www.freebsd.org/cgi/man.cgi?query=kqueue&sektion=2
     */
    public open fun isError(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isError(this.inner)

    /**
     * Returns true if the event contains read closed readiness.
     *
     * # Notes
     *
     * Read closed readiness can be expected after any of the following have
     * occurred:
     * * The local stream has shutdown the read half of its socket
     * * The local stream has shutdown both the read half and the write half
     *   of its socket
     * * The peer stream has shutdown the write half its socket; this sends a
     *   `FIN` packet that has been received by the local stream
     *
     * Method is a best effort implementation. While some platforms may not
     * return readiness when read half is closed, it is guaranteed that
     * false-positives will not occur.
     *
     * The table below shows what flags are checked on what OS.
     *
     * | [OS selector] | Flag(s) checked |
     * |---------------|-----------------|
     * | [epoll]       | `EPOLLHUP`, or  |
     * |               | `EPOLLIN` and `EPOLLRDHUP` |
     * | [kqueue]      | `EV_EOF`        |
     *
     * [OS selector]: ../struct.Poll.html#implementation-notes
     * [epoll]: https://man7.org/linux/man-pages/man7/epoll.7.html
     * [kqueue]: https://www.freebsd.org/cgi/man.cgi?query=kqueue&sektion=2
     */
    public open fun isReadClosed(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isReadClosed(this.inner)

    /**
     * Returns true if the event contains write closed readiness.
     *
     * # Notes
     *
     * On [epoll] this is essentially a check for `EPOLLHUP` flag as the
     * local stream shutting down its write half does not trigger this event.
     *
     * On [kqueue] the local stream shutting down the write half of its
     * socket will trigger this event.
     *
     * Method is a best effort implementation. While some platforms may not
     * return readiness when write half is closed, it is guaranteed that
     * false-positives will not occur.
     *
     * The table below shows what flags are checked on what OS.
     *
     * | [OS selector] | Flag(s) checked |
     * |---------------|-----------------|
     * | [epoll]       | `EPOLLHUP`, or  |
     * |               | only `EPOLLERR`, or |
     * |               | `EPOLLOUT` and `EPOLLERR` |
     * | [kqueue]      | `EV_EOF`        |
     *
     * [OS selector]: ../struct.Poll.html#implementation-notes
     * [epoll]: https://man7.org/linux/man-pages/man7/epoll.7.html
     * [kqueue]: https://www.freebsd.org/cgi/man.cgi?query=kqueue&sektion=2
     */
    public open fun isWriteClosed(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isWriteClosed(this.inner)

    /**
     * Returns true if the event contains priority readiness.
     *
     * # Notes
     *
     * Method is available on all platforms, but not all platforms trigger the
     * priority event.
     *
     * The table below shows what flags are checked on what OS.
     *
     * | [OS selector] | Flag(s) checked |
     * |---------------|-----------------|
     * | [epoll]       | `EPOLLPRI`      |
     * | [kqueue]      | *Not supported* |
     *
     * [OS selector]: ../struct.Poll.html#implementation-notes
     * [epoll]: https://man7.org/linux/man-pages/man7/epoll.7.html
     * [kqueue]: https://www.freebsd.org/cgi/man.cgi?query=kqueue&sektion=2
     */
    public open fun isPriority(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isPriority(this.inner)

    /**
     * Returns true if the event contains AIO readiness.
     *
     * # Notes
     *
     * Method is available on all platforms, but not all platforms support AIO.
     *
     * The table below shows what flags are checked on what OS.
     *
     * | [OS selector] | Flag(s) checked |
     * |---------------|-----------------|
     * | [epoll]       | *Not supported* |
     * | [kqueue]<sup>1</sup> | `EVFILT_AIO` |
     *
     * 1: Only supported on DragonFly BSD, FreeBSD, iOS and macOS.
     *
     * [OS selector]: ../struct.Poll.html#implementation-notes
     * [epoll]: https://man7.org/linux/man-pages/man7/epoll.7.html
     * [kqueue]: https://www.freebsd.org/cgi/man.cgi?query=kqueue&sektion=2
     */
    public open fun isAio(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isAio(this.inner)

    /**
     * Returns true if the event contains LIO readiness.
     *
     * # Notes
     *
     * Method is available on all platforms, but only FreeBSD supports LIO. On
     * FreeBSD this method checks the `EVFILT_LIO` flag.
     */
    public open fun isLio(): Boolean = io.github.kotlinmania.mio.sys.windows.event.isLio(this.inner)

    /**
     * When the [alternate] flag is enabled this will print platform specific
     * details, for example the fields of the `kevent` structure on platforms that
     * use `kqueue(2)`. Note however that the output of this implementation is
     * **not** consider a part of the stable API.
     *
     * [alternate]: fmt.Formatter.alternate
     */
    public open fun fmt(f: StringBuilder): Result<Unit, Error> {
        val alternate = false
        val d = debugStructNew(f, "Event")
        d
            .field("token", this.token())
            .field("readable", this.isReadable())
            .field("writable", this.isWritable())
            .field("error", this.isError())
            .field("read_closed", this.isReadClosed())
            .field("write_closed", this.isWriteClosed())
            .field("priority", this.isPriority())
            .field("aio", this.isAio())
            .field("lio", this.isLio())
        return if (alternate) {
            open class EventDetails(
                public var value: io.github.kotlinmania.mio.sys.windows.event.Event,
            ) {
                public var field0: io.github.kotlinmania.mio.sys.windows.event.Event
                    get() = value
                    set(v) {
                        value = v
                    }

                public open fun fmt(f1: StringBuilder): Result<Unit, Error> = debugDetails(f1, this.value)
            }
            d.field("details", EventDetails(this.inner)).finish()
        } else {
            run {
                d.finish()
                Result.Ok<Unit, Error>(Unit)
            }
        }
    }

    public companion object {
        public operator fun invoke(inner: io.github.kotlinmania.mio.sys.windows.event.Event, fieldLayout: TypeLayout<io.github.kotlinmania.mio.sys.windows.event.Event> = NativeHandleTypeLayout()): Event = Event(inner, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<io.github.kotlinmania.mio.sys.windows.event.Event> = NativeHandleTypeLayout()): Event = Event(fieldStorage, fieldLayout)

        /**
         * Create a reference to an `Event` from a platform specific event.
         */
        public fun fromSysEventRef(sysEvent: io.github.kotlinmania.mio.sys.windows.event.Event): Event = rustDerefPtr<Event>(((constPtrFromRustCast(sysEvent)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
    }
}
