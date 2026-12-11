// port-lint: source sys/windows/selector.rs
package io.github.kotlinmania.mio.sys.windows.selector

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.sys.windows.InternalState
import io.github.kotlinmania.mio.sys.windows.afd.Afd
import io.github.kotlinmania.mio.sys.windows.afd.AfdPollInfo
import io.github.kotlinmania.mio.sys.windows.afd.KNOWN_EVENTS
import io.github.kotlinmania.mio.sys.windows.afd.POLL_ABORT
import io.github.kotlinmania.mio.sys.windows.afd.POLL_CONNECT_FAIL
import io.github.kotlinmania.mio.sys.windows.afd.POLL_LOCAL_CLOSE
import io.github.kotlinmania.mio.sys.windows.event.ERROR_FLAGS
import io.github.kotlinmania.mio.sys.windows.event.Event
import io.github.kotlinmania.mio.sys.windows.event.Events
import io.github.kotlinmania.mio.sys.windows.event.READABLE_FLAGS
import io.github.kotlinmania.mio.sys.windows.event.READ_CLOSED_FLAGS
import io.github.kotlinmania.mio.sys.windows.event.WRITABLE_FLAGS
import io.github.kotlinmania.mio.sys.windows.event.WRITE_CLOSED_FLAGS
import io.github.kotlinmania.mio.sys.windows.iocp.CompletionPort
import io.github.kotlinmania.mio.sys.windows.iocp.CompletionStatus
import io.github.kotlinmania.mio.sys.windows.iostatusblock.IoStatusBlock
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.collections.vecdeque.VecDeque
import io.github.kotlinmania.rustlang.alloc.rcs.arc.fromRaw
import io.github.kotlinmania.rustlang.alloc.rcs.arc.intoRaw
import io.github.kotlinmania.rustlang.alloc.rcs.arc.pin
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.marker.PhantomPinned
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.swap
import io.github.kotlinmania.rustlang.core.ptr.nonnull.NonNull
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.core.sync.atomic.swap
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.windows.io.RawSocket
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.windowssys.win32.networking.winsock.WSAGetLastError
import io.github.kotlinmania.windowssys.win32.networking.winsock.WSAIoctl
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_INVALID_HANDLE
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_IO_PENDING
import io.github.kotlinmania.windowssys.windows.win32.foundation.Handle
import io.github.kotlinmania.windowssys.windows.win32.foundation.STATUS_CANCELLED
import io.github.kotlinmania.windowssys.windows.win32.foundation.WAIT_TIMEOUT
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SIO_BASE_HANDLE
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SIO_BSP_HANDLE
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SIO_BSP_HANDLE_POLL
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SIO_BSP_HANDLE_SELECT
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCKET_ERROR
import io.github.kotlinmania.windowssys.windows.win32.system.io.Overlapped

public fun interface FnCallback {
    public operator fun invoke(arg0: OverlappedEntry, arg1: Vec<Event, Global>?)
}

public open class AfdGroup internal constructor(
    public var cp: CompletionPort,
    afdGroupCtorArg: Mutex<Vec<Afd, Global>>,
) {
    public var afdGroup: Mutex<Vec<Afd, Global>> = afdGroupCtorArg
        internal set

    override fun toString(): String = "AfdGroup(cp=$cp, afdGroup=$afdGroup)"

    public open fun releaseUnusedAfd() {
        val afdGroup = this.afdGroup.lock()
        afdGroup.deref().retain({ g -> Arc.strongCount(g) > 1 })
    }

    public open fun acquire(): Result<Afd, Error> {
        val afdGroup = this.afdGroup.lock()
        if (afdGroup.deref().isEmpty()) {
            when (val tryResult = this.allocAfdGroup(afdGroup.deref())) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Afd, Error>(tryResult.errValue())
            }
        } else {
            // + 1 reference in Vec
            if (Arc.strongCount(afdGroup.deref().last()!!) > POLL_GROUP_MAX_GROUP_SIZE) {
                when (val tryResult = this.allocAfdGroup(afdGroup.deref())) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<Afd, Error>(tryResult.errValue())
                }
            }
        }
        return when (val matchVal = afdGroup.deref().last()) {
            null -> error("Cannot acquire afd, ${this}, afd_group: $afdGroup")
            else -> {
                val arc = matchVal
                Result.Ok<Afd, Error>(arc.clone())
            }
        }
    }

    public open fun allocAfdGroup(afdGroup: Vec<Afd, Global>): Result<Unit, Error> {
        val afd = when (val tryResult = Afd.new(this.cp)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
        val arc = afd
        afdGroup.push(arc)
        return Result.Ok<Unit, Error>(Unit)
    }

    public companion object {
        public operator fun invoke(
            cp: CompletionPort,
            afdGroup: Mutex<Vec<Afd, Global>>,
        ): AfdGroup = AfdGroup(
            cp = cp,
            afdGroupCtorArg = afdGroup,
        )

        public fun new(cp: CompletionPort): AfdGroup = AfdGroup(afdGroup = Mutex.new(Vec.new<Afd>(NativeHandleTypeLayout<Afd>())), cp = cp)
    }
}

public val POLL_GROUP_MAX_GROUP_SIZE: Int = 32

public sealed class SockPollStatus {
    public data object Idle : SockPollStatus()
    public data object Pending : SockPollStatus()
    public data object Cancelled : SockPollStatus()

    private fun kmDiscriminant(): Int =
        when (this) {
            Idle -> 0
            Pending -> 1
            Cancelled -> 2
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

public open class SockState(
    public var iosb: IoStatusBlock,
    public var pollInfo: AfdPollInfo,
    public var afd: Afd,
    public var baseSocket: RawSocket,
    public var userEvts: UInt,
    public var pendingEvts: UInt,
    public var userData: ULong,
    public var pollStatus: SockPollStatus,
    public var deletePending: Boolean,
    // last raw os error
    public var error: Int?,
    public var pinned: PhantomPinned,
) : AutoCloseable {
    override fun toString(): String = "SockState(iosb=$iosb, pollInfo=$pollInfo, afd=$afd, baseSocket=$baseSocket, userEvts=$userEvts, pendingEvts=$pendingEvts, userData=$userData, pollStatus=$pollStatus, deletePending=$deletePending, error=$error, pinned=$pinned)"

    override fun close() {
        this.drop()
    }

    public open fun update(selfArc: Pin<Mutex<SockState>>): Result<Unit, Error> {
        check(!this.deletePending)
        // make sure to reset previous error before a new update
        this.error = null
        if (this.pollStatus == SockPollStatus.Pending) {
            if ((this.userEvts and KNOWN_EVENTS and this.pendingEvts.inv()) == 0u) {
                // All the events the user is interested in are already being monitored by
                // the pending poll operation. It might spuriously complete because of an
                // event that we're no longer interested in; when that happens we'll submit
                // a new poll operation with the updated event mask.
            } else {
                // A poll operation is already pending, but it's not monitoring for all the
                // events that the user is interested in. Therefore, cancel the pending
                // poll operation; when we receive it's completion package, a new poll
                // operation will be submitted with the correct event mask.
                when (val matchVal = this.cancel()) {
                    is Result.Err -> {
                        val e = matchVal.errValue()
                        this.error = e.rawOsError()
                        return Result.Err<Unit, Error>(e)
                    }
                    else -> {}
                }
                return Result.Ok<Unit, Error>(Unit)
            }
        } else if (this.pollStatus == SockPollStatus.Cancelled) {
            // The poll operation has already been cancelled, we're still waiting for
            // it to return. For now, there's nothing that needs to be done.
        } else if (this.pollStatus == SockPollStatus.Idle) {
            // No poll operation is pending; start one.
            this.pollInfo.exclusive = 0u
            this.pollInfo.numberOfHandles = 1u
            this.pollInfo.timeout = Long.MAX_VALUE
            this.pollInfo.handles[0].handle = ((this.baseSocket as Any?) as Handle)
            this.pollInfo.handles[0].status = 0
            this.pollInfo.handles[0].events = this.userEvts or POLL_LOCAL_CLOSE
            // Increase the ref count as the memory will be used by the kernel.
            val overlappedPtr = intoOverlapped(selfArc.clone())
            val result = this.afd.poll(this.pollInfo, NonNull.from(this.iosb).asPtr(), overlappedPtr)
            if (result is Result.Err) {
                val e1 = result.errValue()
                val code = e1.rawOsError().unwrap()
                if (code == ERROR_IO_PENDING.toInt()) {
                    // Overlapped poll operation in progress; this is expected.
                } else {
                    // Since the operation failed it means the kernel won't be
                    // using the memory any more.
                    drop(fromOverlapped(MutPtr(overlappedPtr.rawAddress, overlappedPtr.rawMeta)))
                    if (code == ERROR_INVALID_HANDLE.toInt()) {
                        // Socket closed; it'll be dropped.
                        this.markDelete()
                        return Result.Ok<Unit, Error>(Unit)
                    } else {
                        this.error = e1.rawOsError()
                        return Result.Err<Unit, Error>(e1)
                    }
                }
            }
            this.pollStatus = SockPollStatus.Pending
            this.pendingEvts = this.userEvts
        } else {
            error("Invalid poll status during update, ${this}")
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun cancel(): Result<Unit, Error> {
        when (this.pollStatus) {
            SockPollStatus.Pending -> {}
            else -> error("Invalid poll status during cancel, ${this}")
        }
        run {
            when (val tryResult = this.afd.cancel(NonNull.from(this.iosb).asPtr())) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
            }
        }
        this.pollStatus = SockPollStatus.Cancelled
        this.pendingEvts = 0u
        return Result.Ok<Unit, Error>(Unit)
    }

    // This is the function called from the overlapped using as Arc<Mutex<SockState>>. Watch out for reference counting.
    public open fun feedEvent(): Event? {
        this.pollStatus = SockPollStatus.Idle
        this.pendingEvts = 0u
        var afdEvents = 0u
        // We use the status info in IO_STATUS_BLOCK to determine the socket poll status. It is unchecked to use a pointer of IO_STATUS_BLOCK.
        if (this.deletePending) {
            return null
        } else if (this.iosb.anonymous.status == STATUS_CANCELLED) {
            // The poll request was cancelled by CancelIoEx.
        } else if (this.iosb.anonymous.status < 0) {
            // The overlapped request itself failed in an unexpected way.
            afdEvents = POLL_CONNECT_FAIL
        } else if (this.pollInfo.numberOfHandles < 1u) {
            // This poll operation succeeded but didn't report any socket events.
        } else if (this.pollInfo.handles[0].events and POLL_LOCAL_CLOSE != 0u) {
            // The poll operation reported that the socket was closed.
            this.markDelete()
            return null
        } else {
            afdEvents = this.pollInfo.handles[0].events
        }
        afdEvents = afdEvents and this.userEvts
        if (afdEvents == 0u) {
            return null
        }
        // In mio, we have to simulate Edge-triggered behavior to match API usage.
        // The strategy here is to intercept all read/write from user that could cause WouldBlock usage,
        // then reregister the socket to reset the interests.
        this.userEvts = this.userEvts and afdEvents.inv()
        return Event(data = this.userData, flags = afdEvents)
    }

    public open fun isPendingDeletion(): Boolean = this.deletePending

    public open fun markDelete() {
        if (!this.deletePending) {
            if (this.pollStatus == SockPollStatus.Pending) {
                drop(this.cancel())
            }
            this.deletePending = true
        }
    }

    public open fun hasError(): Boolean = this.error != null

    /**
     * True if need to be added on update queue, false otherwise.
     */
    public open fun setEvent(ev: Event): Boolean {
        // afd.PollConnectFail and afd.PollAbort are always reported, even when not requested by the caller.
        val events = ev.flags or POLL_CONNECT_FAIL or POLL_ABORT
        this.userEvts = events
        this.userData = ev.data
        return (events and this.pendingEvts.inv()) != 0u
    }

    public open fun drop() {
        this.markDelete()
    }

    public companion object {
        public fun new(rawSocket: RawSocket, afd: Afd): Result<SockState, Error> {
            return Result.Ok<SockState, Error>(SockState(iosb = IoStatusBlock.zeroed(), pollInfo = AfdPollInfo.zeroed(), afd = afd, baseSocket = when (val tryResult = getBaseSocket(rawSocket)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<SockState, Error>(tryResult.errValue()) }, userEvts = 0u, pendingEvts = 0u, userData = 0uL, pollStatus = SockPollStatus.Idle, deletePending = false, error = null, pinned = PhantomPinned))
        }
    }
}

/**
 * Converts the pointer to a `SockState` into a raw pointer.
 * To revert see `fromOverlapped`.
 */
internal fun intoOverlapped(sockState: Pin<Mutex<SockState>>): MutPtr {
    val overlappedPtr: ConstPtr = Arc.intoRaw(Pin.intoInnerUnchecked(sockState))
    return MutPtr(overlappedPtr.rawAddress, overlappedPtr.rawMeta)
}

/**
 * Convert a raw overlapped pointer into a reference to `SockState`.
 * Reverts `intoOverlapped`.
 */
internal fun fromOverlapped(ptr: MutPtr): Pin<Mutex<SockState>> {
    val sockPtr: ConstPtr = ConstPtr(ptr.rawAddress, ptr.rawMeta)
    return Pin.newUnchecked(Arc.fromRaw(sockPtr))
}

/**
 * Each Selector has a globally unique(ish) ID associated with it. This ID
 * gets tracked by `TcpStream`, `TcpListener`, etc... when they are first
 * registered with the `Selector`. If a type that is previously associated with
 * a `Selector` attempts to register itself with a different `Selector`, the
 * operation will return with an error. This matches windows behavior.
 */
public val NEXT_ID: AtomicUsize = AtomicUsize.new(0)

/**
 * Windows implementation of `sys.Selector`
 *
 * Edge-triggered event notification is simulated by resetting internal event flag of each socket state `SockState`
 * and setting all events back by intercepting all requests that could cause `io.ErrorKind.WouldBlock` happening.
 *
 * This selector is currently only support socket due to `Afd` driver is winsock2 specific.
 */
public open class Selector(
    internal var id: Int,
    public var inner: SelectorInner,
) {
    override fun toString(): String = "Selector(id=$id, inner=$inner)"

    public open fun tryClone(): Result<Selector, Error> = Result.Ok<Selector, Error>(Selector(id = this.id, inner = this.inner))

    /**
     * # Safety
     *
     * This requires a mutable reference to self because only a single thread
     * can poll IOCP at a time.
     */
    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> = this.inner.select(events, timeout)

    public open fun clonePort(): CompletionPort = this.inner.cp.clone()

    public open fun register(socket: RawSocket, token: Token, interests: Interest): Result<InternalState, Error> = SelectorInner.register(this.inner, socket, token, interests)

    public open fun reregister(state: Pin<Mutex<SockState>>, token: Token, interests: Interest): Result<Unit, Error> = this.inner.reregister(state, token, interests)

    public open fun id(): Int = this.id

    public companion object {
        public fun new(): Result<Selector, Error> =
            SelectorInner.new().map({ inner ->
                val id = NEXT_ID.fetchAdd(1, Ordering.Relaxed) + 1
                Selector(id = id, inner = inner)
            })
    }
}

public open class SelectorInner internal constructor(
    public var cp: CompletionPort,
    updateQueueCtorArg: Mutex<VecDeque<Pin<Mutex<SockState>>, Global>>,
    public var afdGroup: AfdGroup,
    public var isPolling: AtomicBool,
) : AutoCloseable {
    public var updateQueue: Mutex<VecDeque<Pin<Mutex<SockState>>, Global>> = updateQueueCtorArg
        internal set

    override fun toString(): String = "SelectorInner(cp=$cp, updateQueue=$updateQueue, afdGroup=$afdGroup, isPolling=$isPolling)"

    override fun close() {
        this.drop()
    }

    // We have ensured thread safety by introducing lock manually.

    /**
     * # Safety
     *
     * May only be calling via `Selector.select`.
     */
    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> {
        events.clear()
        return if (timeout == null) {
            run loopBlock0@{
                while (true) {
                    val len = when (val tryResult = this.select2(events.statuses, events.events, null)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
                    if (len == 0) {
                        continue
                    }
                    return@loopBlock0 Result.Ok<Unit, Error>(Unit)
                }
                error("unreachable")
            }
        } else {
            when (val tryResult = this.select2(events.statuses, events.events, timeout)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
            }
            Result.Ok<Unit, Error>(Unit)
        }
    }

    public open fun select2(statuses: MutableList<CompletionStatus>, events: Vec<Event, Global>, timeout: Duration?): Result<Int, Error> {
        check(!this.isPolling.swap(true, Ordering.AcqRel))
        when (val tryResult = this.updateSocketsEvents()) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Int, Error>(tryResult.errValue())
        }
        val result = this.cp.getMany(statuses, timeout)
        this.isPolling.store(false, Ordering.Relaxed)
        return when {
            result is Result.Ok -> {
                val iocpEvents = result.okValue()
                Result.Ok<Int, Error>(this.feedEvents(events, iocpEvents))
            }
            result is Result.Err && result.errValue().rawOsError() == WAIT_TIMEOUT.toInt() -> Result.Ok<Int, Error>(0)
            result is Result.Err -> {
                val e = result.errValue()
                Result.Err<Int, Error>(e)
            }
            else -> error("unreachable")
        }
    }

    public open fun updateSocketsEvents(): Result<Unit, Error> {
        val updateQueue = this.updateQueue.lock()
        for (sock in updateQueue.deref().iterMut()) {
            val sockInternal = sock.lock().unwrap()
            if (!sockInternal.isPendingDeletion()) {
                when (val tryResult = sockInternal.update(sock)) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
                }
            }
        }
        // remove all sock which do not have error, they have afd op pending
        updateQueue.deref().retain({ sock1 -> sock1.lock().unwrap().hasError() })
        this.afdGroup.releaseUnusedAfd()
        return Result.Ok<Unit, Error>(Unit)
    }

    // It returns processed count of iocpEvents rather than the events itself.
    public open fun feedEvents(events: Vec<Event, Global>, iocpEvents: List<CompletionStatus>): Int {
        var n = 0
        val updateQueue = this.updateQueue.lock()
        for (iocpEvent in ArrayDeque(iocpEvents)) {
            if (iocpEvent.overlapped().isNull()) {
                events.push(Event.fromCompletionStatus(iocpEvent))
                n += 1
                continue
            } else if (iocpEvent.token() % 2 == 1) {
                // Handle is a named pipe. This could be extended to be any non-AFD event.
                val callback = rustDerefPtr<io.github.kotlinmania.mio.sys.windows.overlapped.Overlapped>(((iocpEvent.overlapped()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })).callback
                val len = events.len()
                callback(iocpEvent.entry(), events)
                n += events.len() - len
                continue
            }
            val sockState = fromOverlapped(iocpEvent.overlapped())
            val sockGuard = sockState.lock().unwrap()
            when (val matchVal = sockGuard.feedEvent()) {
                null -> {}
                else -> {
                    val e = matchVal
                    events.push(e)
                    n += 1
                }
            }
            if (!sockGuard.isPendingDeletion()) {
                updateQueue.addLast(sockState.clone())
            }
        }
        this.afdGroup.releaseUnusedAfd()
        return n
    }

    // Directly accessed in `IoSourceState.doIo`.
    public open fun reregister(state: Pin<Mutex<SockState>>, token: Token, interests: Interest): Result<Unit, Error> {
        run {
            val event = Event(flags = interestsToAfdFlags(interests), data = token.value.toULong())
            state.lock().unwrap().setEvent(event)
        }
        // Note: a sock which hasError true should not be re-added to
        // the update queue because it's already there.
        this.queueState(state)
        return this.updateSocketsEventsIfPolling()
    }

    /**
     * This function is called by register() and reregister() to start an
     * IOCTL_AFD_POLL operation corresponding to the registered events, but
     * only if necessary.
     *
     * Since it is not possible to modify or synchronously cancel an AFD_POLL
     * operation, and there can be only one active AFD_POLL operation per
     * (socket, completion port) pair at any time, it is expensive to change
     * a socket's event registration after it has been submitted to the kernel.
     *
     * Therefore, if no other threads are polling when interest in a socket
     * event is (re)registered, the socket is added to the update queue', but
     * the actual syscall to start the IOCTL_AFD_POLL operation is deferred
     * until just before the GetQueuedCompletionStatusEx() syscall is made.
     *
     * However, when another thread is already blocked on
     * GetQueuedCompletionStatusEx() we tell the kernel about the registered
     * socket event(s) immediately.
     */
    public open fun updateSocketsEventsIfPolling(): Result<Unit, Error> =
        if (this.isPolling.load(Ordering.Acquire)) {
            this.updateSocketsEvents()
        } else {
            Result.Ok<Unit, Error>(Unit)
        }

    public open fun queueState(sockState: Pin<Mutex<SockState>>) {
        val updateQueue = this.updateQueue.lock()
        updateQueue.addLast(sockState)
    }

    public open fun allocSockForRawsocket(rawSocket: RawSocket): Result<Pin<Mutex<SockState>>, Error> {
        val afd = when (val tryResult = this.afdGroup.acquire()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pin<Mutex<SockState>>, Error>(tryResult.errValue()) }
        return Result.Ok<Pin<Mutex<SockState>>, Error>(Arc.pin(Mutex.new(when (val tryResult = SockState.new(rawSocket, afd)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pin<Mutex<SockState>>, Error>(tryResult.errValue()) })))
    }

    public open fun drop() {
        while (true) {
            val eventsNum: Int
            val statuses: List<CompletionStatus> = run { val repeatElem1 = CompletionStatus.zero(); List(1024) { repeatElem1 } }
            val result = this.cp.getMany(statuses, Duration.fromMillis(0uL))
            when (result) { is Result.Ok<*, *> -> {
                val iocpEvents = result.okValue()
                eventsNum = ArrayDeque(iocpEvents).size
                for (iocpEvent in ArrayDeque(iocpEvents)) {
                    if (iocpEvent.overlapped().isNull()) {
                        // Custom event
                    } else if (iocpEvent.token() % 2 == 1) {
                        // Named pipe, dispatch the event so it can release resources
                        val callback = rustDerefPtr<io.github.kotlinmania.mio.sys.windows.overlapped.Overlapped>(((iocpEvent.overlapped()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })).callback
                        callback(iocpEvent.entry(), null)
                    } else {
                        // drain sock state to release memory of Arc reference
                        fromOverlapped(iocpEvent.overlapped())
                    }
                }
            }; is Result.Err<*, *> -> {
                break
            } }
            if (eventsNum == 0) {
                // continue looping until all completion statuses have been drained
                break
            }
        }
        this.afdGroup.releaseUnusedAfd()
    }

    public companion object {
        public operator fun invoke(
            cp: CompletionPort,
            updateQueue: Mutex<VecDeque<Pin<Mutex<SockState>>, Global>>,
            afdGroup: AfdGroup,
            isPolling: AtomicBool,
        ): SelectorInner = SelectorInner(
            cp = cp,
            updateQueueCtorArg = updateQueue,
            afdGroup = afdGroup,
            isPolling = isPolling,
        )

        public fun new(): Result<SelectorInner, Error> =
            CompletionPort.new(0u).map({ cp ->
                val cp1 = cp
                val cpAfd = cp1
                SelectorInner(cp = cp1, updateQueue = Mutex.new(VecDeque.new<Pin<Mutex<SockState>>>(NativeHandleTypeLayout<Pin<Mutex<SockState>>>())), afdGroup = AfdGroup.new(cpAfd), isPolling = AtomicBool.new(false))
            })

        public fun register(thisRef: SelectorInner, socket: RawSocket, token: Token, interests: Interest): Result<InternalState, Error> {
            val flags = interestsToAfdFlags(interests)
            val sock1 = run {
                val sock = when (val tryResult = thisRef.allocSockForRawsocket(socket)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<InternalState, Error>(tryResult.errValue()) }
                val event = Event(flags = flags, data = token.value.toULong())
                sock.lock().unwrap().setEvent(event)
                sock
            }
            val state = InternalState(selector = thisRef.clone(), token = token, interests = interests, sockState = sock1.clone())
            thisRef.queueState(sock1)
            when (val tryResult = thisRef.updateSocketsEventsIfPolling()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<InternalState, Error>(tryResult.errValue()) }
            return Result.Ok<InternalState, Error>(state)
        }
    }
}

internal fun tryGetBaseSocket(rawSocket: RawSocket, ioctl: UInt): Result<RawSocket, Int> {
    return withStackFrame { stackFrame ->
        val localStorageL628C8 = stackFrame.alloc(NativeHandleTypeLayout<RawSocket>(), 0)
        val localStorageL629C8 = stackFrame.alloc(PrimitiveLayouts.U32, 0u)
        return if (WSAIoctl(rawSocket.toInt(), ioctl, MutPtr(0L), 0, (MutPtr(localStorageL628C8.rawAddress)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<RawSocket>(typeLayoutT = NativeHandleTypeLayout<RawSocket>()).toUInt(), localStorageL629C8, MutPtr(0L), null) != SOCKET_ERROR) {
            Result.Ok<RawSocket, Int>(localStorageL628C8.read())
        } else {
            Result.Err<RawSocket, Int>(WSAGetLastError())
        }
    }
}

internal fun getBaseSocket(rawSocket: RawSocket): Result<RawSocket, Error> {
    val res = tryGetBaseSocket(rawSocket, SIO_BASE_HANDLE)
    if (res is Result.Ok) {
        val baseSocket = res.okValue()
        return Result.Ok<RawSocket, Error>(baseSocket)
    }
    // The `SIO_BASE_HANDLE` should not be intercepted by LSPs, therefore
    // it should not fail as long as `rawSocket` is a valid socket. See
    // https://docs.microsoft.com/en-us/windows/win32/winsock/winsock-ioctls.
    // However, at least one known LSP deliberately breaks it, so we try
    // some alternative IOCTLs, starting with the most appropriate one.
    for (ioctl in listOf(SIO_BSP_HANDLE_SELECT, SIO_BSP_HANDLE_POLL, SIO_BSP_HANDLE)) {
        when (val matchVal = tryGetBaseSocket(rawSocket, ioctl)) {
            is Result.Ok -> {
                val baseSocket1 = matchVal.okValue()
                // Since we know now that we're dealing with an LSP (otherwise
                // SIO_BASE_HANDLE wouldn't have failed), only return any result
                // when it is different from the original `rawSocket`.
                if (baseSocket1 != rawSocket) {
                    return Result.Ok<RawSocket, Error>(baseSocket1)
                }
            }
            else -> {}
        }
    }
    // If the alternative IOCTLs also failed, return the original error.
    val osError = res.unwrapErr()
    val err = Error.fromRawOsError(osError)
    return Result.Err<RawSocket, Error>(err)
}

internal fun interestsToAfdFlags(interests: Interest): UInt {
    var flags = 0u
    if (interests.isReadable()) {
        flags = flags or (READABLE_FLAGS or READ_CLOSED_FLAGS or ERROR_FLAGS)
    }
    if (interests.isWritable()) {
        flags = flags or (WRITABLE_FLAGS or WRITE_CLOSED_FLAGS or ERROR_FLAGS)
    }
    return flags
}
