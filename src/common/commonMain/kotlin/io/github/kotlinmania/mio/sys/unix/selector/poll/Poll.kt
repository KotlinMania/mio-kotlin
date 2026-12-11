// port-lint: source sys/unix/selector/poll.rs
package io.github.kotlinmania.mio.sys.unix.selector.poll

import io.github.kotlinmania.libc.cint.MAX
import io.github.kotlinmania.libc.fuchsia.EAGAIN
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
import io.github.kotlinmania.libc.hermit.POLLRDHUP
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.log
import io.github.kotlinmania.mio.sys.unix.selector.poll.registerediosource.IoSourceState
import io.github.kotlinmania.mio.sys.unix.selector.poll.registerediosource.RegistrationRecord
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.trace
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.ffi.primitives.CShort
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.replace
import io.github.kotlinmania.rustlang.core.num.checkedAdd
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.mutptr.asMut
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchSub
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.sync.nonpoison.condvar.Condvar
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import kotlin.experimental.and
import kotlin.experimental.inv
import kotlin.experimental.or
import io.github.kotlinmania.mio.sys.unix.waker.selector.Waker as WakerInternal

/**
 * Unique id for use as `SelectorId`.
 */
public val NEXT_ID: AtomicUsize = AtomicUsize.new(1)

public open class Selector(
    public var state: SelectorState,
) {
    override fun toString(): String = "Selector(state=$state)"

    public open fun tryClone(): Result<Selector, Error> {
        val state = this.state.clone()
        return Result.Ok<Selector, Error>(Selector(state = state))
    }

    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> = this.state.select(events, timeout)

    public open fun register(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> = this.state.register(fd, token, interests)

    public open fun registerInternal(fd: RawFd, token: Token, interests: Interest): Result<RegistrationRecord, Error> = this.state.registerInternal(fd, token, interests)

    public open fun reregister(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> = this.state.reregister(fd, token, interests)

    public open fun deregister(fd: RawFd): Result<Unit, Error> = this.state.deregister(fd)

    public open fun wake(token: Token): Result<Unit, Error> = this.state.wake(token)

    public open fun id(): Int = this.state.id

    public companion object {
        public fun new(): Result<Selector, Error> {
            val state = when (val tryResult = SelectorState.new()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Selector, Error>(tryResult.errValue()) }
            return Result.Ok<Selector, Error>(Selector(state = state))
        }
    }
}

/**
 * Interface to poll.
 */
public open class SelectorState internal constructor(
    fdsCtorArg: Mutex<Fds>,
    pendingRemovalCtorArg: Mutex<Vec<RawFd, Global>>,
    pendingWakeTokenCtorArg: Mutex<Token?>,
    /**
     * Data is written to this to wake up the current instance of `wait`, which can occur when the
     * user notifies it (in which case `notified` would have been set) or when an operation needs
     * to occur (in which case `waitingOperations` would have been incremented).
     */
    public var notifyWaker: WakerInternal,
    /**
     * The number of operations (`add`, `modify` or `delete`) that are currently waiting on the
     * mutex to become free. When this is nonzero, `wait` must be suspended until it reaches zero
     * again.
     */
    public var waitingOperations: AtomicUsize,
    /**
     * The condition variable that gets notified when `waitingOperations` reaches zero or
     * `notified` becomes true.
     *
     * This is used with the `fds` mutex.
     */
    public var operationsComplete: Condvar,
    /**
     * This selectors id.
     */
    public var id: Int,
) {
    /**
     * File descriptors to poll.
     */
    public var fds: Mutex<Fds> = fdsCtorArg
        internal set

    /**
     * File descriptors which will be removed before the next poll call.
     *
     * When a file descriptor is deregistered while a poll is running, we need to filter
     * out all removed descriptors after that poll is finished running.
     */
    public var pendingRemoval: Mutex<Vec<RawFd, Global>> = pendingRemovalCtorArg
        internal set

    /**
     * Token associated with Waker that have recently asked to wake.  This will
     * cause a synthetic behaviour where on any wakeup we add all pending tokens
     * to the list of emitted events.
     */
    public var pendingWakeToken: Mutex<Token?> = pendingWakeTokenCtorArg
        internal set

    override fun toString(): String = "SelectorState(fds=$fds, pendingRemoval=$pendingRemoval, pendingWakeToken=$pendingWakeToken, notifyWaker=$notifyWaker, waitingOperations=$waitingOperations, operationsComplete=$operationsComplete, id=$id)"

    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> {
        var timeout1 = timeout
        events.clear()
        var fds = this.fds.lock()
        // Keep track of fds that receive POLLHUP or POLLERR (i.e. won't receive further
        // events) and internally deregister them before they are externally deregister'd.  See
        // IoSourceState below to track how the external deregister call will be handled
        // when this state occurs.
        val closedRawFds = Vec.new()
        while (true) {
            // Complete all current operations.
            while (true) {
                if (this.waitingOperations.load(Ordering.SeqCst) == 0) {
                    break
                }
                fds = this.operationsComplete.wait(fds).unwrap()
            }
            if (this.notifyWaker.woken()) {
                timeout1 = Duration.fromSecs(0uL)
            }
            log(trace, "Polling on {:?}", fds)
            val numEvents = when (val tryResult = poll(((fds).deref().pollFds).asMutSlice(), timeout1)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
            log(trace, "Poll finished: {:?}", fds)
            if (numEvents == 0) {
                return Result.Ok<Unit, Error>(Unit)
            }
            val wakerEvents: Short
            val notified: Any?
            var numFdEvents: Int
            if (this.notifyWaker.fd() != null) {
                wakerEvents = ((fds).deref().pollFds).get(0).value.revents
                notified = wakerEvents != 0.toShort()
                numFdEvents = if (notified) {
                    numEvents - 1
                } else {
                    numEvents
                }
            } else {
                wakerEvents = 0
                notified = this.notifyWaker.woken()
                numFdEvents = numEvents
            }
            val pendingWakeToken = this.pendingWakeToken.lock().deref().take()
            if (notified) {
                this.notifyWaker.ackAndReset()
                if (pendingWakeToken != null) {
                    numFdEvents += 1
                }
            }
            // We now check whether this poll was performed with descriptors which were pending
            // for removal and filter out any matching.
            val pendingRemovalGuard = this.pendingRemoval.lock()
            val pendingRemoval = replace(pendingRemovalGuard.deref().asMut(), Vec.new())
            drop(pendingRemovalGuard)
            // Store the events if there were any.
            if (numFdEvents > 0) {
                val fds1 = fds.deref()
                events.reserve(numFdEvents)
                // Add synthetic events we picked up from calls to wake()
                if (pendingWakeToken != null) {
                    val pendingWakeToken1 = pendingWakeToken
                    events.push(Event(token = pendingWakeToken1, events = wakerEvents))
                }
                for (fdData in (fds1).deref().fdData.valuesMut()) {
                    val tupleStructVal = ((fds1).deref().pollFds).get(fdData.pollFdsIndex)
                    var pollFd by run {
                        fun <V> place(read: () -> V, write: (V) -> Unit): kotlin.properties.ReadWriteProperty<Any?, V> =
                            object : kotlin.properties.ReadWriteProperty<Any?, V> {
                                override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): V = read()
                                override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: V) { write(value) }
                            }
                        place({ tupleStructVal.value }, { tupleStructVal.value = it })
                    }
                    if (pendingRemoval.contains(pollFd.fd)) {
                        // Fd was removed while poll was running
                        continue
                    }
                    if (pollFd.revents != 0.toShort()) {
                        // Store event
                        events.push(Event(token = fdData.token, events = pollFd.revents))
                        if ((pollFd.revents.toInt() and ((POLLHUP.toInt() or POLLERR.toInt()).toShort()).toInt()).toShort() != 0.toShort()) {
                            pendingRemoval.push(pollFd.fd)
                            closedRawFds.push(pollFd.fd)
                        }
                        // Remove the interest which just got triggered the IoSourceState's doIo
                        // wrapper used with this selector will add back the interest using
                        // reregister.
                        pollFd.events = pollFd.events and (pollFd.revents.toInt().inv()).toShort()
                        // Minor optimization to potentially avoid looping n times where n is the
                        // number of input fds (i.e. we might loop between m and n times where m is
                        // the number of fds with revents != 0).
                        if (events.len() == numFdEvents) {
                            break
                        }
                    }
                }
                break
                // No more polling.
            }
            // If we didn't break above it means we got woken up internally (for example for adding an fd), so we poll again.
        }
        drop(fds)
        this.deregisterAll(closedRawFds.asSlice())
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun register(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> = this.registerInternal(fd, token, interests).map({ Unit })

    public open fun registerInternal(fd: RawFd, token: Token, interests: Interest): Result<RegistrationRecord, Error> {
        if (fd == this.notifyWaker.fd()) {
            return Result.Err<RegistrationRecord, Error>(Error.from(ErrorKind.InvalidInput))
        }
        // We must handle the unlikely case that the following order of operations happens:
        //
        // register(1 as RawFd)
        // deregister(1 as RawFd)
        // register(1 as RawFd)
        // <poll happens>
        //
        // Fd's pending removal only get cleared when poll has been run. It is possible that
        // between registering and deregistering and then _again_ registering the file descriptor
        // poll never gets called, thus the fd stays stuck in the pending removal list.
        //
        // To avoid this scenario we remove an fd from pending removals when registering it.
        val pendingRemoval = this.pendingRemoval.lock()
        when (val matchVal = pendingRemoval.deref().iter().indexOfFirst({ pending -> pending == fd }).takeIf { it >= 0 }) {
            null -> {}
            else -> {
                val idx = matchVal
                pendingRemoval.deref().swapRemove(idx)
            }
        }
        drop(pendingRemoval)
        return this.modifyFds(
            closure@{ fds ->
                if (fds.fdData.containsKey(fd)) {
                    return@closure Result.Err<RegistrationRecord, Error>(Error.new(ErrorKind.AlreadyExists, "I/O source already registered this `Registry` (an old file descriptor might have been closed without deregistration)"))
                }
                val pollFdsIndex = fds.pollFds.len()
                val record = RegistrationRecord.new()
                fds.fdData.put(fd, FdData(pollFdsIndex = pollFdsIndex, token = token, sharedRecord = record.clone()))
                fds.pollFds.push(PollFd(Pollfd(fd = fd, events = interestsToPoll(interests), revents = 0), fieldLayout = NativeHandleTypeLayout<Pollfd>()))
                Result.Ok<RegistrationRecord, Error>(record)
            },
        )
    }

    public open fun reregister(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> {
        return this.modifyFds(
            closure1@{ fds ->
                val data = when (val tryResult = (fds.fdData.get(fd)?.let { Result.Ok<FdData, ErrorKind>(it) } ?: Result.Err<FdData, ErrorKind>(ErrorKind.NotFound))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return@closure1 Result.Err<Unit, Error>(tryResult.errValue()) }
                data.token = token
                val pollFdsIndex = data.pollFdsIndex
                fds.pollFds.get(pollFdsIndex).value.events = interestsToPoll(interests)
                Result.Ok<Unit, Error>(Unit)
            },
        )
    }

    public open fun deregister(fd: RawFd): Result<Unit, Error> {
        when (val tryResult = this.deregisterAll(listOf(fd)).mapErr({ ErrorKind.NotFound })) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    /**
     * Perform a modification on `fds`, interrupting the current caller of `wait` if it's running.
     */
    public open fun <T> modifyFds(f: (Fds) -> T): T {
        this.waitingOperations.fetchAdd(1, Ordering.SeqCst)
        // Wake up the current caller of `wait` if there is one.
        val sentNotification = this.notifyWaker.wake().isOk()
        val fds = this.fds.lock()
        // If there was no caller of `wait` our notification was not removed from the pipe.
        if (sentNotification) {
            this.notifyWaker.ackAndReset()
        }
        val res = f((fds.deref()).deref())
        if (this.waitingOperations.fetchSub(1, Ordering.SeqCst) == 1) {
            this.operationsComplete.notifyOne()
        }
        return res
    }

    /**
     * Special optimized version of [Self.deregister] which handles multiple removals
     * at once.  Ok result if all removals were performed, Err if any entries
     * were not found.
     */
    public open fun deregisterAll(targets: List<RawFd>): Result<Unit, Unit> {
        if (targets.isEmpty()) {
            return Result.Ok<Unit, Unit>(Unit)
        }
        val pendingRemoval = this.pendingRemoval.lock()
        pendingRemoval.deref().extend(targets)
        drop(pendingRemoval)
        return this.modifyFds({ fds ->
            var allSuccessful = true
            for (target in targets) {
                run {
                    val matchVal = (fds.fdData.remove(target)?.let { Result.Ok<FdData, Unit>(it) } ?: Result.Err<FdData, Unit>(Unit))
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val data = matchVal.okValue()
                        data.sharedRecord.markUnregistered()
                        fds.pollFds.swapRemove(data.pollFdsIndex)
                        when (val matchVal1 = fds.pollFds.getChecked(data.pollFdsIndex)) {
                            null -> {}
                            else -> {
                                val swappedPollfd = matchVal1
                                fds.fdData.get(swappedPollfd.value.fd)!!.pollFdsIndex = data.pollFdsIndex
                            }
                        }
                    }; is Result.Err<*, *> -> {
                        allSuccessful = false
                    } }
                }
            }
            if (allSuccessful) {
                Result.Ok<Unit, Unit>(Unit)
            } else {
                Result.Err<Unit, Unit>(Unit)
            }
        })
    }

    public open fun wake(token: Token): Result<Unit, Error> {
        this.pendingWakeToken.lock().deref().replace(token)
        return this.notifyWaker.wake()
    }

    public companion object {
        public operator fun invoke(
            fds: Mutex<Fds>,
            pendingRemoval: Mutex<Vec<RawFd, Global>>,
            pendingWakeToken: Mutex<Token?>,
            notifyWaker: WakerInternal,
            waitingOperations: AtomicUsize,
            operationsComplete: Condvar,
            id: Int,
        ): SelectorState = SelectorState(
            fdsCtorArg = fds,
            pendingRemovalCtorArg = pendingRemoval,
            pendingWakeTokenCtorArg = pendingWakeToken,
            notifyWaker = notifyWaker,
            waitingOperations = waitingOperations,
            operationsComplete = operationsComplete,
            id = id,
        )

        public fun new(): Result<SelectorState, Error> {
            val notifyWaker = when (val tryResult = WakerInternal.newUnregistered()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<SelectorState, Error>(tryResult.errValue()) }
            return Result.Ok<SelectorState, Error>(SelectorState(fds = Mutex.new(Fds(pollFds = when (val matchVal = notifyWaker.fd()) {
                null -> {
                    Vec.new<PollFd>(NativeHandleTypeLayout<PollFd>())
                }
                else -> {
                    val fd = matchVal
                    Vec.from(listOf(PollFd(Pollfd(fd = fd, events = POLLIN, revents = 0), fieldLayout = NativeHandleTypeLayout<Pollfd>())), NativeHandleTypeLayout<PollFd>())
                }
            }, fdData = mutableMapOf())), pendingRemoval = Mutex.new(Vec.new<RawFd>(NativeHandleTypeLayout<RawFd>())), pendingWakeToken = Mutex.new(null), notifyWaker = notifyWaker, waitingOperations = AtomicUsize.new(0), operationsComplete = Condvar.new(), id = NEXT_ID.fetchAdd(1, Ordering.Relaxed)))
        }
    }
}

/**
 * The file descriptors to poll in a `Poller`.
 */
public open class Fds internal constructor(
    pollFdsCtorArg: Vec<PollFd, Global>,
    /**
     * The map of each file descriptor to data associated with it. This does not include the file
     * descriptors created by the internal notify waker.
     */
    public var fdData: MutableMap<RawFd, FdData>,
) {
    /**
     * The list of `pollfds` taken by poll.
     *
     * The first file descriptor is always present and is used to notify the poller.
     */
    public var pollFds: Vec<PollFd, Global> = pollFdsCtorArg
        internal set

    public open fun clone(): Fds = Fds(pollFds, fdData)

    override fun toString(): String = "Fds(pollFds=$pollFds, fdData=$fdData)"

    public companion object {
        public operator fun invoke(
            pollFds: Vec<PollFd, Global>,
            fdData: MutableMap<RawFd, FdData>,
        ): Fds = Fds(
            pollFdsCtorArg = pollFds,
            fdData = fdData,
        )
    }
}

/**
 * Transparent wrapper around `libc.pollfd`, used to support `Debug` derives without adding the
 * `extraTraits` feature of `libc`.
 */
public open class PollFd internal constructor(
    public val fieldStorage: MutPtr,
    public val fieldLayout: TypeLayout<Pollfd> = NativeHandleTypeLayout(),
) {
    public var field0: Pollfd
        get() = value
        set(v) {
            value = v
        }

    public var value: Pollfd
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(value: Pollfd, fieldLayout: TypeLayout<Pollfd> = NativeHandleTypeLayout()) : this(allocateNativeCell(value, fieldLayout), fieldLayout)

    public fun pointerLayout(): TypeLayout<PollFd> = TransparentTypeLayout(fieldLayout, { ptr, layout -> PollFd(ptr, layout) }, { it.value })

    public open fun clone(): PollFd = PollFd(value, fieldLayout)

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            DebugStruct(f, "pollfd")
                .field("fd", this.value.fd)
                .field("events", this.value.events)
                .field("revents", this.value.revents)
                .finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        public operator fun invoke(value: Pollfd, fieldLayout: TypeLayout<Pollfd> = NativeHandleTypeLayout()): PollFd = PollFd(value, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<Pollfd> = NativeHandleTypeLayout()): PollFd = PollFd(fieldStorage, fieldLayout)
    }
}

/**
 * Data associated with a file descriptor in a poller.
 */
public open class FdData(
    /**
     * The index into `pollFds` this file descriptor is.
     */
    public var pollFdsIndex: Int,
    /**
     * The key of the `Event` associated with this file descriptor.
     */
    public var token: Token,
    /**
     * Used to communicate with IoSourceState when we need to internally deregister
     * based on a closed fd.
     */
    public var sharedRecord: RegistrationRecord,
) {
    public open fun clone(): FdData = FdData(pollFdsIndex, token, sharedRecord)

    override fun toString(): String = "FdData(pollFdsIndex=$pollFdsIndex, token=$token, sharedRecord=$sharedRecord)"

    public companion object
}

public typealias PollFlagInt = CShort

public val POLLRDHUP: PollFlagInt = POLLRDHUP

public val POLLRDHUP1: PollFlagInt = 0

public val POLLPRI: PollFlagInt = POLLPRI

public val POLLPRI1: PollFlagInt = 0

public val POLLRDBAND: PollFlagInt = POLLRDBAND

public val POLLRDBAND1: PollFlagInt = 0

public val POLLWRBAND: PollFlagInt = POLLWRBAND

public val POLLWRBAND1: PollFlagInt = 0

public val READ_EVENTS: PollFlagInt = (POLLIN.toInt() or POLLRDHUP.toInt()).toShort()

public val WRITE_EVENTS: PollFlagInt = POLLOUT

public val PRIORITY_EVENTS: PollFlagInt = POLLPRI

/**
 * Get the input poll events for the given event.
 */
internal fun interestsToPoll(interest: Interest): PollFlagInt {
    var kind = 0
    if (interest.isReadable()) {
        kind = kind or READ_EVENTS
    }
    if (interest.isWritable()) {
        kind = kind or WRITE_EVENTS
    }
    if (interest.isPriority()) {
        kind = kind or PRIORITY_EVENTS
    }
    return kind
}

/**
 * Helper function to call poll.
 */
internal fun poll(fds: MutableList<PollFd>, timeout: Duration?): Result<Int, Error> {
    return run loopBlock2@{
        while (true) {
            val MAX_SAFE_TIMEOUT: U128 = U128.fromLong(MAX.toLong())
            val timeout1 =
                run { val optRecv3 = timeout?.let({ to ->
                    // `Duration.asMillis` truncates, so round up. This avoids
                    // turning sub-millisecond timeouts into a zero timeout, unless
                    // the caller explicitly requests that by specifying a zero
                    // timeout.
                    val toMs = (to.checkedAdd(Duration.fromNanos(999999uL)) ?: to).asMillis()
                    minOf(MAX_SAFE_TIMEOUT, toMs).toInt()
                }); val optDefault3 = -1; optRecv3 ?: optDefault3 }
            val res1 = run {
                val res = io.github.kotlinmania.libc.fuchsia.poll((fds.asMutPtr()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, ((fds.size as Any?) as NfdsT), timeout1)
                if (res < 0) {
                    Result.Err<Result<Int>, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Result<Int>, Error>(res)
                }
            }
            when {
                res1 is Result.Ok -> {
                    val numEvents = res1.okValue()
                    return@loopBlock2 Result.Ok<Int, Error>(numEvents.toInt())
                }
                // poll returns EAGAIN if we can retry it.
                res1 is Result.Err && res1.errValue().rawOsError() == EAGAIN -> {
                    continue
                }
                res1 is Result.Err -> {
                    val e = res1.errValue()
                    return Result.Err<Int, Error>(e)
                }
                else -> error("unreachable")
            }
        }
        error("unreachable")
    }
}

public open class Event(
    public var token: Token,
    public var events: PollFlagInt,
) {
    public open fun clone(): Event = Event(token, events)

    override fun toString(): String = "Event(token=$token, events=$events)"

    public companion object
}

public typealias Events = Vec<Event, Global>

public fun token(event: Event): Token = event.token

public fun isReadable(event: Event): Boolean = ((event.events.toInt() and POLLIN.toInt()).toShort()) != 0.toShort() || ((event.events.toInt() and POLLPRI.toInt()).toShort()) != 0.toShort()

public fun isWritable(event: Event): Boolean = ((event.events.toInt() and POLLOUT.toInt()).toShort()) != 0.toShort()

public fun isError(event: Event): Boolean = ((event.events.toInt() and POLLERR.toInt()).toShort()) != 0.toShort()

public fun isReadClosed(event: Event): Boolean {
    // Both halves of the socket have closed
    return ((event.events.toInt() and POLLHUP.toInt()).toShort()) != 0.toShort() || ((event.events.toInt() and POLLRDHUP.toInt()).toShort()) != 0.toShort()
}

public fun isWriteClosed(event: Event): Boolean {
    // Both halves of the socket have closed
    return ((event.events.toInt() and POLLHUP.toInt()).toShort()) != 0.toShort() || (((event.events.toInt() and POLLOUT.toInt()).toShort()) != 0.toShort() && ((event.events.toInt() and POLLERR.toInt()).toShort()) != 0.toShort()) || (event.events == POLLERR)
}

public fun isPriority(event: Event): Boolean = ((event.events.toInt() and POLLPRI.toInt()).toShort()) != 0.toShort()

public fun isAio(arg0: Event): Boolean {
    // Not supported in the kernel, only in libc.
    return false
}

public fun isLio(arg0: Event): Boolean {
    // Not supported.
    return false
}

public fun debugDetails(f: StringBuilder, event: Event): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
    fun checkEvents(got: PollFlagInt, want: PollFlagInt): Boolean = ((got.toInt() and want.toInt()).toShort()) != 0.toShort()
    debugDetail(EventsDetails(PollFlagInt), ::checkEvents, POLLIN, io.github.kotlinmania.mio.sys.unix.selector.poll.POLLPRI, POLLOUT, POLLRDNORM, io.github.kotlinmania.mio.sys.unix.selector.poll.POLLRDBAND, POLLWRNORM, io.github.kotlinmania.mio.sys.unix.selector.poll.POLLWRBAND, POLLERR, POLLHUP)
    return run {
        DebugStruct(f, "poll_event")
            .field("token", event.token)
            .field("events", EventsDetails(event.events))
            .finish()
        Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
    }
}

public open class Waker(
    public var selector: Selector,
    public var token: Token,
) {
    override fun toString(): String = "Waker(selector=$selector, token=$token)"

    public open fun wake(): Result<Unit, Error> = this.selector.wake(this.token)

    public companion object {
        public fun new(selector: Selector, token: Token): Result<Waker, Error> {
            return Result.Ok<Waker, Error>(Waker(selector = when (val tryResult = selector.tryClone()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Waker, Error>(tryResult.errValue()) }, token = token))
        }
    }
}
