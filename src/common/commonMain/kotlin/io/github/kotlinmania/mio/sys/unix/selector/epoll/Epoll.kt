// port-lint: source sys/unix/selector/epoll.rs
package io.github.kotlinmania.mio.sys.unix.selector.epoll

import io.github.kotlinmania.libc.cint.MAX
import io.github.kotlinmania.libc.cint.TryFrom
import io.github.kotlinmania.libc.fuchsia.EPOLLERR
import io.github.kotlinmania.libc.fuchsia.EPOLLET
import io.github.kotlinmania.libc.fuchsia.EPOLLEXCLUSIVE
import io.github.kotlinmania.libc.fuchsia.EPOLLHUP
import io.github.kotlinmania.libc.fuchsia.EPOLLIN
import io.github.kotlinmania.libc.fuchsia.EPOLLMSG
import io.github.kotlinmania.libc.fuchsia.EPOLLONESHOT
import io.github.kotlinmania.libc.fuchsia.EPOLLOUT
import io.github.kotlinmania.libc.fuchsia.EPOLLPRI
import io.github.kotlinmania.libc.fuchsia.EPOLLRDBAND
import io.github.kotlinmania.libc.fuchsia.EPOLLRDHUP
import io.github.kotlinmania.libc.fuchsia.EPOLLRDNORM
import io.github.kotlinmania.libc.fuchsia.EPOLLWAKEUP
import io.github.kotlinmania.libc.fuchsia.EPOLLWRBAND
import io.github.kotlinmania.libc.fuchsia.EPOLLWRNORM
import io.github.kotlinmania.libc.fuchsia.EPOLL_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.EPOLL_CTL_ADD
import io.github.kotlinmania.libc.fuchsia.EPOLL_CTL_DEL
import io.github.kotlinmania.libc.fuchsia.EPOLL_CTL_MOD
import io.github.kotlinmania.libc.fuchsia.EpollEvent
import io.github.kotlinmania.libc.unix.redox.epollCreate1
import io.github.kotlinmania.libc.unix.redox.epollCtl
import io.github.kotlinmania.libc.unix.redox.epollWait
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.sys.unix.selector.epoll.statelessiosource.IoSourceState
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.convert.num.from
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.num.checkedAdd
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.fd.AsFd
import io.github.kotlinmania.rustlang.std.os.fd.BorrowedFd
import io.github.kotlinmania.rustlang.std.os.fd.OwnedFd
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd

/**
 * Unique id for use as `SelectorId`.
 */
public val NEXT_ID: AtomicUsize = AtomicUsize.new(1)

public open class Selector(
    internal var id: Int,
    public var ep: OwnedFd,
) : AsFd,
    AsRawFd {
    override fun toString(): String = "Selector(id=$id, ep=$ep)"

    public open fun tryClone(): Result<Selector, Error> = this.ep.tryClone().map({ ep -> Selector(id = this.id, ep = ep) })

    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> {
        val timeout1 =
            run { val optRecv0 = timeout?.let({ to ->
                // `Duration.asMillis` truncates, so round up. This avoids
                // turning sub-millisecond timeouts into a zero timeout, unless
                // the caller explicitly requests that by specifying a zero
                // timeout.
                TryFrom((to.checkedAdd(Duration.fromNanos(999999uL)) ?: to).asMillis()).unwrapOr(MAX)
            }); val optDefault0 = -1; optRecv0 ?: optDefault0 }
        events.clear()
        return run {
            val res = epollWait(this.ep.asRawFd(), events.deref().asMutPtr(), events.capacity(), timeout1)
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }.map({ nEvents ->
            // This is safe because `epollWait` ensures that `nEvents` are
            // assigned.
            events.setLen(nEvents.toInt())
        })
    }

    public open fun register(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> {
        val event = EpollEvent(events = interestsToEpoll(interests), u64 = Int.from(token).toULong())
        val ep = this.ep.asRawFd()
        return run {
            val res = epollCtl(ep, EPOLL_CTL_ADD, fd, event)
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }.map({ Unit })
    }

    public open fun reregister(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> {
        val event = EpollEvent(events = interestsToEpoll(interests), u64 = Int.from(token).toULong())
        val ep = this.ep.asRawFd()
        return run {
            val res = epollCtl(ep, EPOLL_CTL_MOD, fd, event)
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }.map({ Unit })
    }

    public open fun deregister(fd: RawFd): Result<Unit, Error> {
        val ep = this.ep.asRawFd()
        return run {
            val res = epollCtl(ep, EPOLL_CTL_DEL, fd, MutPtr(0L))
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }.map({ Unit })
    }

    public open fun id(): Int = this.id

    public open fun asFd(): BorrowedFd = this.ep.asFd()

    public open fun asRawFd(): RawFd = this.ep.asRawFd()

    public companion object {
        public fun new(): Result<Selector, Error> {
            // SAFETY: `epollCreate1(2)` ensures the fd is valid.
            val ep =
                OwnedFd.fromRawFd(when (val tryResult = run {
                    val res = epollCreate1(EPOLL_CLOEXEC)
                    if (res < 0) {
                        Result.Err<Selector, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<Selector, Error>(res)
                    }
                }) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Selector, Error>(tryResult.errValue()) })
            return Result.Ok<Selector, Error>(Selector(id = NEXT_ID.fetchAdd(1, Ordering.Relaxed), ep = ep))
        }
    }
}

internal fun interestsToEpoll(interests: Interest): UInt {
    var kind = EPOLLET
    if (interests.isReadable()) {
        kind = kind or EPOLLIN or EPOLLRDHUP
    }
    if (interests.isWritable()) {
        kind = kind or EPOLLOUT
    }
    if (interests.isPriority()) {
        kind = kind or EPOLLPRI
    }
    return kind.toUInt()
}

public typealias Event = EpollEvent

public typealias Events = Vec<Event, Global>

public fun token(event: Event): Token = Token(event.u64.toInt())

public fun isReadable(event: Event): Boolean = (event.events.toInt() and EPOLLIN) != 0 || (event.events.toInt() and EPOLLPRI) != 0

public fun isWritable(event: Event): Boolean = (event.events.toInt() and EPOLLOUT) != 0

public fun isError(event: Event): Boolean = (event.events.toInt() and EPOLLERR) != 0

public fun isReadClosed(event: Event): Boolean {
    // Both halves of the socket have closed
    return event.events.toInt() and EPOLLHUP != 0 || (event.events.toInt() and EPOLLIN != 0 && event.events.toInt() and EPOLLRDHUP != 0)
}

public fun isWriteClosed(event: Event): Boolean {
    // Both halves of the socket have closed
    return event.events.toInt() and EPOLLHUP != 0 || (event.events.toInt() and EPOLLOUT != 0 && event.events.toInt() and EPOLLERR != 0) || event.events.toInt() == EPOLLERR
}

public fun isPriority(event: Event): Boolean = (event.events.toInt() and EPOLLPRI) != 0

public fun isAio(arg0: Event): Boolean {
    // Not supported in the kernel, only in libc.
    return false
}

public fun isLio(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun debugDetails(f: StringBuilder, event: Event): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
    fun checkEvents(got: UInt, want: CInt): Boolean = (got.toInt() and want) != 0
    debugDetail(EventsDetails(u32), ::checkEvents, EPOLLIN, EPOLLPRI, EPOLLOUT, EPOLLRDNORM, EPOLLRDBAND, EPOLLWRNORM, EPOLLWRBAND, EPOLLMSG, EPOLLERR, EPOLLHUP, EPOLLET, EPOLLRDHUP, EPOLLONESHOT, EPOLLEXCLUSIVE, EPOLLWAKEUP, EPOLL_CLOEXEC)
    // Can't reference fields in packed structures.
    val eU64 = event.u64
    return run {
        DebugStruct(f, "epoll_event")
            .field("events", EventsDetails(event.events))
            .field("u64", eU64)
            .finish()
        Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
    }
}
