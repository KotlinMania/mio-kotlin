package io.github.kotlinmania.mio.sys.wasip1

import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.TcpListener
import io.github.kotlinmania.rustlang.core.net.TcpStream
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.wasi.EVENTRWFLAGS_FD_READWRITE_HANGUP
import io.github.kotlinmania.wasi.EVENTTYPE_CLOCK
import io.github.kotlinmania.wasi.EVENTTYPE_FD_READ
import io.github.kotlinmania.wasi.EVENTTYPE_FD_WRITE
import io.github.kotlinmania.wasi.Event
import io.github.kotlinmania.wasi.EventFdReadwrite
import io.github.kotlinmania.wasi.Eventrwflags
import io.github.kotlinmania.wasi.Eventtype

public fun accept(listener: TcpListener): Result<Pair<TcpStream, SocketAddr>, Error> {
    val (stream, addr) = when (val tryResult = listener.accept()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pair<TcpStream, SocketAddr>, Error>(tryResult.errValue()) }
    when (val tryResult = stream.setNonblocking(true)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Pair<TcpStream, SocketAddr>, Error>(tryResult.errValue())
    }
    return Result.Ok<Pair<TcpStream, SocketAddr>, Error>(Pair(stream, addr))
}

public typealias Events = Vec<Event, Global>

public fun token(event: Event): Token = Token(event.userdata.toInt())

public fun isReadable(event: Event): Boolean = event.type == EVENTTYPE_FD_READ

public fun isWritable(event: Event): Boolean = event.type == EVENTTYPE_FD_WRITE

public fun isError(arg0: Event): Boolean {
    // Not supported? It could be that `wasi.Event.error` could be used for
    // this, but the docs say `error that occurred while processing the
    // subscription request`, so it checked in`Select.select` already.
    return false
}

public fun isReadClosed(event: Event): Boolean = event.type == EVENTTYPE_FD_READ && (event.fdReadwrite.flags and EVENTRWFLAGS_FD_READWRITE_HANGUP) != 0

public fun isWriteClosed(event: Event): Boolean = event.type == EVENTTYPE_FD_WRITE && (event.fdReadwrite.flags and EVENTRWFLAGS_FD_READWRITE_HANGUP) != 0

public fun isPriority(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun isAio(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun isLio(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun debugDetails(f: StringBuilder, event: Event): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
    fun checkFlag(got: Eventrwflags, want: Eventrwflags): Boolean = (got and want) != 0
    open class EventFdReadwriteDetails(
        public var value: EventFdReadwrite,
    ) {
        public var field0: EventFdReadwrite
            get() = value
            set(v) {
                value = v
            }

        public open fun fmt(f1: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
            run {
                debugStructNew(f1, "EventFdReadwrite")
                    .field("nbytes", this.value.nbytes)
                    .field("flags", EventrwflagsDetails(this.value.flags))
                    .finish()
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
    }
    debugDetail(TypeDetails(Eventtype), PartialEq::eq, EVENTTYPE_CLOCK, EVENTTYPE_FD_READ, EVENTTYPE_FD_WRITE)
    debugDetail(EventrwflagsDetails(Eventrwflags), ::checkFlag, EVENTRWFLAGS_FD_READWRITE_HANGUP)
    return run {
        debugStructNew(f, "Event")
            .field("userdata", event.userdata)
            .field("error", event.error)
            .field("type", TypeDetails(event.type))
            .field("fd_readwrite", EventFdReadwriteDetails(event.fdReadwrite))
            .finish()
        Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
    }
}
