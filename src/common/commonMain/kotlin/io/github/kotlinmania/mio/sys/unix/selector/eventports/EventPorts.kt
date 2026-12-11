// port-lint: source sys/unix/selector/event_ports.rs
package io.github.kotlinmania.mio.sys.unix.selector.eventports

import io.github.kotlinmania.libc.clong.From
import io.github.kotlinmania.libc.fuchsia.ENOENT
import io.github.kotlinmania.libc.fuchsia.ETIME
import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.NfdsT
import io.github.kotlinmania.libc.fuchsia.POLLERR
import io.github.kotlinmania.libc.fuchsia.POLLHUP
import io.github.kotlinmania.libc.fuchsia.POLLIN
import io.github.kotlinmania.libc.fuchsia.POLLOUT
import io.github.kotlinmania.libc.fuchsia.POLLPRI
import io.github.kotlinmania.libc.fuchsia.POLLRDBAND
import io.github.kotlinmania.libc.fuchsia.POLLRDNORM
import io.github.kotlinmania.libc.fuchsia.POLLWRBAND
import io.github.kotlinmania.libc.fuchsia.POLLWRNORM
import io.github.kotlinmania.libc.fuchsia.Pollfd
import io.github.kotlinmania.libc.fuchsia.Timespec
import io.github.kotlinmania.libc.fuchsia.UintptrT
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.poll
import io.github.kotlinmania.libc.timet.MAX
import io.github.kotlinmania.libc.unix.solarish.PORT_SOURCE_FD
import io.github.kotlinmania.libc.unix.solarish.PORT_SOURCE_USER
import io.github.kotlinmania.libc.unix.solarish.PortEvent
import io.github.kotlinmania.libc.unix.solarish.portAssociate
import io.github.kotlinmania.libc.unix.solarish.portCreate
import io.github.kotlinmania.libc.unix.solarish.portDissociate
import io.github.kotlinmania.libc.unix.solarish.portGetn
import io.github.kotlinmania.libc.unix.solarish.portSend
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.log
import io.github.kotlinmania.mio.sys.unix.selector.eventports.registerediosource.IoSourceState
import io.github.kotlinmania.mio.sys.unix.selector.eventports.registerediosource.RegistrationRecord
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.trace
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.convert.num.from
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.ffi.primitives.CShort
import io.github.kotlinmania.rustlang.core.ffi.primitives.CUshort
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.mutPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.num.checkedSub
import io.github.kotlinmania.rustlang.core.num.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.MutRef
import io.github.kotlinmania.rustlang.core.ptr.mutptr.add
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.mutptr.write
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.getMut
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.getMut
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.fd.AsFd
import io.github.kotlinmania.rustlang.std.os.fd.BorrowedFd
import io.github.kotlinmania.rustlang.std.os.fd.OwnedFd
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.rustlang.std.time.Instant

/**
 * Unique id for use as `SelectorId`.
 */
public val NEXT_ID: AtomicUsize = AtomicUsize.new(1)

public typealias EventMask = CInt

public val READ_EVENTS: EventMask = POLLIN.toInt()

public val WRITE_EVENTS: EventMask = POLLOUT.toInt()

public val ERROR_EVENTS: EventMask = POLLERR.toInt() or POLLHUP.toInt()

public open class Selector(
    internal var id: Int,
    public var port: OwnedFd,
    public var state: SelectorState,
    public var events: EventBuffer,
) : AsFd,
    AsRawFd {
    override fun toString(): String = "Selector(id=$id, port=$port, state=$state, events=$events)"

    public open fun tryClone(): Result<Selector, Error> = this.port.tryClone().map({ port -> Selector(id = this.id, port = port, events = EventBuffer.new(), state = this.state) })

    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> = this.state.select(this.port.asRawFd(), events, timeout, this.events)

    public open fun register(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> = this.registerInternal(fd, token, interests).map({ Unit })

    public open fun registerInternal(fd: RawFd, token: Token, interests: Interest): Result<RegistrationRecord, Error> = this.state.register(this.port.asRawFd(), fd, token, interests)

    public open fun reregister(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> = this.state.reregister(this.port.asRawFd(), fd, token, interests)

    public open fun deregister(fd: RawFd): Result<Unit, Error> = this.state.deregister(this.port.asRawFd(), fd)

    public open fun wake(token: Token): Result<Unit, Error> = this.state.wake(this.port.asRawFd(), token)

    public open fun id(): Int = this.id

    public open fun asFd(): BorrowedFd = this.port.asFd()

    public open fun asRawFd(): RawFd = this.port.asRawFd()

    public companion object {
        public fun new(): Result<Selector, Error> {
            // SAFETY: `portCreate(3C)` returns a valid fd on success.
            val port =
                OwnedFd.fromRawFd(when (val tryResult = run {
                    val res = portCreate()
                    if (res < 0) {
                        Result.Err<Selector, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<Selector, Error>(res)
                    }
                }) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Selector, Error>(tryResult.errValue()) })
            when (val tryResult = run {
                val res1 = fcntl(port.asRawFd(), F_SETFD, FD_CLOEXEC)
                if (res1 < 0) {
                    Result.Err<Selector, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Selector, Error>(res1)
                }
            }) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Selector, Error>(tryResult.errValue())
            }
            return Result.Ok<Selector, Error>(Selector(id = NEXT_ID.fetchAdd(1, Ordering.Relaxed), port = port, events = EventBuffer.new(), state = SelectorState(fds = Mutex.new(mutableMapOf()))))
        }
    }
}

public open class EventBuffer internal constructor(
    portEventsCtorArg: Vec<PortEvent, Global>,
    pollFdsCtorArg: Vec<Pollfd, Global>,
) {
    public var portEvents: Vec<PortEvent, Global> = portEventsCtorArg
        internal set

    public var pollFds: Vec<Pollfd, Global> = pollFdsCtorArg
        internal set

    override fun toString(): String = "EventBuffer(portEvents=$portEvents, pollFds=$pollFds)"

    // SAFETY: `EventBuffer` is only scratch storage for `portGetn` and `poll`
    // results and is only accessed through `Selector.select`, which requires
    // `self`.

    public companion object {
        public operator fun invoke(
            portEvents: Vec<PortEvent, Global>,
            pollFds: Vec<Pollfd, Global>,
        ): EventBuffer = EventBuffer(
            portEventsCtorArg = portEvents,
            pollFdsCtorArg = pollFds,
        )

        public fun new(): EventBuffer = EventBuffer(portEvents = Vec.new<PortEvent>(NativeHandleTypeLayout<PortEvent>()), pollFds = Vec.new<Pollfd>(NativeHandleTypeLayout<Pollfd>()))
    }
}

public open class SelectorState internal constructor(
    fdsCtorArg: Mutex<MutableMap<RawFd, FdData>>,
) {
    public var fds: Mutex<MutableMap<RawFd, FdData>> = fdsCtorArg
        internal set

    override fun toString(): String = "SelectorState(fds=$fds)"

    public open fun select(port: RawFd, events: Events, timeout: Duration?, eventBuffer: EventBuffer): Result<Unit, Error> {
        events.clear()
        if (events.capacity() == 0) {
            return Result.Ok<Unit, Error>(Unit)
        }
        eventBuffer.portEvents.clear()
        if (eventBuffer.portEvents.capacity() < events.capacity()) {
            eventBuffer.portEvents.reserve(events.capacity() - eventBuffer.portEvents.capacity())
        }
        val start = Instant.now()
        var attempted = false
        while (true) {
            withStackFrame { stackFrame ->
                val currentTimeout =
                    if (attempted) {
                        when (timeout) {
                            null -> null
                            else -> {
                                val timeout1 = timeout
                                when (val matchVal = timeout1.checkedSub(start.elapsed())) {
                                    null -> {
                                        return Result.Ok<Unit, Error>(Unit)
                                    }
                                    else -> {
                                        val timeout2 = matchVal
                                        timeout2
                                    }
                                }
                            }
                        }
                    } else {
                        timeout
                    }
                val pollFallbackOnTimeout = currentTimeout == null && this.hasFallbackFds()
                val currentTimeout1 =
                    (currentTimeout ?: run {
                        if (pollFallbackOnTimeout) {
                            Duration.ZERO
                        } else {
                            null
                        }
                    })
                val timeout3 = timeoutToTimespec(currentTimeout1)
                val timeout4 = run { val optRecv0 = timeout3?.let({ timeout4 -> mutPtrFromRustCast(timeout4) }); val optDefault0 = MutPtr(0L); optRecv0 ?: optDefault0 }
                val localStorageL189C12 = stackFrame.alloc(PrimitiveLayouts.I32, 1)
                eventBuffer.portEvents.clear()
                log(trace, "waiting for Solaris event port events")
                val res1 = run {
                    val res = portGetn(port, eventBuffer.portEvents.asMutPtr(), eventBuffer.portEvents.capacity().toUInt(), localStorageL189C12, timeout4)
                    if (res < 0) {
                        Result.Err<Unit, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<Unit, Error>(res)
                    }
                }
                attempted = true
                if (res1 is Result.Err) {
                    val err = res1.errValue()
                    when (err.rawOsError()) {
                        ETIME -> localStorageL189C12.write(0)
                        else -> {
                            return Result.Err<Unit, Error>(err)
                        }
                    }
                }
                if (localStorageL189C12.read() == 0) {
                    when (val tryResult = this.pollRegisteredFds(events, pollFallbackOnTimeout)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                    }
                    return Result.Ok<Unit, Error>(Unit)
                }
                log(trace, "Solaris event port returned {nget} events")
                // SAFETY: `portGetn` initialized exactly the first `nget` entries.
                eventBuffer.portEvents.setLen(localStorageL189C12.read())
                when (val tryResult = this.processEvents(port, eventBuffer, events)) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                }
                if (!events.isEmpty()) {
                    return Result.Ok<Unit, Error>(Unit)
                }
            }
        }
    }

    public open fun processEvents(port: RawFd, eventBuffer: EventBuffer, events: Events): Result<Unit, Error> {
        val fds = this.fds.lock()
        val rawEvents = eventBuffer.portEvents.asSlice()
        val pollFds = eventBuffer.pollFds
        events.deref().reserve(rawEvents.len())
        pollFds.clear()
        pollFds.reserve(rawEvents.len())
        for (event in rawEvents) {
            if (event.portevSource != PORT_SOURCE_FD.toUShort()) {
                continue
            }
            val fd = ((event.portevObject as Any?) as RawFd)
            val data = fds.deref().get(fd) ?: continue
            pollFds.push(Pollfd(fd = fd, events = interestsToPort(data.interests).toShort(), revents = 0))
        }
        if (!pollFds.isEmpty()) {
            when (val tryResult = run {
                val res = poll(pollFds.asMutPtr(), ((pollFds.len() as Any?) as NfdsT), 0)
                if (res < 0) {
                    Result.Err<Result<Int>, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Result<Int>, Error>(res)
                }
            }) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
            }
        }
        val pollFds1 = ArrayDeque(pollFds.asSlice())
        for (event1 in rawEvents) {
            if (event1.portevSource == PORT_SOURCE_USER.toUShort()) {
                pushEvent(events, PORT_SOURCE_USER.toUShort(), 0uL, Token(event1.portevUser.toInt()), event1.portevEvents)
            } else if (event1.portevSource == PORT_SOURCE_FD.toUShort()) {
                val fd1 = ((event1.portevObject as Any?) as RawFd)
                val generation = event1.portevUser.toInt()
                val data1 = fds.deref().getMut(fd1) ?: continue
                val currentInterestEvents = interestsToPort(data1.interests)
                val pollEvents =
                    pollFds1.removeFirstOrNull()?.let({ pollFd ->
                        check(pollFd.fd == fd1)
                        if (pollFd.revents == 0.toShort()) {
                            null
                        } else {
                            CInt.from(pollFd.revents)
                        }
                    })
                val pollEvents2 = pollEvents ?: run {
                    if (event1.portevEvents and ERROR_EVENTS == 0) {
                        val generation1 = maxOf(data1.generation.wrappingAdd(1), 1)
                        when (val tryResult = associate(port, fd1, data1.interests, generation1)) {
                            is Result.Ok<*, *> -> tryResult.okValue()
                            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                        }
                        data1.generation = generation1
                        data1.associated = true
                        data1.needsFallback = false
                        data1.fallbackWritable = false
                        continue
                    }
                    val pollEvents1 = event1.portevEvents
                    if (data1.generation != generation && pollEvents1 and currentInterestEvents == 0) {
                        val generation2 = maxOf(data1.generation.wrappingAdd(1), 1)
                        when (val tryResult = associate(port, fd1, data1.interests, generation2)) {
                            is Result.Ok<*, *> -> tryResult.okValue()
                            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                        }
                        data1.generation = generation2
                        data1.associated = true
                        data1.needsFallback = false
                        data1.fallbackWritable = false
                        continue
                    }
                    val generation3 = maxOf(data1.generation.wrappingAdd(1), 1)
                    when (val tryResult = associate(port, fd1, data1.interests, generation3)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                    }
                    data1.generation = generation3
                    data1.associated = true
                    data1.needsFallback = false
                    data1.fallbackWritable = false
                    pushEvent(events, PORT_SOURCE_FD.toUShort(), fd1.toULong(), data1.token, pollEvents1)
                    continue
                }
                if (data1.generation != generation && pollEvents2 and currentInterestEvents == 0) {
                    val generation4 = maxOf(data1.generation.wrappingAdd(1), 1)
                    when (val tryResult = associate(port, fd1, data1.interests, generation4)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                    }
                    data1.generation = generation4
                    data1.associated = true
                    data1.needsFallback = false
                    data1.fallbackWritable = false
                    continue
                }
                // Event ports disassociate an fd after delivery. Re-associate
                // only interests that were not delivered, and use fallback
                // polling for delivered interests so sources that clear
                // readiness without reregistering can observe future events.
                val generation5 = maxOf(data1.generation.wrappingAdd(1), 1)
                val remainingInterests = data1.interests.remove((interestsFromEvent(pollEvents2) ?: data1.interests))
                if (remainingInterests != null) {
                    val remainingInterests1 = remainingInterests
                    when (val tryResult = associate(port, fd1, remainingInterests1, generation5)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                    }
                    data1.associated = true
                } else {
                    data1.associated = false
                }
                data1.generation = generation5
                data1.needsFallback = true
                data1.fallbackWritable = false
                pushEvent(events, PORT_SOURCE_FD.toUShort(), fd1.toULong(), data1.token, pollEvents2)
            }
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun pollRegisteredFds(events: Events, includeWritableOnly: Boolean): Result<Unit, Error> {
        val fds = this.fds.lock()
        if (fds.deref().isEmpty()) {
            return Result.Ok<Unit, Error>(Unit)
        }
        val pollFds = Vec.new<Pollfd>(NativeHandleTypeLayout<Pollfd>())
        val tokens = Vec.new()
        val fallbackWritable = Vec.new()
        for ((fd, data) in fds.deref().iter()) {
            if (!data.needsFallback) {
                continue
            }
            pollFds.push(Pollfd(fd = fd, events = interestsToPort(data.interests).toShort(), revents = 0))
            tokens.push(data.token)
            fallbackWritable.push(data.fallbackWritable)
        }
        if (pollFds.isEmpty()) {
            return Result.Ok<Unit, Error>(Unit)
        }
        when (val tryResult = run {
            val res = poll(pollFds.asMutPtr(), ((pollFds.len() as Any?) as NfdsT), 0)
            if (res < 0) {
                Result.Err<Result<Int>, Error>(Error.lastOsError())
            } else {
                Result.Ok<Result<Int>, Error>(res)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        events.deref().reserve(pollFds.len())
        for ((pollFd, token, fallbackWritable1) in ((pollFds.zip(tokens)).zip(fallbackWritable))) {
            if (pollFd.revents != 0) {
                val revents = CInt.from(pollFd.revents)
                val writableOnly = revents and WRITE_EVENTS.inv() == 0
                if (includeWritableOnly || fallbackWritable1 || !writableOnly) {
                    pushEvent(events, PORT_SOURCE_FD.toUShort(), pollFd.fd.toULong(), token, revents)
                    if (writableOnly) {
                        when (val matchVal = fds.deref().getMut(pollFd.fd)) {
                            null -> {}
                            else -> {
                                val data1 = matchVal
                                data1.fallbackWritable = false
                            }
                        }
                    }
                }
            }
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun hasFallbackFds(): Boolean =
        this.fds
            .lock().deref().values()
            .any({ data -> data.needsFallback })

    public open fun register(port: RawFd, fd: RawFd, token: Token, interests: Interest): Result<RegistrationRecord, Error> {
        val fds = this.fds.lock()
        val record = RegistrationRecord.new()
        when (val tryResult = associate(port, fd, interests, 1)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<RegistrationRecord, Error>(tryResult.errValue())
        }
        fds.deref().insert(fd, FdData(token = token, interests = interests, generation = 1, associated = true, needsFallback = true, fallbackWritable = true))
        return Result.Ok<RegistrationRecord, Error>(record)
    }

    public open fun reregister(port: RawFd, fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> {
        val fds = this.fds.lock()
        val data = when (val tryResult = (fds.deref().getMut(fd)?.let { Result.Ok<FdData, ErrorKind>(it) } ?: Result.Err<FdData, ErrorKind>(ErrorKind.NotFound))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
        val generation = maxOf(data.generation.wrappingAdd(1), 1)
        when (val tryResult = associate(port, fd, interests, generation)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        data.token = token
        data.interests = interests
        data.generation = generation
        data.associated = true
        data.needsFallback = true
        data.fallbackWritable = true
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun deregister(port: RawFd, fd: RawFd): Result<Unit, Error> {
        val fds = this.fds.lock()
        val data = when (val tryResult = (fds.deref().remove(fd)?.let { Result.Ok<FdData, ErrorKind>(it) } ?: Result.Err<FdData, ErrorKind>(ErrorKind.NotFound))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
        if (data.associated) {
            when (val tryResult = dissociate(port, fd)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
            }
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun wake(port: RawFd, token: Token): Result<Unit, Error> =
        run {
            val res = portSend(port, POLLIN.toInt(), MutPtr(Int.from(token).toLong()))
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }.map({ Unit })

    public companion object {
        public operator fun invoke(
            fds: Mutex<MutableMap<RawFd, FdData>>,
        ): SelectorState = SelectorState(
            fdsCtorArg = fds,
        )
    }
}

public open class FdData(
    public var token: Token,
    public var interests: Interest,
    public var generation: Int,
    public var associated: Boolean,
    public var needsFallback: Boolean,
    public var fallbackWritable: Boolean,
) {
    override fun toString(): String = "FdData(token=$token, interests=$interests, generation=$generation, associated=$associated, needsFallback=$needsFallback, fallbackWritable=$fallbackWritable)"

    public companion object
}

internal fun pushEvent(events: Events, source: CUshort, obj: UintptrT, token: Token, eventMask: EventMask) {
    when (val matchVal = events.iterMut().find({ event -> event.value.portevUser.toInt() == Int.from(token) })) {
        null -> {
            events.push(Event(PortEvent(portevEvents = eventMask, portevSource = source, portevPad = 0, portevObject = obj, portevUser = MutPtr(Int.from(token).toLong())), fieldLayout = NativeHandleTypeLayout<PortEvent>()))
        }
        else -> {
            val event = matchVal
            event.value.portevEvents = event.value.portevEvents or eventMask
        }
    }
}

internal fun associate(port: RawFd, fd: RawFd, interests: Interest, generation: Int): Result<Unit, Error> =
    run {
        val res = portAssociate(port, PORT_SOURCE_FD, fd.toULong(), interestsToPort(interests), MutPtr(generation.toLong()))
        if (res < 0) {
            Result.Err<Unit, Error>(Error.lastOsError())
        } else {
            Result.Ok<Unit, Error>(res)
        }
    }.map({ Unit })

internal fun dissociate(port: RawFd, fd: RawFd): Result<Unit, Error> =
    run {
        val res = portDissociate(port, PORT_SOURCE_FD, fd.toULong())
        if (res < 0) {
            Result.Err<Unit, Error>(Error.lastOsError())
        } else {
            Result.Ok<Unit, Error>(res)
        }
    }.map({ Unit }).orElse({ err ->
        if (err.rawOsError() == ENOENT) {
            Result.Ok<Unit, Error>(Unit)
        } else {
            Result.Err<Unit, Error>(err)
        }
    })

internal fun timeoutToTimespec(timeout: Duration?): Timespec? = timeout?.let({ timeout1 -> Timespec(tvSec = minOf(timeout1.asSecs(), MAX.toULong()).toLong(), tvNsec = From(timeout1.subsecNanos().toInt())) })

internal fun interestsToPort(interests: Interest): EventMask {
    var events = 0
    if (interests.isReadable()) {
        events = events or READ_EVENTS
    }
    if (interests.isWritable()) {
        events = events or WRITE_EVENTS
    }
    return events
}

internal fun interestsFromEvent(events: EventMask): Interest? {
    var interests = null
    if ((events and READ_EVENTS) != 0) {
        interests = Interest.READABLE
    }
    if ((events and WRITE_EVENTS) != 0) {
        interests = when (interests) {
            null -> Interest.WRITABLE
            else -> {
                val interests1 = interests
                interests1.add(Interest.WRITABLE)
            }
        }
    }
    return interests
}

public open class Event internal constructor(
    public val fieldStorage: MutPtr,
    public val fieldLayout: TypeLayout<PortEvent> = NativeHandleTypeLayout(),
) {
    public var field0: PortEvent
        get() = value
        set(v) {
            value = v
        }

    public var value: PortEvent
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(value: PortEvent, fieldLayout: TypeLayout<PortEvent> = NativeHandleTypeLayout()) : this(allocateNativeCell(value, fieldLayout), fieldLayout)

    public fun pointerLayout(): TypeLayout<Event> = TransparentTypeLayout(fieldLayout, { ptr, layout -> Event(ptr, layout) }, { it.value })

    public open fun clone(): Event = Event(value, fieldLayout)

    public open fun deref(): PortEvent = this.value

    public open fun derefMut(): PortEvent = MutRef(allocateNativeCell(this.value, this.fieldLayout).rawAddress, this.fieldLayout)

    public companion object {
        public operator fun invoke(value: PortEvent, fieldLayout: TypeLayout<PortEvent> = NativeHandleTypeLayout()): Event = Event(value, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<PortEvent> = NativeHandleTypeLayout()): Event = Event(fieldStorage, fieldLayout)
    }
}

public open class Events internal constructor(
    valueCtorArg: Vec<Event, Global>,
) {
    public var value: Vec<Event, Global> = valueCtorArg
        internal set

    public var field0: Vec<Event, Global>
        get() = value
        set(v) {
            value = v
        }

    public open fun deref(): Vec<Event, Global> = this.value

    public open fun derefMut(): Vec<Event, Global> = this.value

    // `Events` cannot derive `Send` or `Sync` because of the
    // `portevUser: * cVoid` field in `libc.portEvent`. Mio stores tokens in
    // `portevUser`, and its event API only exposes those tokens and readiness
    // flags without allowing shared mutation of the raw pointer field.

    public companion object {
        public operator fun invoke(
            value: Vec<Event, Global>,
        ): Events = Events(
            valueCtorArg = value,
        )

        public fun withCapacity(capacity: Int): Events = Events(Vec.withCapacity<Event>(capacity, NativeHandleTypeLayout<Event>()))
    }
}

public fun token(event: Event): Token = Token(event.value.portevUser.toInt())

public fun isReadable(event: Event): Boolean = (event.value.portevEvents and POLLIN.toInt()) != 0 || (event.value.portevEvents and POLLPRI.toInt()) != 0

public fun isWritable(event: Event): Boolean = (event.value.portevEvents and POLLOUT.toInt()) != 0

public fun isError(event: Event): Boolean = (event.value.portevEvents and POLLERR.toInt()) != 0

public fun isReadClosed(event: Event): Boolean = (event.value.portevEvents and POLLHUP.toInt()) != 0

public fun isWriteClosed(event: Event): Boolean = (event.value.portevEvents and POLLHUP.toInt()) != 0 || ((event.value.portevEvents and POLLOUT.toInt()) != 0 && (event.value.portevEvents and POLLERR.toInt()) != 0) || event.value.portevEvents == POLLERR.toInt()

public fun isPriority(event: Event): Boolean = (event.value.portevEvents and POLLPRI.toInt()) != 0

public fun isAio(arg0: Event): Boolean = false

public fun isLio(arg0: Event): Boolean = false

public fun debugDetails(f: StringBuilder, event: Event): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
    fun checkEvents(got: EventMask, want: CShort): Boolean = (got and CInt.from(want)) != 0
    debugDetail(EventsDetails(EventMask), ::checkEvents, POLLIN, POLLPRI, POLLOUT, POLLRDNORM, POLLRDBAND, POLLWRNORM, POLLWRBAND, POLLERR, POLLHUP)
    return run {
        DebugStruct(f, "port_event")
            .field("events", EventsDetails(event.value.portevEvents))
            .field("source", event.value.portevSource)
            .field("object", event.value.portevObject)
            .field("user", event.value.portevUser)
            .finish()
        Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
    }
}
