// port-lint: source sys/windows/event.rs
package io.github.kotlinmania.mio.sys.windows.event

import io.github.kotlinmania.mio.sys.windows.afd.POLL_ABORT
import io.github.kotlinmania.mio.sys.windows.afd.POLL_ACCEPT
import io.github.kotlinmania.mio.sys.windows.afd.POLL_CONNECT
import io.github.kotlinmania.mio.sys.windows.afd.POLL_CONNECT_FAIL
import io.github.kotlinmania.mio.sys.windows.afd.POLL_DISCONNECT
import io.github.kotlinmania.mio.sys.windows.afd.POLL_LOCAL_CLOSE
import io.github.kotlinmania.mio.sys.windows.afd.POLL_RECEIVE
import io.github.kotlinmania.mio.sys.windows.afd.POLL_RECEIVE_EXPEDITED
import io.github.kotlinmania.mio.sys.windows.afd.POLL_SEND
import io.github.kotlinmania.mio.sys.windows.iocp.CompletionStatus
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.convert.num.from
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

public open class Event(
    public var flags: UInt,
    public var data: ULong,
) {
    public open fun clone(): Event = Event(flags, data)

    public open fun setReadable() {
        this.flags = this.flags or POLL_RECEIVE
    }

    public open fun toCompletionStatus(): CompletionStatus = CompletionStatus.new(this.flags, this.data.toInt(), MutPtr(0L))

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Event> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Event",
                    fields = listOf(
                        FieldSpec("flags", 4L, 4L),
                        FieldSpec("data", 8L, 8L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Event(
                        (PrimitiveLayouts.U32).readNative(addr),
                        (PrimitiveLayouts.U64).readNative(addr + 8L),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.U32).writeNative(addr, value.flags)
                    (PrimitiveLayouts.U64).writeNative(addr + 8L, value.data)
                },
            )

        public fun typeLayout(): StructTypeLayout<Event> = TYPE_LAYOUT

        public fun new(token: Token): Event = Event(flags = 0u, data = Int.from(token).toULong())

        public fun fromCompletionStatus(status: CompletionStatus): Event = Event(flags = status.bytesTransferred(), data = status.token().toULong())
    }
}

public fun token(event: Event): Token = Token(event.data.toInt())

public val READABLE_FLAGS: UInt = POLL_RECEIVE or POLL_DISCONNECT or POLL_ACCEPT or POLL_ABORT or POLL_CONNECT_FAIL

public val WRITABLE_FLAGS: UInt = POLL_SEND or POLL_ABORT or POLL_CONNECT_FAIL

public val ERROR_FLAGS: UInt = POLL_CONNECT_FAIL

public val READ_CLOSED_FLAGS: UInt = POLL_DISCONNECT or POLL_ABORT or POLL_CONNECT_FAIL

public val WRITE_CLOSED_FLAGS: UInt = POLL_ABORT or POLL_CONNECT_FAIL

public fun isReadable(event: Event): Boolean = event.flags and READABLE_FLAGS != 0u

public fun isWritable(event: Event): Boolean = event.flags and WRITABLE_FLAGS != 0u

public fun isError(event: Event): Boolean = event.flags and ERROR_FLAGS != 0u

public fun isReadClosed(event: Event): Boolean = event.flags and READ_CLOSED_FLAGS != 0u

public fun isWriteClosed(event: Event): Boolean = event.flags and WRITE_CLOSED_FLAGS != 0u

public fun isPriority(event: Event): Boolean = event.flags and POLL_RECEIVE_EXPEDITED != 0u

public fun isAio(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun isLio(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun debugDetails(f: StringBuilder, event: Event): Result<Unit, Error> {
    fun checkFlags(got: UInt, want: UInt): Boolean = (got and want) != 0u
    debugDetail(FlagsDetails(u32), ::checkFlags, POLL_RECEIVE, POLL_RECEIVE_EXPEDITED, POLL_SEND, POLL_DISCONNECT, POLL_ABORT, POLL_LOCAL_CLOSE, POLL_CONNECT, POLL_ACCEPT, POLL_CONNECT_FAIL)
    return run {
        debugStructNew(f, "event")
            .field("flags", FlagsDetails(event.flags))
            .field("data", event.data)
            .finish()
        Result.Ok<Unit, Error>(Unit)
    }
}

public open class Events internal constructor(
    /**
     * Raw I/O event completions are filled in here by the call to `getMany`
     * on the completion port above. These are then processed to run callbacks
     * which figure out what to do after the event is done.
     */
    public var statuses: List<CompletionStatus>,
    eventsCtorArg: Vec<Event, Global>,
) {
    /**
     * Literal events returned by `get` to the upwards `EventLoop`. This file
     * doesn't really modify this (except for the waker), instead almost all
     * events are filled in by the `ReadinessQueue` from the `poll` module.
     */
    public var events: Vec<Event, Global> = eventsCtorArg
        internal set

    public open fun isEmpty(): Boolean = this.events.isEmpty()

    public open fun capacity(): Int = this.events.capacity()

    public open fun len(): Int = this.events.len()

    public open fun get(idx: Int): Event? = this.events.getChecked(idx)

    public open fun clear() {
        this.events.clear()
        for (idx in this.statuses.indices) {
            this.statuses[idx] = CompletionStatus.zero()
        }
    }

    public companion object {
        public operator fun invoke(
            statuses: List<CompletionStatus>,
            events: Vec<Event, Global>,
        ): Events = Events(
            statuses = statuses,
            eventsCtorArg = events,
        )

        public fun withCapacity(cap: Int): Events {
            // Note that it's possible for the output `events` to grow beyond the
            // capacity as it can also include deferred events, but that's certainly
            // not the end of the world!
            return Events(statuses = Vec.fromElem(CompletionStatus.zero(), cap, NativeHandleTypeLayout<CompletionStatus>()).intoBoxedSlice(), events = Vec.withCapacity<Event>(cap, Event.TYPE_LAYOUT))
        }
    }
}
