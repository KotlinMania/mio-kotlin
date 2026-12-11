// port-lint: source sys/unix/selector/kqueue.rs
package io.github.kotlinmania.mio.sys.unix.selector.kqueue

import io.github.kotlinmania.libc.clong.From
import io.github.kotlinmania.libc.fuchsia.EINTR
import io.github.kotlinmania.libc.fuchsia.ENOENT
import io.github.kotlinmania.libc.fuchsia.EPIPE
import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.Timespec
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.timet.MAX
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_AIO
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_FS
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_MACHPORT
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_SIGNAL
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_TIMER
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_USER
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_VM
import io.github.kotlinmania.libc.unix.bsd.apple.EVFILT_VNODE
import io.github.kotlinmania.libc.unix.bsd.apple.EV_DISABLE
import io.github.kotlinmania.libc.unix.bsd.apple.EV_DISPATCH
import io.github.kotlinmania.libc.unix.bsd.apple.EV_ENABLE
import io.github.kotlinmania.libc.unix.bsd.apple.EV_FLAG0
import io.github.kotlinmania.libc.unix.bsd.apple.EV_FLAG1
import io.github.kotlinmania.libc.unix.bsd.apple.EV_OOBAND
import io.github.kotlinmania.libc.unix.bsd.apple.EV_POLL
import io.github.kotlinmania.libc.unix.bsd.apple.EV_RECEIPT
import io.github.kotlinmania.libc.unix.bsd.apple.EV_SYSFLAGS
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_ABSOLUTE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_ATTRIB
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_BACKGROUND
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_CHILD
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_CRITICAL
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_DELETE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXEC
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXITSTATUS
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXIT_CSERROR
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXIT_DECRYPTFAIL
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXIT_DETAIL
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXIT_DETAIL_MASK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXIT_MEMORY
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_EXTEND
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FFAND
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FFCOPY
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FFCTRLMASK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FFLAGSMASK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FFNOP
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FFOR
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_FORK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_LEEWAY
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_LINK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_LOWAT
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_NONE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_NSECONDS
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_PDATAMASK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_RENAME
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_REVOKE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_SECONDS
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_SIGNAL
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_TRACK
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_TRACKERR
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_TRIGGER
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_USECONDS
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_VM_ERROR
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_VM_PRESSURE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_VM_PRESSURE_SUDDEN_TERMINATE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_VM_PRESSURE_TERMINATE
import io.github.kotlinmania.libc.unix.bsd.apple.NOTE_WRITE
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.dragonfly.EVFILT_EXCEPT
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.dragonfly.EV_NODATA
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.dragonfly.NOTE_OOB
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.freebsd.EVFILT_EMPTY
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.freebsd.EVFILT_LIO
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.freebsd.EVFILT_PROCDESC
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.freebsd.EVFILT_SENDFILE
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.freebsd.EV_DROP
import io.github.kotlinmania.libc.unix.bsd.freebsdlike.freebsd.NOTE_MSECONDS
import io.github.kotlinmania.libc.unix.bsd.kqueue
import io.github.kotlinmania.libc.unix.bsd.netbsdlike.openbsd.NOTE_EOF
import io.github.kotlinmania.libc.unix.bsd.netbsdlike.openbsd.NOTE_TRUNCATE
import io.github.kotlinmania.libc.unix.haiku.EVFILT_PROC
import io.github.kotlinmania.libc.unix.haiku.EVFILT_READ
import io.github.kotlinmania.libc.unix.haiku.EVFILT_WRITE
import io.github.kotlinmania.libc.unix.haiku.EV_ADD
import io.github.kotlinmania.libc.unix.haiku.EV_CLEAR
import io.github.kotlinmania.libc.unix.haiku.EV_DELETE
import io.github.kotlinmania.libc.unix.haiku.EV_EOF
import io.github.kotlinmania.libc.unix.haiku.EV_ERROR
import io.github.kotlinmania.libc.unix.haiku.EV_ONESHOT
import io.github.kotlinmania.libc.unix.haiku.Kevent
import io.github.kotlinmania.libc.unix.haiku.NOTE_EXIT
import io.github.kotlinmania.libc.unix.haiku.kevent
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.sys.unix.selector.kqueue.statelessiosource.IoSourceState
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.linearMutSliceView
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.zeroed
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.MutRef
import io.github.kotlinmania.rustlang.core.ptr.constptr.cast
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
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

// Type of the `nchanges` and `nevents` parameters in the `kevent` function.
public typealias Count = CInt

public typealias Filter = Short

public typealias Flags = UShort

// Type of the `udata` field in the `kevent` structure.
public typealias UData = MutPtr

public open class Selector(
    internal var id: Int,
    public var kq: OwnedFd,
) : AsFd,
    AsRawFd {
    override fun toString(): String = "Selector(id=$id, kq=$kq)"

    public open fun tryClone(): Result<Selector, Error> = this.kq.tryClone().map({ kq -> Selector(id = this.id, kq = kq) })

    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> {
        val timeout1 = timeout?.let({ to -> Timespec(tvSec = minOf(to.asSecs(), MAX.toULong()).toLong(), tvNsec = From(to.subsecNanos().toInt())) })
        val timeout2 = run { val optRecv0 = timeout1?.let({ s -> constPtrFromRustCast(s) }); val optDefault0 = MutPtr(0L); optRecv0 ?: optDefault0 }
        events.clear()
        return run {
            val res = kevent(this.kq.asRawFd(), ConstPtr(0L), 0, events.asMutPtr().cast(), events.capacity(), timeout2)
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }.map({ nEvents ->
            // This is safe because `kevent` ensures that `nEvents` are
            // assigned.
            events.deref().setLen(nEvents.toInt())
        })
    }

    public open fun register(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> {
        val flags = EV_CLEAR or EV_RECEIPT or EV_ADD
        // At most we need two changes, but maybe we only need 1.
        val changes: MutableList<MaybeUninit<Kevent>> = mutableListOf(MaybeUninit.uninit(NativeHandleTypeLayout<Kevent>()), MaybeUninit.uninit(NativeHandleTypeLayout<Kevent>()))
        var nChanges = 0
        if (interests.isWritable()) {
            val kevent = MaybeUninit.zeroed(NativeHandleTypeLayout<Result<Unit, Error>>()).assumeInit().copy(ident = fd.toULong(), filter = EVFILT_WRITE.toShort(), flags = flags, udata = MutPtr(token.value.toLong()))
            changes[nChanges] = MaybeUninit.new(kevent, NativeHandleTypeLayout<Kevent>())
            nChanges += 1
        }
        if (interests.isReadable()) {
            val kevent1 = MaybeUninit.zeroed(NativeHandleTypeLayout<Result<Unit, Error>>()).assumeInit().copy(ident = fd.toULong(), filter = EVFILT_READ.toShort(), flags = flags, udata = MutPtr(token.value.toLong()))
            changes[nChanges] = MaybeUninit.new(kevent1, NativeHandleTypeLayout<Kevent>())
            nChanges += 1
        }
        // Older versions of macOS (OS X 10.11 and 10.10 have been witnessed)
        // can return EPIPE when registering a pipe file descriptor where the
        // other end has already disappeared. For example code that creates a
        // pipe, closes a file descriptor, and then registers the other end will
        // see an EPIPE returned from `register`.
        //
        // It also turns out that kevent will still report events on the file
        // descriptor, telling us that it's readable/hup at least after we've
        // done this registration. As a result we just ignore `EPIPE` here
        // instead of propagating it.
        //
        // More info can be found at tokio-rs/mio#582.
        val changes1 = linearMutSliceView(changes[0].asMutPtr(), nChanges.toInt(), PrimitiveLayouts.U8)
        return keventRegister(this.kq.asRawFd(), changes1, listOf(EPIPE.toLong()))
    }

    public open fun reregister(fd: RawFd, token: Token, interests: Interest): Result<Unit, Error> {
        val flags = EV_CLEAR or EV_RECEIPT
        val writeFlags =
            if (interests.isWritable()) {
                flags or EV_ADD
            } else {
                flags or EV_DELETE
            }
        val readFlags =
            if (interests.isReadable()) {
                flags or EV_ADD
            } else {
                flags or EV_DELETE
            }
        val changes: List<Kevent> = listOf(Kevent().copy(ident = fd.toULong(), filter = EVFILT_WRITE.toShort(), flags = writeFlags, udata = MutPtr(token.value.toLong())), Kevent().copy(ident = fd.toULong(), filter = EVFILT_READ.toShort(), flags = readFlags, udata = MutPtr(token.value.toLong())))
        // Since there is no way to check with which interests the fd was
        // registered we modify both readable and write, adding it when required
        // and removing it otherwise, ignoring the ENOENT error when it comes
        // up. The ENOENT error informs us that a filter we're trying to remove
        // wasn't there in first place, but we don't really care since our goal
        // is accomplished.
        //
        // For the explanation of ignoring `EPIPE` see `register`.
        return keventRegister(this.kq.asRawFd(), changes.toMutableList(), listOf(ENOENT.toLong(), EPIPE.toLong()))
    }

    public open fun deregister(fd: RawFd): Result<Unit, Error> {
        val flags = EV_DELETE or EV_RECEIPT
        val changes: List<Kevent> = listOf(Kevent().copy(ident = fd.toULong(), filter = EVFILT_WRITE.toShort(), flags = flags, udata = MutPtr(0L)), Kevent().copy(ident = fd.toULong(), filter = EVFILT_READ.toShort(), flags = flags, udata = MutPtr(0L)))
        // Since there is no way to check with which interests the fd was
        // registered we remove both filters (readable and writeable) and ignore
        // the ENOENT error when it comes up. The ENOENT error informs us that
        // the filter wasn't there in first place, but we don't really care
        // about that since our goal is to remove it.
        return keventRegister(this.kq.asRawFd(), changes.toMutableList(), listOf(ENOENT.toLong()))
    }

    /**
     * Generate a user space event (`EVFILT_USER`) using `token`.
     */
    public open fun wake(token: Token): Result<Unit, Error> {
        val kevent = MaybeUninit.zeroed(NativeHandleTypeLayout<Result<Unit, Error>>()).assumeInit().copy(ident = 0.toULong(), filter = EVFILT_USER.toShort(), flags = EV_ADD or EV_ONESHOT, udata = MutPtr(token.value.toLong()))
        kevent.fflags = NOTE_TRIGGER
        val kq = this.kq.asRawFd()
        when (val tryResult = run {
            val res = kevent(kq, kevent, 1, MutPtr(0L), 0, ConstPtr(0L))
            if (res < 0) {
                Result.Err<Unit, Error>(Error.lastOsError())
            } else {
                Result.Ok<Unit, Error>(res)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun id(): Int = this.id

    public open fun asFd(): BorrowedFd = this.kq.asFd()

    public open fun asRawFd(): RawFd = this.kq.asRawFd()

    public companion object {
        public fun new(): Result<Selector, Error> {
            // SAFETY: `kqueue(2)` ensures the fd is valid.
            val kq =
                OwnedFd.fromRawFd(when (val tryResult = run {
                    val res = kqueue()
                    if (res < 0) {
                        Result.Err<Selector, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<Selector, Error>(res)
                    }
                }) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Selector, Error>(tryResult.errValue()) })
            when (val tryResult = run {
                val res1 = fcntl(kq.asRawFd(), F_SETFD, FD_CLOEXEC)
                if (res1 < 0) {
                    Result.Err<Selector, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Selector, Error>(res1)
                }
            }) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Selector, Error>(tryResult.errValue())
            }
            return Result.Ok<Selector, Error>(Selector(id = NEXT_ID.fetchAdd(1, Ordering.Relaxed), kq = kq))
        }
    }
}

/**
 * Register `changes` with `kq`ueue.
 */
internal fun keventRegister(kq: RawFd, changes: MutableList<Kevent>, ignoredErrors: List<Long>): Result<Unit, Error> =
    run {
        val res = kevent(kq, changes.asPtr(), changes.size, changes.asMutPtr(), changes.size, ConstPtr(0L))
        if (res < 0) {
            Result.Err<Unit, Error>(Error.lastOsError())
        } else {
            Result.Ok<Unit, Error>(res)
        }
    }.map({ Unit }).orElse({ err ->
        // According to the manual page of FreeBSD: "When kevent() call fails
        // with EINTR error, all changes in the changelist have been applied",
        // so we can safely ignore it.
        if (err.rawOsError() == EINTR) {
            Result.Ok<Unit, Error>(Unit)
        } else {
            Result.Err<Unit, Error>(err)
        }
    }).andThen({ checkErrors(changes, ignoredErrors) })

/**
 * Check all events for possible errors, it returns the first error found.
 */
internal fun checkErrors(events: List<Kevent>, ignoredErrors: List<Long>): Result<Unit, Error> {
    for (event in events) {
        // We can't use references to packed structures (in checking the ignored
        // errors), so we need copy the data out before use.
        val data = event.data
        // Check for the error flag, the actual error will be in the `data`
        // field.
        if ((event.flags and EV_ERROR != 0u.toUShort()) && data != 0 && !ignoredErrors.contains(data)) {
            return Result.Err<Unit, Error>(Error.fromRawOsError(data.toInt()))
        }
    }
    return Result.Ok<Unit, Error>(Unit)
}

public open class Event internal constructor(
    public val fieldStorage: MutPtr,
    public val fieldLayout: TypeLayout<Kevent> = NativeHandleTypeLayout(),
) {
    public var field0: Kevent
        get() = value
        set(v) {
            value = v
        }

    public var value: Kevent
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(value: Kevent, fieldLayout: TypeLayout<Kevent> = NativeHandleTypeLayout()) : this(allocateNativeCell(value, fieldLayout), fieldLayout)

    public fun pointerLayout(): TypeLayout<Event> = TransparentTypeLayout(fieldLayout, { ptr, layout -> Event(ptr, layout) }, { it.value })

    public open fun clone(): Event = Event(value, fieldLayout)

    public open fun deref(): Kevent = this.value

    public open fun derefMut(): Kevent = MutRef(allocateNativeCell(this.value, this.fieldLayout).rawAddress, this.fieldLayout)

    public companion object {
        public operator fun invoke(value: Kevent, fieldLayout: TypeLayout<Kevent> = NativeHandleTypeLayout()): Event = Event(value, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<Kevent> = NativeHandleTypeLayout()): Event = Event(fieldStorage, fieldLayout)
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
    // `udata: *.cVoid` field in `libc.kevent`. However, `Events`s public
    // API treats the `udata` field as a `uintptrT` which is `Send`. `Sync` is
    // safe because with a `events: Events` value, the only access to the `udata`
    // field is through `fun token(event: Event)` which cannot mutate the field.

    public companion object {
        public operator fun invoke(
            value: Vec<Event, Global>,
        ): Events = Events(
            valueCtorArg = value,
        )

        public fun withCapacity(capacity: Int): Events = Events(Vec.withCapacity<Event>(capacity, NativeHandleTypeLayout<Event>()))
    }
}

public fun token(event: Event): Token = Token(event.value.udata.toInt())

public fun isReadable(event: Event): Boolean =
    event.value.filter == EVFILT_READ ||
        run {
            event.filter == EVFILT_USER
        }

public fun isWritable(event: Event): Boolean = event.value.filter == EVFILT_WRITE

public fun isError(event: Event): Boolean = (event.value.flags and EV_ERROR) != 0u.toUShort() || (event.value.flags and EV_EOF) != 0u.toUShort() && event.value.fflags != 0u

public fun isReadClosed(event: Event): Boolean = event.value.filter == EVFILT_READ && event.value.flags and EV_EOF != 0u.toUShort()

public fun isWriteClosed(event: Event): Boolean = event.value.filter == EVFILT_WRITE && event.value.flags and EV_EOF != 0u.toUShort()

public fun isPriority(arg0: Event): Boolean {
    // kqueue doesn't have priority indicators.
    return false
}

// `event` is not used on some platforms.
public fun isAio(event: Event): Boolean = event.value.filter == EVFILT_AIO

// `event` is only used on FreeBSD.
public fun isLio(event: Event): Boolean = false

public fun debugDetails(f: StringBuilder, event: Event): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
    fun checkFlag(got: Flags, want: Flags): Boolean = (got and want) != 0u.toUShort()
    fun checkFflag(got: UInt, want: UInt): Boolean = (got and want) != 0u
    debugDetail(FilterDetails(Filter), PartialEq::eq, EVFILT_READ, EVFILT_WRITE, EVFILT_AIO, EVFILT_VNODE, EVFILT_PROC, EVFILT_SIGNAL, EVFILT_TIMER, EVFILT_PROCDESC, EVFILT_FS, EVFILT_LIO, EVFILT_USER, EVFILT_SENDFILE, EVFILT_EMPTY, EVFILT_EXCEPT, EVFILT_MACHPORT, EVFILT_VM)
    debugDetail(FlagsDetails(Flags), ::checkFlag, EV_ADD, EV_DELETE, EV_ENABLE, EV_DISABLE, EV_ONESHOT, EV_CLEAR, EV_RECEIPT, EV_DISPATCH, EV_DROP, EV_FLAG1, EV_ERROR, EV_EOF, EV_SYSFLAGS, EV_FLAG0, EV_POLL, EV_OOBAND, EV_NODATA)
    debugDetail(FflagsDetails(u32), ::checkFflag, NOTE_TRIGGER, NOTE_FFNOP, NOTE_FFAND, NOTE_FFOR, NOTE_FFCOPY, NOTE_FFCTRLMASK, NOTE_FFLAGSMASK, NOTE_LOWAT, NOTE_DELETE, NOTE_WRITE, NOTE_OOB, NOTE_EOF, NOTE_EXTEND, NOTE_ATTRIB, NOTE_LINK, NOTE_RENAME, NOTE_REVOKE, NOTE_NONE, NOTE_TRUNCATE, NOTE_EXIT, NOTE_FORK, NOTE_EXEC, NOTE_SIGNAL, NOTE_EXITSTATUS, NOTE_EXIT_DETAIL, NOTE_PDATAMASK, NOTE_TRACK, NOTE_TRACKERR, NOTE_CHILD, NOTE_EXIT_DETAIL_MASK, NOTE_EXIT_DECRYPTFAIL, NOTE_EXIT_MEMORY, NOTE_EXIT_CSERROR, NOTE_VM_PRESSURE, NOTE_VM_PRESSURE_TERMINATE, NOTE_VM_PRESSURE_SUDDEN_TERMINATE, NOTE_VM_ERROR, NOTE_SECONDS, NOTE_MSECONDS, NOTE_USECONDS, NOTE_NSECONDS, NOTE_ABSOLUTE, NOTE_LEEWAY, NOTE_CRITICAL, NOTE_BACKGROUND)
    // Can't reference fields in packed structures.
    val ident = event.value.ident
    val data = event.value.data
    val udata = event.value.udata
    return run {
        DebugStruct(f, "kevent")
            .field("ident", ident)
            .field("filter", FilterDetails(event.value.filter))
            .field("flags", FlagsDetails(event.value.flags))
            .field("fflags", FflagsDetails(event.value.fflags))
            .field("data", data)
            .field("udata", udata)
            .finish()
        Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
    }
}
