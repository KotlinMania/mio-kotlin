// port-lint: source sys/windows/afd.rs
package io.github.kotlinmania.mio.sys.windows.afd

import io.github.kotlinmania.mio.sys.windows.iocp.CompletionPort
import io.github.kotlinmania.rustlang.alloc.io.error.new
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.mutPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.mem.zeroed
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.std.fs.File
import io.github.kotlinmania.rustlang.std.os.windows.io.RawHandle
import io.github.kotlinmania.rustlang.std.os.windows.io.fromRawHandleFile
import io.github.kotlinmania.windowssys.wdk.storage.filesystem.NtCancelIoFileEx
import io.github.kotlinmania.windowssys.wdk.storage.filesystem.NtCreateFile
import io.github.kotlinmania.windowssys.wdk.system.io.NtDeviceIoControlFile
import io.github.kotlinmania.windowssys.win32.foundation.RtlNtStatusToDosError
import io.github.kotlinmania.windowssys.win32.storage.filesystem.SetFileCompletionNotificationModes
import io.github.kotlinmania.windowssys.windows.wdk.foundation.ObjectAttributes
import io.github.kotlinmania.windowssys.windows.wdk.storage.filesystem.FILE_OPEN
import io.github.kotlinmania.windowssys.windows.win32.foundation.Handle
import io.github.kotlinmania.windowssys.windows.win32.foundation.INVALID_HANDLE_VALUE
import io.github.kotlinmania.windowssys.windows.win32.foundation.Ntstatus
import io.github.kotlinmania.windowssys.windows.win32.foundation.STATUS_NOT_FOUND
import io.github.kotlinmania.windowssys.windows.win32.foundation.STATUS_PENDING
import io.github.kotlinmania.windowssys.windows.win32.foundation.STATUS_SUCCESS
import io.github.kotlinmania.windowssys.windows.win32.foundation.UnicodeString
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_SHARE_READ
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_SHARE_WRITE
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.SYNCHRONIZE
import io.github.kotlinmania.windowssys.windows.win32.system.io.IoStatusBlock0
import io.github.kotlinmania.windowssys.windows.win32.system.windowsprogramming.FILE_SKIP_SET_EVENT_ON_HANDLE

public val IOCTL_AFD_POLL: UInt = 0x00012024u

/**
 * Winsock2 AFD driver instance.
 *
 * All operations are unchecked due to IO_STATUS_BLOCK parameter are being used by Afd driver during STATUS_PENDING before I/O Completion Port returns its result.
 */
public open class Afd(
    public var fd: File,
) {
    override fun toString(): String = "Afd(fd=$fd)"

    /**
     * Poll `Afd` instance with `AfdPollInfo`.
     *
     * # Unsafety
     *
     * This function is unchecked due to memory of `IO_STATUS_BLOCK` still being used by `Afd` instance while `Ok(false)` (`STATUS_PENDING`).
     * `iosb` needs to be untouched after the call while operation is in effective at ALL TIME except for `cancel` method.
     * So be careful not to `poll` twice while polling.
     * User should deallocate there overlapped value when error to prevent memory leak.
     */
    public open fun poll(info: AfdPollInfo, iosb: MutPtr, overlapped: MutPtr): Result<Boolean, Error> {
        val infoPtr = (mutPtrFromRustCast(info)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
        (STATUS_PENDING).let { __rustFieldValue -> (iosb).let { targetPtr -> val targetLayout = NativeHandleTypeLayout<IoStatusBlock>(); val currentValue = targetLayout.readNative(targetPtr.rawAddress); currentValue.anonymous.status = __rustFieldValue; targetLayout.writeNative(targetPtr.rawAddress, currentValue) } }
        val status = NtDeviceIoControlFile(((this.fd.asRawHandle() as Any?) as Handle), MutPtr(0L), null, overlapped, iosb, IOCTL_AFD_POLL, infoPtr, sizeOf<AfdPollInfo>(typeLayoutT = NativeHandleTypeLayout<AfdPollInfo>()).toUInt(), infoPtr, sizeOf<AfdPollInfo>(typeLayoutT = NativeHandleTypeLayout<AfdPollInfo>()).toUInt())
        return when (status) {
            StatusSuccess -> Result.Ok<Boolean, Error>(true)
            StatusPending -> Result.Ok<Boolean, Error>(false)
            else -> Result.Err<Boolean, Error>(Error.fromRawOsError(RtlNtStatusToDosError(status).toInt()))
        }
    }

    /**
     * Cancel previous polled request of `Afd`.
     *
     * iosb needs to be used by `poll` first for valid `cancel`.
     *
     * # Unsafety
     *
     * This function is unchecked due to memory of `IO_STATUS_BLOCK` still being used by `Afd` instance while `Ok(false)` (`STATUS_PENDING`).
     * Use it only with request is still being polled so that you have valid `IO_STATUS_BLOCK` to use.
     * User should NOT deallocate there overlapped value after the `cancel` to prevent double free.
     */
    public open fun cancel(iosb: MutPtr): Result<Unit, Error> {
        if (rustDerefPtr<IoStatusBlock>(iosb).anonymous.status != STATUS_PENDING) {
            return Result.Ok<Unit, Error>(Unit)
        }
        val cancelIosb = IoStatusBlock(anonymous = IoStatusBlock0(status = 0), information = 0)
        val status = NtCancelIoFileEx(((this.fd.asRawHandle() as Any?) as Handle), iosb, cancelIosb)
        if (status == STATUS_SUCCESS || status == STATUS_NOT_FOUND) {
            return Result.Ok<Unit, Error>(Unit)
        }
        return Result.Err<Unit, Error>(Error.fromRawOsError(RtlNtStatusToDosError(status).toInt()))
    }

    public companion object {
        /**
         * Create new Afd instance.
         */
        public fun new(cp: CompletionPort): Result<Afd, Error> {
            return withStackFrame { stackFrame ->
                val localStorageL176C12 = stackFrame.alloc(NativeHandleTypeLayout<Handle>(), INVALID_HANDLE_VALUE)
                val iosb = IoStatusBlock(anonymous = IoStatusBlock0(status = 0), information = 0)
                return run {
                    val status = NtCreateFile(MutPtr(localStorageL176C12.rawAddress), SYNCHRONIZE, (constPtrFromRustCast(AFD_HELPER_ATTRIBUTES)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, iosb, MutPtr(0L), 0, FILE_SHARE_READ or FILE_SHARE_WRITE, FILE_OPEN, 0, MutPtr(0L), 0)
                    if (status != STATUS_SUCCESS) {
                        val rawErr = Error.fromRawOsError(RtlNtStatusToDosError(status).toInt())
                        val msg = RustAllocString.from("Failed to open \\Device\\Afd\\Mio: $rawErr")
                        return Result.Err<Afd, Error>(Error.new(rawErr.kind(), msg))
                    }
                    val fd = fromRawHandleFile(((localStorageL176C12.read() as Any?) as RawHandle))
                    // Increment by 2 to reserve space for other types of handles.
                    // Non-AFD types (currently only NamedPipe), use odd numbered
                    // tokens. This allows the selector to differentiate between them
                    // and dispatch events accordingly.
                    val token = NEXT_TOKEN.fetchAdd(2, Ordering.Relaxed) + 2
                    val afd = Afd(fd = fd)
                    when (val tryResult = cp.addHandle(token, afd.fd)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Afd, Error>(tryResult.errValue())
                    }
                    when (SetFileCompletionNotificationModes(localStorageL176C12.read(), FILE_SKIP_SET_EVENT_ON_HANDLE.toUByte())) {
                        0 -> Result.Err<Afd, Error>(Error.lastOsError())
                        else -> Result.Ok<Afd, Error>(afd)
                    }
                }
            }
        }
    }
}

public open class AfdPollHandleInfo(
    public var handle: Handle,
    public var events: UInt,
    public var status: Ntstatus,
) {
    override fun toString(): String = "AfdPollHandleInfo(handle=$handle, events=$events, status=$status)"

    public companion object
}

public open class AfdPollInfo(
    public var timeout: Long,
    // Can have only value 1.
    public var numberOfHandles: UInt,
    public var exclusive: UInt,
    public var handles: List<AfdPollHandleInfo>,
) {
    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            debugStructNew(f, "AfdPollInfo").finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        public fun zeroed(): AfdPollInfo = AfdPollInfo()
    }
}

public val AFD_HELPER_NAME: List<UShort> =
    listOf(
        ('\\').code.toUShort(),
        'D'.code.toUShort(),
        'e'.code.toUShort(),
        'v'.code.toUShort(),
        'i'.code.toUShort(),
        'c'.code.toUShort(),
        'e'.code.toUShort(),
        ('\\').code.toUShort(),
        'A'.code.toUShort(),
        'f'.code.toUShort(),
        'd'.code.toUShort(),
        ('\\').code.toUShort(),
        'M'.code.toUShort(),
        'i'.code.toUShort(),
        'o'.code.toUShort(),
    )

public val POLL_RECEIVE: UInt = 0x1u

public val POLL_RECEIVE_EXPEDITED: UInt = 0x2u

public val NEXT_TOKEN: AtomicUsize = AtomicUsize.new(0)

public val POLL_SEND: UInt = 0x4u

public val POLL_DISCONNECT: UInt = 0x8u

public val POLL_ABORT: UInt = 0x10u

public val POLL_LOCAL_CLOSE: UInt = 0x20u

// Not used as it indicated in each event where a connection is connected, not
// just the first time a connection is established.
// Also see https://github.com/piscisaureus/wepoll/commit/8b7b340610f88af3d83f40fb728e7b850b090ece.
public val POLL_CONNECT: UInt = 0x40u

public val POLL_ACCEPT: UInt = 0x80u

public val POLL_CONNECT_FAIL: UInt = 0x100u

public val KNOWN_EVENTS: UInt = POLL_RECEIVE or POLL_RECEIVE_EXPEDITED or POLL_SEND or POLL_DISCONNECT or POLL_ABORT or POLL_LOCAL_CLOSE or POLL_ACCEPT or POLL_CONNECT_FAIL

public val AFD_OBJ_NAME: UnicodeString = UnicodeString(length = (AFD_HELPER_NAME.size * sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)).toUShort(), maximumLength = (AFD_HELPER_NAME.size * sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)).toUShort(), buffer = (AFD_HELPER_NAME.asPtr()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })

public val AFD_HELPER_ATTRIBUTES: ObjectAttributes = ObjectAttributes(length = sizeOf(OBJECT_ATTRIBUTES, typeLayoutT = NativeHandleTypeLayout<ObjectAttributes>()).toUInt(), rootDirectory = MutPtr(0L), objectName = (constPtrFromRustCast(AFD_OBJ_NAME)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, attributes = 0, securityDescriptor = MutPtr(0L), securityQualityOfService = MutPtr(0L))
