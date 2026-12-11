// port-lint: source sys/windows/iocp.rs
package io.github.kotlinmania.mio.sys.windows.iocp

import io.github.kotlinmania.mio.sys.windows.handle.Handle
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.num.checkedAdd
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.mutptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.windows.io.*
import io.github.kotlinmania.windowssys.win32.system.io.CreateIoCompletionPort
import io.github.kotlinmania.windowssys.win32.system.io.GetQueuedCompletionStatusEx
import io.github.kotlinmania.windowssys.win32.system.io.PostQueuedCompletionStatus
import io.github.kotlinmania.windowssys.windows.win32.foundation.INVALID_HANDLE_VALUE
import io.github.kotlinmania.windowssys.windows.win32.system.io.Overlapped
import io.github.kotlinmania.windowssys.windows.win32.system.io.OverlappedEntry

// Bindings to IOCP, I/O Completion Ports

/**
 * A handle to an Windows I/O Completion Port.
 */
public open class CompletionPort(
    public var handle: Handle,
) : AsRawHandle,
    FromRawHandle,
    IntoRawHandle {
    override fun toString(): String = "CompletionPort(handle=$handle)"

    // SAFETY: `Handles`s are, in general, not thread-safe. However, we only used `Handle`s for
    // resources that are thread-safe in `CompletionPort`.

    // SAFETY: `Handles`s are, in general, not thread-safe. However, we only used `Handle`s for
    // resources that are thread-safe in `CompletionPort`.

    /**
     * Associates a new `HANDLE` to this I/O completion port.
     *
     * This function will associate the given handle to this port with the
     * given `token` to be returned in status messages whenever it receives a
     * notification.
     *
     * Any object which is convertible to a `HANDLE` via the `AsRawHandle`
     * trait can be provided to this function, such as `std.fs.File` and
     * friends.
     */
    public open fun <T : AsRawHandle> addHandle(token: Int, t: T): Result<Unit, Error> {
        val ret = CreateIoCompletionPort(((t.asRawHandle() as Any?) as Handle), this.handle.raw(), token, 0)
        return if (ret.isNull()) {
            Result.Err<Unit, Error>(Error.lastOsError())
        } else {
            Result.Ok<Unit, Error>(Unit)
        }
    }

    /**
     * Dequeues a number of completion statuses from this I/O completion port.
     *
     * This function is the same as `get` except that it may return more than
     * one status. A buffer of "zero" statuses is provided (the contents are
     * not read) and then on success this function will return a sub-slice of
     * statuses which represent those which were dequeued from this port. This
     * function does not wait to fill up the entire list of statuses provided.
     *
     * Like with `get`, a timeout may be specified for this operation.
     */
    public open fun getMany(list: MutableList<CompletionStatus>, timeout: Duration?): Result<MutableList<CompletionStatus>, Error> {
        return withStackFrame { stackFrame ->
            check(sizeOf<CompletionStatus>(typeLayoutT = NativeHandleTypeLayout<CompletionStatus>()) == sizeOf(OVERLAPPED_ENTRY, typeLayoutT = NativeHandleTypeLayout<OverlappedEntry>()))
            val localStorageL106C8 = stackFrame.alloc(PrimitiveLayouts.I32, 0)
            val timeout1 = durationMillis(timeout)
            val len = minOf(list.size, UInt.MAX_VALUE.toInt()).toUInt()
            val ret = GetQueuedCompletionStatusEx(this.handle.raw(), list.asMutPtr(), len, localStorageL106C8, timeout1, 0)
            return if (ret == 0) {
                Result.Err<MutableList<CompletionStatus>, Error>(Error.lastOsError())
            } else {
                Result.Ok<MutableList<CompletionStatus>, Error>(list.subList(0, localStorageL106C8.read()))
            }
        }
    }

    /**
     * Posts a new completion status onto this I/O completion port.
     *
     * This function will post the given status, with custom parameters, to the
     * port. Threads blocked in `get` or `getMany` will eventually receive
     * this status.
     */
    public open fun post(status: CompletionStatus): Result<Unit, Error> {
        val ret = PostQueuedCompletionStatus(this.handle.raw(), status.value.dwNumberOfBytesTransferred, status.value.lpCompletionKey, status.value.lpOverlapped)
        return if (ret == 0) {
            Result.Err<Unit, Error>(Error.lastOsError())
        } else {
            Result.Ok<Unit, Error>(Unit)
        }
    }

    public open fun asRawHandle(): RawHandle = ((this.handle.raw() as Any?) as RawHandle)

    public open fun intoRawHandle(): RawHandle = this.handle.intoRaw()

    public companion object {
        /**
         * Creates a new I/O completion port with the specified concurrency value.
         *
         * The number of threads given corresponds to the level of concurrency
         * allowed for threads associated with this port. Consult the Windows
         * documentation for more information about this value.
         */
        public fun new(threads: UInt): Result<CompletionPort, Error> {
            val ret = CreateIoCompletionPort(INVALID_HANDLE_VALUE, MutPtr(0L), 0, threads)
            return if (ret.isNull()) {
                Result.Err<CompletionPort, Error>(Error.lastOsError())
            } else {
                Result.Ok<CompletionPort, Error>(CompletionPort(handle = Handle.new(ret)))
            }
        }

        public fun fromRawHandle(handle: RawHandle): CompletionPort = CompletionPort(handle = Handle.new(((handle as Any?) as Handle)))
    }
}

/**
 * A status message received from an I/O completion port.
 *
 * These statuses can be created via the `new` or `empty` constructors and then
 * provided to a completion port, or they are read out of a completion port.
 * The fields of each status are read through its accessor methods.
 */
public open class CompletionStatus internal constructor(
    public val fieldStorage: MutPtr,
    public val fieldLayout: TypeLayout<OverlappedEntry> = NativeHandleTypeLayout(),
) {
    public var field0: OverlappedEntry
        get() = value
        set(v) {
            value = v
        }

    public var value: OverlappedEntry
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(value: OverlappedEntry, fieldLayout: TypeLayout<OverlappedEntry> = NativeHandleTypeLayout()) : this(allocateNativeCell(value, fieldLayout), fieldLayout)

    public fun pointerLayout(): TypeLayout<CompletionStatus> = TransparentTypeLayout(fieldLayout, { ptr, layout -> CompletionStatus(ptr, layout) }, { it.value })

    public open fun clone(): CompletionStatus = CompletionStatus(value, fieldLayout)

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("CompletionStatus(OVERLAPPED_ENTRY)")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    /**
     * Returns the number of bytes that were transferred for the I/O operation
     * associated with this completion status.
     */
    public open fun bytesTransferred(): UInt = this.value.dwNumberOfBytesTransferred

    /**
     * Returns the completion key value associated with the file handle whose
     * I/O operation has completed.
     *
     * A completion key is a per-handle key that is specified when it is added
     * to an I/O completion port via `addHandle` or `addSocket`.
     */
    public open fun token(): Int = this.value.lpCompletionKey

    /**
     * Returns a pointer to the `Overlapped` structure that was specified when
     * the I/O operation was started.
     */
    public open fun overlapped(): MutPtr = this.value.lpOverlapped

    /**
     * Returns a pointer to the internal `OVERLAPPED_ENTRY` object.
     */
    public open fun entry(): OverlappedEntry = this.value

    public companion object {
        public operator fun invoke(value: OverlappedEntry, fieldLayout: TypeLayout<OverlappedEntry> = NativeHandleTypeLayout()): CompletionStatus = CompletionStatus(value, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<OverlappedEntry> = NativeHandleTypeLayout()): CompletionStatus = CompletionStatus(fieldStorage, fieldLayout)

        /**
         * Creates a new completion status with the provided parameters.
         *
         * This function is useful when creating a status to send to a port with
         * the `post` method. The parameters are opaquely passed through and not
         * interpreted by the system at all.
         */
        public fun new(bytes: UInt, token: Int, overlapped: MutPtr, fieldLayout: TypeLayout<OverlappedEntry> = NativeHandleTypeLayout()): CompletionStatus = CompletionStatus(OverlappedEntry(dwNumberOfBytesTransferred = bytes, lpCompletionKey = token, lpOverlapped = overlapped, internal = 0), fieldLayout = fieldLayout)

        /**
         * Creates a new "zero" completion status.
         *
         * This function is useful when creating a stack buffer or vector of
         * completion statuses to be passed to the `getMany` function.
         */
        public fun zero(fieldLayout: TypeLayout<OverlappedEntry> = NativeHandleTypeLayout()): CompletionStatus = CompletionStatus.new(0u, 0, MutPtr(0L), fieldLayout = fieldLayout)
    }
}

internal fun durationMillis(dur: Duration?): UInt =
    if (dur != null) {
        val dur1 = dur
        // `Duration.asMillis` truncates, so round up. This avoids
        // turning sub-millisecond timeouts into a zero timeout, unless
        // the caller explicitly requests that by specifying a zero
        // timeout.
        val durMs = (dur1.checkedAdd(Duration.fromNanos(999999uL)) ?: dur1).asMillis()
        minOf(durMs, U128.fromUInt(UInt.MAX_VALUE)).toUInt()
    } else {
        UInt.MAX_VALUE
    }
