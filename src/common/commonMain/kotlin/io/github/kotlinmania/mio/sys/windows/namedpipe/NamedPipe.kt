// port-lint: source sys/windows/named_pipe.rs
package io.github.kotlinmania.mio.sys.windows.namedpipe

import io.github.kotlinmania.mio.error
import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.log
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.windows.event.Event
import io.github.kotlinmania.mio.sys.windows.iocp.CompletionPort
import io.github.kotlinmania.mio.sys.windows.iocp.CompletionStatus
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.boxed.Box
import io.github.kotlinmania.rustlang.alloc.boxed.fromRaw
import io.github.kotlinmania.rustlang.alloc.io.error.new
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.rcs.arc.intoRaw
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSliceMut
import io.github.kotlinmania.rustlang.core.io.write.Write
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.mutPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.cast
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.add
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.write
import io.github.kotlinmania.rustlang.core.ptr.nonnull.NonNull
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering.Relaxed
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.std.ffi.OsStr
import io.github.kotlinmania.rustlang.std.os.windows.ffi.OsStrExt
import io.github.kotlinmania.rustlang.std.os.windows.io.AsRawHandle
import io.github.kotlinmania.rustlang.std.os.windows.io.FromRawHandle
import io.github.kotlinmania.rustlang.std.os.windows.io.RawHandle
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.windowssys.win32.storage.filesystem.GetFileType
import io.github.kotlinmania.windowssys.win32.storage.filesystem.ReadFile
import io.github.kotlinmania.windowssys.win32.storage.filesystem.WriteFile
import io.github.kotlinmania.windowssys.win32.system.io.CancelIoEx
import io.github.kotlinmania.windowssys.win32.system.io.GetOverlappedResult
import io.github.kotlinmania.windowssys.win32.system.pipes.ConnectNamedPipe
import io.github.kotlinmania.windowssys.win32.system.pipes.CreateNamedPipeW
import io.github.kotlinmania.windowssys.win32.system.pipes.DisconnectNamedPipe
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_BROKEN_PIPE
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_IO_PENDING
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_MORE_DATA
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_NOT_FOUND
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_NO_DATA
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_PIPE_CONNECTED
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_PIPE_LISTENING
import io.github.kotlinmania.windowssys.windows.win32.foundation.Handle
import io.github.kotlinmania.windowssys.windows.win32.foundation.INVALID_HANDLE_VALUE
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_FLAG_FIRST_PIPE_INSTANCE
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_FLAG_OVERLAPPED
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_TYPE_PIPE
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.PIPE_ACCESS_DUPLEX
import io.github.kotlinmania.windowssys.windows.win32.system.io.Overlapped
import io.github.kotlinmania.windowssys.windows.win32.system.io.OverlappedEntry
import io.github.kotlinmania.windowssys.windows.win32.system.pipes.PIPE_TYPE_BYTE
import io.github.kotlinmania.windowssys.windows.win32.system.pipes.PIPE_UNLIMITED_INSTANCES

public fun interface FnCallback {
    public operator fun invoke(arg0: OverlappedEntry, arg1: Vec<Event, Global>?)
}

/**
 * Non-blocking windows named pipe.
 *
 * This structure internally contains a `HANDLE` which represents the named
 * pipe, and also maintains state associated with the mio event loop and active
 * I/O operations that have been scheduled to translate IOCP to a readiness
 * model.
 *
 * Note, IOCP is a *completion* based model whereas mio is a *readiness* based
 * model. To bridge this, `NamedPipe` performs internal buffering. Writes are
 * written to an internal buffer and the buffer is submitted to IOCP. IOCP
 * reads are submitted using internal buffers and `NamedPipe.read` reads from
 * this internal buffer.
 *
 * # Trait implementations
 *
 * The `Read` and `Write` traits are implemented for `NamedPipe` and for
 * `NamedPipe`. This represents that a named pipe can be concurrently read and
 * written to and also can be read and written to at all. Typically a named
 * pipe needs to be connected to a client before it can be read or written,
 * however.
 *
 * Note that for I/O operations on a named pipe to succeed then the named pipe
 * needs to be associated with an event loop. While it's not registered, an
 * operation that has to start new I/O returns a `NotFound` error. Data, or an
 * error, from I/O started earlier is still returned.
 *
 * # Managing connections
 *
 * The `NamedPipe` type supports a `connect` method to connect to a client and
 * a `disconnect` method to disconnect from that client. These two methods only
 * work once a named pipe is associated with an event loop.
 *
 * The `connect` method will succeed asynchronously and a completion can be
 * detected once the object receives a writable notification.
 *
 * # Named pipe clients
 *
 * Currently to create a client of a named pipe server then you can use the
 * `OpenOptions` type in the standard library to create a `File` that connects
 * to a named pipe. Afterwards you can use the `intoRawHandle` method coupled
 * with the `NamedPipe.fromRawHandle` method to convert that to a named pipe
 * that can operate asynchronously. Don't forget to pass the
 * `FILE_FLAG_OVERLAPPED` flag when opening the `File`.
 *
 * A handle passed to `NamedPipe.fromRawHandle` must also not be associated
 * with an I/O completion port yet, nor use
 * `FILE_SKIP_COMPLETION_PORT_ON_SUCCESS`: every operation must complete
 * through the completion port the pipe is registered with.
 */
public open class NamedPipe(
    public var inner: Inner,
) : FromRawHandle,
    Read<NamedPipe>,
    Write<NamedPipe>,
    Source,
    AsRawHandle,
    AutoCloseable {
    override fun close() {
        this.drop()
    }

    public override fun byRef(): NamedPipe = this

    /**
     * Attempts to call `ConnectNamedPipe`, if possible.
     *
     * This function will attempt to connect this pipe to a client in an
     * asynchronous fashion. If a client is already connected then `Ok(())` is
     * returned. Otherwise a connection attempt is issued and a "would block"
     * error is returned, also if Windows finishes it right away: its
     * completion is still handled by the event loop.
     *
     * When the connection is finished then this object will be flagged as
     * being ready for a write, or otherwise in the writable state.
     *
     * # Errors
     *
     * This function will return a "would block" error if the connection
     * operation has previously been issued but has not yet completed, or if
     * the connect itself was issued. If the pipe isn't registered with an
     * event loop, and no connect is in flight, it returns a `NotFound` error.
     *
     * Normal I/O errors from the call to `ConnectNamedPipe` are returned
     * immediately.
     */
    public open fun connect(): Result<Unit, Error> {
        val io = this.inner.io.lock()
        // Make sure we're the only connect in flight.
        if ((io).deref().connect != null) {
            return Result.Err<Unit, Error>(wouldBlock())
        }
        // Not registered: nothing would receive the connect's readiness event,
        // or before the first registration even its completion, leaking it.
        if ((io).deref().token == null) {
            return Result.Err<Unit, Error>(notRegistered())
        }
        val op = io.deref().op()
        // SAFETY: `connectOverlapped` returns `Ok` only if it submitted the
        // connect, `connectDone` takes the `Op` back. The `Op` is only used
        // for its `OVERLAPPED` pointer, before submitting.
        val res =
            io.deref().submit(op, this.inner, ::connectDone, { op1 ->
                this.inner.connectOverlapped(Op.overlapped(op1))
            })
        return when {
            // `connectDone` flags the pipe writable once a client connects.
            res is Result.Ok -> {
                val opId = res.okValue()
                (io).deref().connect = opId
                Result.Err<Unit, Error>(wouldBlock())
            }
            // The connection is already established, so let's schedule
            // reads/writes and such.
            res is Result.Err && isConnected(res.errValue()) -> {
                Inner.postRegister(this.inner, io.deref(), null)
                Result.Ok<Unit, Error>(Unit)
            }
            res is Result.Err -> {
                val e = res.errValue()
                Result.Err<Unit, Error>(e)
            }
            else -> error("unreachable")
        }
    }

    /**
     * Takes any internal error that has happened after the last I/O operation
     * which hasn't been retrieved yet.
     *
     * This is particularly useful when detecting failed attempts to `connect`.
     * After a completed `connect` flags this pipe as writable then callers
     * must invoke this method to determine whether the connection actually
     * succeeded. If this function returns `None` then a client is connected,
     * otherwise it returns an error of what happened and a client shouldn't be
     * connected.
     */
    public open fun takeError(): Result<Error?, Error> = Result.Ok<Error?, Error>((this.inner.io.lock()).deref().connectError.take())

    /**
     * Disconnects this named pipe from a connected client.
     *
     * This function will disconnect the pipe from a connected client, if any,
     * transitively calling the `DisconnectNamedPipe` function. I/O in flight
     * is cancelled and data not read yet is discarded, so nothing of this
     * client reaches the next one.
     *
     * After a `disconnect` is issued, then a `connect` may be called again to
     * connect to another client.
     */
    public open fun disconnect(): Result<Unit, Error> {
        val io = this.inner.io.lock()
        when (val tryResult = this.inner.disconnect()) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        // Nothing of this client may reach the next one: cancel what's in
        // flight, and drop what isn't handed out yet.
        (io).deref().connectError = null
        when (val matchVal = (io).deref().connect.also { (io).deref().connect = null }) {
            null -> {}
            else -> {
                val opId = matchVal
                this.inner.cancel(opId)
            }
        }
        when (val matchVal1 = ((io).deref().read).also { (io).deref().read = ReadState.Idle }) {
            is ReadState.InFlight -> {
                val (opId1) = matchVal1
                this.inner.cancel(opId1)
            }
            is ReadState.Ready -> {
                val (op, _) = matchVal1
                io.deref().recycle(op)
            }
            ReadState.Idle -> {}
            is ReadState.Failed -> {}
        }
        when (val matchVal2 = ((io).deref().write).also { (io).deref().write = WriteState.Idle }) {
            is WriteState.InFlight -> {
                val (opId2, _) = matchVal2
                this.inner.cancel(opId2)
            }
            WriteState.Idle -> {}
            is WriteState.Failed -> {}
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public override fun read(buf: MutableList<UByte>): Result<Int, Error> = this.read(buf)

    public override fun readVectored(bufs: MutableList<IoSliceMut>): Result<Int, Error> = this.readVectored(bufs)

    public override fun write(buf: List<UByte>): Result<Int, Error> = this.write(buf)

    public override fun writeVectored(bufs: List<IoSlice>): Result<Int, Error> = this.writeVectored(bufs)

    public override fun flush(): Result<Unit, Error> = this.flush()

    /**
     * Reads from the internal read buffer using `f`, shared by `read` and
     * `readVectored`. `len` is the size of the caller's buffer(s).
     */
    public open fun readWith(len: Int, f: (List<UByte>) -> Result<Int, Error>): Result<Int, Error> {
        val state = this.inner.io.lock()
        // Size the next read from the pipe like the caller's buffer, so it can
        // be filled in one call.
        (state).deref().readSize = len.clamp(DEFAULT_READ_SIZE, this.inner.maxReadSize)
        return run {
            val matchVal = ((state).deref().read).also { (state).deref().read = ReadState.Idle }
            when {
                // Not registered: the event of a new read would never come.
                matchVal == ReadState.Idle && (state).deref().token == null -> Result.Err<Int, Error>(notRegistered())
                // Not connected, or a read is in flight, still waiting for it to
                // finish.
                matchVal == ReadState.Idle || matchVal is ReadState.InFlight -> {
                    val read = matchVal
                    (state).deref().read = read
                    Result.Err<Int, Error>(wouldBlock())
                }
                // We previously read something into `op`, try to copy out some
                // data. If we copy out all the data schedule a new read and
                // otherwise store the data to get read later.
                matchVal is ReadState.Ready -> {
                    val (op, cur) = matchVal
                    val n = run {
                        val remaining = ((op.buf).asSlice().subList(cur, (op.buf).len()))
                        when (val tryResult = f(remaining)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Int, Error>(tryResult.errValue()) }
                    }
                    val next = cur + n
                    if (next != op.buf.len()) {
                        (state).deref().read = ReadState.Ready(op, next)
                    } else {
                        state.deref().recycle(op)
                        Inner.scheduleRead(this.inner, state.deref(), null)
                    }
                    Result.Ok<Int, Error>(n)
                }
                // Looks like an in-flight read hit an error, return that here while
                // we schedule a new one.
                matchVal is ReadState.Failed -> {
                    val (e) = matchVal
                    Inner.scheduleRead(this.inner, state.deref(), null)
                    if (e.rawOsError() == ERROR_BROKEN_PIPE.toInt()) {
                        Result.Ok<Int, Error>(0)
                    } else {
                        Result.Err<Int, Error>(e)
                    }
                }
                else -> error("unreachable")
            }
        }
    }

    /**
     * Writes all of `bufs`, shared by `write` and `writeVectored`.
     *
     * Takes byte slices, not `IoSlice`s: `IoSlice.new` panics on Windows for
     * buffers over 4 GiB, and `write` must not panic.
     */
    public open fun writeBufs(bufs: Iterator<List<UByte>>): Result<Int, Error> {
        // Make sure there's no writes pending
        val io = this.inner.io.lock()
        run {
            val matchVal = ((io).deref().write).also { (io).deref().write = WriteState.Idle }
            when {
                // Not registered: the write's event would never come.
                matchVal == WriteState.Idle && (io).deref().token == null -> {
                    return Result.Err<Int, Error>(notRegistered())
                }
                matchVal == WriteState.Idle -> {}
                matchVal is WriteState.Failed -> {
                    val (e) = matchVal
                    return Result.Err<Int, Error>(e)
                }
                // `writeDone` flags the pipe writable once the write finished.
                matchVal is WriteState.InFlight -> {
                    val write = matchVal
                    (io).deref().write = write
                    return Result.Err<Int, Error>(wouldBlock())
                }
                else -> error("unreachable")
            }
        }
        // Move `bufs` onto the heap and fire off the write, which writes all of
        // it. If it can't be submitted the error is returned now, if it fails
        // later the next write returns the error.
        val op = io.deref().op()
        op.buf.reserve(bufs.clone().map(List.len).fold(0, Int::saturatingAdd))
        for (buf in bufs) {
            op.buf.extendFromSlice(buf)
        }
        val len = op.buf.len()
        when (val tryResult = Inner.scheduleWrite(this.inner, io.deref(), op, 0)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Int, Error>(tryResult.errValue())
        }
        return Result.Ok<Int, Error>(len)
    }

    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> {
        val io = this.inner.io.lock()
        when (val tryResult = io.deref().checkAssociation(registry, false)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        if ((io).deref().token != null) {
            return Result.Err<Unit, Error>(Error.new(ErrorKind.AlreadyExists, "I/O source already registered with a `Registry`"))
        }
        if ((io).deref().cp == null) {
            val selector = registry.selector()
            val innerToken = NEXT_TOKEN.fetchAdd(2, Relaxed) + 2
            when (val tryResult = selector.inner.cp.addHandle(innerToken, this)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
            }
            // Only once associated, so a failed registration can be retried.
            (io).deref().cp = selector.clonePort()
        }
        (io).deref().token = token
        Inner.postRegister(this.inner, io.deref(), null)
        return Result.Ok<Unit, Error>(Unit)
    }

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> {
        val io = this.inner.io.lock()
        when (val tryResult = io.deref().checkAssociation(registry, true)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        (io).deref().token = token
        Inner.postRegister(this.inner, io.deref(), null)
        return Result.Ok<Unit, Error>(Unit)
    }

    public override fun deregister(registry: Registry): Result<Unit, Error> {
        val io = this.inner.io.lock()
        when (val tryResult = io.deref().checkAssociation(registry, true)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
        }
        if ((io).deref().token == null) {
            return Result.Err<Unit, Error>(notRegistered())
        }
        (io).deref().token = null
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun asRawHandle(): RawHandle = ((this.inner.handle.raw() as Any?) as RawHandle)

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> = this.inner.handle.fmt(f)

    public open fun drop() {
        val io = this.inner.io.lock()
        // Nothing receives this pipe's events anymore.
        (io).deref().token = null
        // Cancel pending reads/connects, but don't cancel writes to ensure that
        // everything is flushed out. That only happens while the event loop
        // runs, see #1944.
        when (val matchVal = (io).deref().connect.also { (io).deref().connect = null }) {
            null -> {}
            else -> {
                val opId = matchVal
                this.inner.cancel(opId)
            }
        }
        when (val matchVal1 = ((io).deref().read).also { (io).deref().read = ReadState.Idle }) {
            is ReadState.InFlight -> {
                val (opId1) = matchVal1
                this.inner.cancel(opId1)
            }
            // Nothing reads it anymore.
            is ReadState.Ready -> {}
            ReadState.Idle -> {}
            is ReadState.Failed -> {}
        }
    }

    public companion object {
        /**
         * Creates a new named pipe at the specified `addr` given a "reasonable
         * set" of initial configuration options.
         */
        public fun new(addr: OsStr): Result<NamedPipe, Error> {
            val name =
                addr
                    .encodeWide()
                    .chain(0)
                    .collect()
            // Safety: syscall
            val h = CreateNamedPipeW(name.asPtr(), PIPE_ACCESS_DUPLEX or FILE_FLAG_FIRST_PIPE_INSTANCE or FILE_FLAG_OVERLAPPED, PIPE_TYPE_BYTE, PIPE_UNLIMITED_INSTANCES, 65536, 65536, 0, MutPtr(0L))
            return if (h == INVALID_HANDLE_VALUE) {
                Result.Err<NamedPipe, Error>(Error.lastOsError())
            } else {
                // Safety: nothing actually unchecked about this. The trait fn includes
                // `unchecked`.
                Result.Ok<NamedPipe, Error>(NamedPipe.fromRawHandle(((h as Any?) as RawHandle)))
            }
        }

        public fun fromRawHandle(handle: RawHandle): NamedPipe {
            val maxReadSize =
                if (GetFileType(((handle as Any?) as Handle)) == FILE_TYPE_PIPE) {
                    MAX_READ_SIZE
                } else {
                    DEFAULT_READ_SIZE
                }
            return NamedPipe(inner = Inner(event = Overlapped.new(::eventDone), handle = Handle.new(((handle as Any?) as Handle)), io = Mutex.new(Io(cp = null, token = null, connect = null, connectError = null, read = ReadState.Idle, readSize = DEFAULT_READ_SIZE, write = WriteState.Idle, spare = listOf(null, null))), maxReadSize = maxReadSize))
        }
    }
}

/**
 * # Notes
 *
 * `event` must be the first field: a posted event's `OVERLAPPED` pointer is
 * the pointer to its `Inner`, see `Io.scheduleEvent`.
 */
public open class Inner internal constructor(
    public var event: Overlapped,
    public var handle: Handle,
    ioCtorArg: Mutex<Io>,
    // Largest read size, see `MAX_READ_SIZE`.
    public var maxReadSize: Int,
) {
    public var io: Mutex<Io> = ioCtorArg
        internal set

    // SAFETY: `Handles`s are, in general, not thread-safe. However, we only used `Handle`s for
    // resources that are thread-safe in `Inner`.

    // SAFETY: `Handles`s are, in general, not thread-safe. However, we only used `Handle`s for
    // resources that are thread-safe in `Inner`.

    /**
     * Issues an overlapped connect, waiting for a client.
     *
     * `Ok` means the connect is submitted: its completion packet delivers the
     * outcome. `Err` means it's not submitted and no completion packet will be
     * queued, see `isConnected` for when that means a client is connected.
     *
     * # Unsafety
     *
     * The kernel requires `overlapped` to be valid until the connect
     * completes, and not to be used for any other I/O meanwhile.
     */
    public open fun connectOverlapped(overlapped: MutPtr): Result<Unit, Error> {
        // Nonzero means it finished right away, its packet still delivers the
        // outcome.
        if (ConnectNamedPipe(this.handle.raw(), overlapped) == 0) {
            val err = Error.lastOsError()
            if (err.rawOsError() != ERROR_IO_PENDING.toInt()) {
                return Result.Err<Unit, Error>(err)
            }
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    /**
     * Disconnects this named pipe from any connected client.
     */
    public open fun disconnect(): Result<Unit, Error> =
        if (DisconnectNamedPipe(this.handle.raw()) == 0) {
            Result.Err<Unit, Error>(Error.lastOsError())
        } else {
            Result.Ok<Unit, Error>(Unit)
        }

    /**
     * Issues an overlapped read of up to `len` bytes into `buf`.
     *
     * `Ok` means the read is submitted: its completion packet delivers the
     * outcome, also if it finished right away. `Err` means it's not submitted
     * and no completion packet will be queued.
     *
     * # Unsafety
     *
     * The kernel requires `buf` and `overlapped` to be valid until the read
     * completes, and `overlapped` not to be used for any other I/O meanwhile.
     */
    public open fun readOverlapped(buf: MutPtr, len: Int, overlapped: MutPtr): Result<Unit, Error> {
        val len1 = minOf(len, UInt.MAX_VALUE.toInt()).toUInt()
        if (ReadFile(this.handle.raw(), buf, len1, MutPtr(0L), overlapped) == 0) {
            val err = Error.lastOsError()
            when (err.rawOsError().map({ e -> e.toUInt() })) {
                // `ERROR_MORE_DATA` is only a warning (the message didn't fit),
                // the read still completes through its packet.
                ErrorIoPending, ErrorMoreData -> {}
                else -> {
                    return Result.Err<Unit, Error>(err)
                }
            }
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    /**
     * Issues an overlapped write of `len` bytes from `buf`.
     *
     * `Ok` means the write is submitted: its completion packet delivers the
     * outcome, also if it finished right away. `Err` means it's not submitted
     * and no completion packet will be queued.
     *
     * # Unsafety
     *
     * The kernel requires `buf` and `overlapped` to be valid until the write
     * completes, and `overlapped` not to be used for any other I/O meanwhile.
     */
    public open fun writeOverlapped(buf: ConstPtr, len: Int, overlapped: MutPtr): Result<Unit, Error> {
        val len1 = minOf(len, UInt.MAX_VALUE.toInt()).toUInt()
        if (WriteFile(this.handle.raw(), buf, len1, MutPtr(0L), overlapped) == 0) {
            val err = Error.lastOsError()
            if (err.rawOsError() != ERROR_IO_PENDING.toInt()) {
                return Result.Err<Unit, Error>(err)
            }
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    /**
     * Calls the `GetOverlappedResult` function to get the result of the
     * completed operation `op` on this pipe: the number of bytes transferred,
     * or the error it failed with.
     *
     * Takes the `Op` itself, as handed back by `Op.complete`, so the
     * `OVERLAPPED` is accessed through the `Holder` that owns it.
     */
    public open fun result(op: Op): Result<Int, Error> {
        return withStackFrame { stackFrame ->
            val localStorageL214C8 = stackFrame.alloc(PrimitiveLayouts.I32, 0)
            // SAFETY: `op` is borrowed for the call, and without waiting
            // `GetOverlappedResult` only reads the `OVERLAPPED`.
            val r = GetOverlappedResult(this.handle.raw(), Op.overlapped(NonNull.from(op).asPtr()), localStorageL214C8, 0)
            return if (r == 0) {
                Result.Err<Int, Error>(Error.lastOsError())
            } else {
                Result.Ok<Int, Error>(localStorageL214C8.read())
            }
        }
    }

    /**
     * Cancels the operation `opId`, if it's still in flight.
     *
     * Called with `Io` locked, for an operation it tracks as in flight, so
     * its `Op` isn't freed or reused meanwhile.
     */
    public open fun cancel(opId: OpId) {
        // `Op` and `Overlapped` are `repr(C)` and start with the `OVERLAPPED`.
        val overlapped = opId.value.asPtr().cast()
        // SAFETY: `CancelIoEx` uses the pointer to find the operation to
        // cancel. Even so, it points to a live `OVERLAPPED`, see above.
        if (CancelIoEx(this.handle.raw(), overlapped) == 0) {
            val err = Error.lastOsError()
            // `ERROR_NOT_FOUND` means it already completed, then there's
            // nothing to cancel.
            if (err.rawOsError() != ERROR_NOT_FOUND.toInt()) {
                log(error, "error cancelling named pipe operation: {err}")
            }
        }
    }

    public companion object {
        public operator fun invoke(
            event: Overlapped,
            handle: Handle,
            io: Mutex<Io>,
            maxReadSize: Int,
        ): Inner = Inner(
            event = event,
            handle = handle,
            ioCtorArg = io,
            maxReadSize = maxReadSize,
        )

        /**
         * Schedules a read to happen in the background, executing an overlapped
         * operation, unless a read is in flight, done or failed already, or the
         * pipe isn't registered.
         *
         * Returns `false` only if the pipe isn't connected (`ERROR_PIPE_LISTENING`),
         * then no read is scheduled. A read that fails otherwise makes the pipe
         * readable, to hand out the error.
         */
        public fun scheduleRead(me: Inner, io: Io, events: Vec<Event, Global>?): Boolean {
            // Check to see if a read is already scheduled/completed
            if (
                !when (io.read) {
                    ReadState.Idle -> true
                    else -> false
                }
            ) {
                return true
            }
            // Not registered: the read's event would never come, so `postRegister`
            // starts it once registered. Meanwhile, after handing out data or an
            // error left from before, the next read returns `NotFound`.
            if (io.token == null) {
                return true
            }
            val len = io.readSize
            val op = io.op()
            op.buf.reserveExact(len)
            // SAFETY: `readOverlapped` returns `Ok` only if it submitted the read,
            // `readDone` takes the `Op` back. The `Op` is only used for its
            // pointers, before submitting. The kernel owns the `Op`, and so its
            // buffer of at least `len` bytes, until the read completes.
            val res =
                io.submit(op, me, ::readDone, { op1 ->
                    me.readOverlapped(op1.buf.asMutPtr(), len, Op.overlapped(op1))
                })
            return when {
                res is Result.Ok -> {
                    val opId = res.okValue()
                    io.read = ReadState.InFlight(opId)
                    true
                }
                // If ERROR_PIPE_LISTENING happens then it's not a real read error,
                // we just need to wait for a connect.
                res is Result.Err && res.errValue().rawOsError() == ERROR_PIPE_LISTENING.toInt() -> false
                // If some other error happened, though, we're now readable to give
                // out the error.
                res is Result.Err -> {
                    val e = res.errValue()
                    io.read = ReadState.Failed(e)
                    io.notifyReadable(me, events)
                    true
                }
                else -> error("unreachable")
            }
        }

        /**
         * Schedules a write of the `op`s buffer from `pos` onward to happen in
         * the background, executing an overlapped operation.
         */
        public fun scheduleWrite(me: Inner, io: Io, op: Op, pos: Int): Result<Unit, Error> {
            // SAFETY: `writeOverlapped` returns `Ok` only if it submitted the
            // write, `writeDone` takes the `Op` back. The `Op` is only used for its
            // pointers, before submitting. The kernel owns the `Op`, and so its
            // buffer, until the write completes.
            val opId =
                when (val tryResult = io.submit(op, me, ::writeDone, { op1 ->
                    val buf = op1.buf
                    me.writeOverlapped(buf.asPtr().add(pos), buf.len() - pos, Op.overlapped(op1))
                })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue()) }
            io.write = WriteState.InFlight(opId, pos)
            return Result.Ok<Unit, Error>(Unit)
        }

        /**
         * Starts reading, and announces what's ready, once the pipe is registered
         * or connected.
         *
         * A read is always kept in flight, as its completion is what makes the
         * pipe readable. So this starts one, unless there is one already.
         */
        public fun postRegister(me: Inner, io: Io, events: Vec<Event, Global>?) {
            // Data or an error read while not registered, its event went nowhere.
            val readable =
                when (io.read) {
                    is ReadState.Ready -> true
                    is ReadState.Failed -> true
                    else -> false
                }
            // Not connected yet: nothing is readable or writable until a client
            // connects, then `connectDone` calls this again.
            if (!Inner.scheduleRead(me, io, events)) {
                return
            }
            if (readable) {
                io.notifyReadable(me, events)
            }
            // Also when a write failed, so its error gets handed out. A write in
            // flight makes the pipe writable once it's done.
            if (
                !when (io.write) {
                    is WriteState.InFlight -> true
                    else -> false
                }
            ) {
                io.notifyWritable(me, events)
            }
        }
    }
}

/**
 * Whether `ConnectNamedPipe` failed because a client is connected already.
 */
internal fun isConnected(err: Error): Boolean =
    when (err.rawOsError().map({ e -> e.toUInt() })) {
        // Connected before we waited for it, possibly gone already.
        ErrorPipeConnected, ErrorNoData -> true
        else -> false
    }

/**
 * An overlapped operation: the `OVERLAPPED` the kernel completes, and the
 * buffer it reads into or writes from.
 *
 * While the operation is in flight the kernel owns its `Op`. `Io.submit`
 * hands it over with `Holder.leak` right before the syscall, and the
 * completion callback takes it back with `Holder.fromRaw` (`Op.complete`).
 * An operation that isn't submitted gets no completion, so `Io.submit` takes
 * its `Op` back right away.
 *
 * Every operation has its own `Op`, so a completion always knows which
 * operation it's for. One that's no longer wanted, say after a `disconnect`,
 * is cancelled and forgotten, and its completion only frees its `Op`.
 *
 * # Notes
 *
 * `overlapped` must be the first field: the selector reads the callback from,
 * and the callbacks find the `Op` by, the `OVERLAPPED` pointer.
 */
public open class Op internal constructor(
    public var overlapped: Overlapped,
    /**
     * Keeps the pipe alive while the kernel owns the `Op`, `None` otherwise.
     */
    public var pipe: Inner?,
    bufCtorArg: Vec<UByte, Global>,
) {
    public var buf: Vec<UByte, Global> = bufCtorArg
        internal set

    /**
     * The address of the `Op`, which doesn't change as an `Op` only lives in
     * a `Holder`.
     */
    public open fun id(): OpId = OpId(NonNull.from(this))

    public companion object {
        public operator fun invoke(
            overlapped: Overlapped,
            pipe: Inner?,
            buf: Vec<UByte, Global>,
        ): Op = Op(
            overlapped = overlapped,
            pipe = pipe,
            bufCtorArg = buf,
        )

        public fun new(): Op = Op(overlapped = Overlapped.new(::readDone), pipe = null, buf = Vec.new<UByte>(PrimitiveLayouts.U8))

        /**
         * Returns the `OVERLAPPED` of `op`, without dereferencing it.
         */
        public fun overlapped(op: MutPtr): MutPtr {
            // Both `Op` and `Overlapped` are `repr(C)` and start with it.
            return op.cast()
        }

        /**
         * Takes back the `Op` of a completed operation, and the pipe it kept
         * alive.
         *
         * # Unsafety
         *
         * `overlapped` must be from the completion of an operation started by
         * `Io.submit`. Afterwards only access the `Op` through the returned
         * `Holder`, not `overlapped`. The `overlapped` pointer is invalidated.
         */
        public fun complete(overlapped: MutPtr): Pair<Op, Inner> {
            val op = Box.fromRaw(overlapped.cast())
            val pipe = (op.pipe.also { op.pipe = null } ?: error("operation in flight without its pipe"))
            return Pair(op, pipe)
        }
    }
}

/**
 * Size of reads until the caller's buffer size is known. Also the minimum
 * read size, so that small reads (e.g. of a length prefix) don't turn into
 * small reads from the pipe.
 */
public val DEFAULT_READ_SIZE: Int = 4 * 1024

/**
 * Maximum read size, the pipe buffer size `NamedPipe.new` uses. Limits the
 * memory held by the read that is always pending. Only used for pipes: other
 * handles, such as serial ports, can wait for the whole buffer to fill before
 * a read completes, so a larger read delays the data.
 */
public val MAX_READ_SIZE: Int = 64 * 1024

/**
 * Identifies an operation in flight, without owning its `Op`.
 */
public open class OpId internal constructor(
    valueCtorArg: NonNull,
) {
    public var value: NonNull = valueCtorArg
        internal set

    public var field0: NonNull
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): OpId = OpId(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OpId) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    // SAFETY: an `OpId` is only compared and passed to `CancelIoEx`, never
    // dereferenced.

    public companion object {
        public operator fun invoke(
            value: NonNull,
        ): OpId = OpId(
            valueCtorArg = value,
        )
    }
}

/**
 * Number of idle `Op`s kept for reuse, so operations don't allocate.
 */
public val SPARE_OPS: Int = 2

/**
 * Largest buffer an idle `Op` keeps, so a pipe doesn't hold on to the memory of a
 * large write. Writes larger than this allocate their buffer every time.
 */
public val MAX_IDLE_BUF_SIZE: Int = 1024 * 1024

/**
 * The state of a pipe, behind `Inner.io`.
 *
 * Operations are submitted, and `Io` is changed, only with it locked. A
 * completion first takes back its `Op` and the pipe reference it holds, then
 * locks `Io` before it compares the operation, changes any state or recycles
 * the `Op`. So while it's locked, an `Op` that `Io` tracks as in flight isn't
 * freed or reused, which is what lets `disconnect` and `drop` cancel and
 * forget operations.
 */
public open class Io(
    // Uniquely identifies the selector associated with this named pipe
    public var cp: CompletionPort?,
    // Token used to identify events
    public var token: Token?,
    // The connect in flight, if any
    public var connect: OpId?,
    public var connectError: Error?,
    public var read: ReadState,
    // Size of the next read, from the length of the caller's last read buffer
    public var readSize: Int,
    public var write: WriteState,
    public var spare: MutableList<Op>,
) {
    /**
     * Returns an idle `Op`, reusing a spare one if possible.
     */
    public open fun op(): Op {
        // The last one kept, which is the most likely to have a buffer.
        return ArrayDeque(this.spare).asReversed().firstNotNullOfOrNull(Option::take)
            .unwrapOrElse(Op::new)
    }

    /**
     * Keeps the idle `op` for reuse, if there's room.
     */
    public open fun recycle(op: Op) {
        when (val matchVal = this.spare.find({ spare -> spare.isNone() })) {
            null -> {}
            else -> {
                val spare = matchVal
                if (op.buf.capacity() > MAX_IDLE_BUF_SIZE) {
                    op.buf = Vec.new<UByte>(PrimitiveLayouts.U8)
                } else {
                    op.buf.clear()
                }
                spare = op
            }
        }
    }

    /**
     * Hands `op` to the kernel and submits an operation with `start`.
     *
     * If `start` returns `Ok` the operation is in flight, until its completion
     * calls `done`, which takes `op` back. Otherwise `op` is recycled.
     *
     * # Unsafety
     *
     * `start` must return `Ok` if, and only if, it submitted an operation on
     * this pipe using the `OVERLAPPED` of the `Op` it's given, so that exactly
     * one completion for it is queued to the pipe's completion port. On `Err`
     * nothing may still access the `Op`. `start` must not access the `Op` once
     * the operation is submitted, as its completion may already be handled on
     * another thread.
     *
     * `done` must take the `Op` back with `Op.complete`, exactly once.
     */
    public open fun submit(op: Op, pipe: Inner, done: FnCallback, start: (MutPtr) -> Result<Unit, Error>): Result<OpId, Error> {
        // Owning the `Holder` means the `Op` is idle: in flight it has no `Holder`.
        check(op.pipe == null) { "submitting an `Op` in flight" }
        op.overlapped.callback = done
        op.pipe = pipe.clone()
        // Taken before submitting, as afterwards the completion may already
        // own the `Op`. The pointer is also the `OpId`.
        val op1 = NonNull.from(Box.leak(Box.new(op)))
        return run {
            val matchVal = start(op1.asPtr())
            when (matchVal) { is Result.Ok<*, *> -> {
                Result.Ok<OpId, Error>(OpId(op1))
            }; is Result.Err<*, *> -> {
                val e = matchVal.errValue()
                // Not submitted, so nothing else takes it back.
                var op2 = Box.fromRaw(op1.asPtr())
                op2.pipe = null
                this.recycle(op2)
                Result.Err<OpId, Error>(e)
            } }
        }
    }

    public open fun checkAssociation(registry: Registry, required: Boolean): Result<Unit, Error> =
        run {
            val matchVal = this.cp
            when {
                matchVal != null && !registry.selector().samePort(matchVal) -> Result.Err<Unit, Error>(Error.new(ErrorKind.AlreadyExists, "I/O source already registered with a different `Registry`"))
                matchVal == null && required -> Result.Err<Unit, Error>(notRegistered())
                else -> Result.Ok<Unit, Error>(Unit)
            }
        }

    public open fun notifyReadable(me: Inner, events: Vec<Event, Global>?) {
        when (val matchVal = this.token) {
            null -> {}
            else -> {
                val token = matchVal
                val ev = Event.new(token)
                ev.setReadable()
                if (events != null) {
                    val events1 = events
                    events1.push(ev)
                } else {
                    this.scheduleEvent(me, ev)
                }
            }
        }
    }

    public open fun notifyWritable(me: Inner, events: Vec<Event, Global>?) {
        when (val matchVal = this.token) {
            null -> {}
            else -> {
                val token = matchVal
                val ev = Event.new(token)
                ev.setWritable()
                if (events != null) {
                    val events1 = events
                    events1.push(ev)
                } else {
                    this.scheduleEvent(me, ev)
                }
            }
        }
    }

    public open fun scheduleEvent(me: Inner, event: Event) {
        // Alter the token so that the selector will identify the IOCP event as
        // one for a named pipe. This will be reversed in `eventDone`
        //
        // `data` for named pipes is an auto-incrementing counter. Because
        // `data` is `ULong` we do not risk losing the most-significant bit
        // (unless a user creates 2^62 named pipes during the scope of the
        // process).
        event.data = event.data shl 1
        event.data += 1uL
        // The event holds a reference to `Inner` until `eventDone` takes it
        // back. `event` is the first field of `Inner`, so the pointer to
        // `Inner` points to its `OVERLAPPED` as well.
        val overlapped = mutPtrFromRustCast(Arc.intoRaw(me.clone()))
        val completionStatus = event.toCompletionStatusWithOverlapped(overlapped)
        if (
            this.cp!!
                .post(completionStatus)
                .isErr()
        ) {
            // SAFETY: not posted, so `eventDone` doesn't take it back.
            drop(Arc.fromRaw(ConstPtr(overlapped.rawAddress, overlapped.rawMeta)))
        }
    }

    public companion object
}

public sealed class ReadState {
    /**
     * Not reading: not connected or registered yet, or the read is cancelled.
     */
    public data object Idle : ReadState()

    /**
     * A read is in flight.
     */
    public data class InFlight(
        public var value: OpId,
    ) : ReadState()

    /**
     * Data read into the `Op`s buffer, of which the bytes from the position
     * onward aren't handed out yet.
     */
    public data class Ready(
        public var field0: Op,
        public var field1: Int,
    ) : ReadState()

    /**
     * The read failed, the error isn't handed out yet.
     */
    public data class Failed(
        public var value: Error,
    ) : ReadState()
}

public sealed class WriteState {
    /**
     * Ready for a write.
     */
    public data object Idle : WriteState()

    /**
     * A write is in flight, of the `Op`s buffer from the position onward.
     */
    public data class InFlight(
        public var field0: OpId,
        public var field1: Int,
    ) : WriteState()

    /**
     * The write failed, the error isn't handed out yet.
     */
    public data class Failed(
        public var value: Error,
    ) : WriteState()
}

// Odd tokens are for named pipes
public val NEXT_TOKEN: AtomicUsize = AtomicUsize.new(1)

internal fun wouldBlock(): Error = Error.from(ErrorKind.WouldBlock)

internal fun notRegistered(): Error = Error.new(ErrorKind.NotFound, "I/O source not registered with `Registry`")

internal fun connectDone(status: OverlappedEntry, events: Vec<Event, Global>?) {
    val status1 = CompletionStatus.fromEntry(status)
    // SAFETY: connects are started by `Io.submit`.
    var (op, me) = Op.complete(status1.overlapped())
    val io = me.io.lock()
    if ((io).deref().connect != op.id()) {
        // Cancelled by `disconnect`, or by dropping the pipe.
        io.deref().recycle(op)
        return
    }
    (io).deref().connect = null
    // Stash away our connect error if one happened
    check(status1.bytesTransferred() == 0)
    when (val matchVal = me.result(op)) {
        is Result.Err -> {
            val e = matchVal.errValue()
            (io).deref().connectError = e
        }
        else -> {}
    }
    io.deref().recycle(op)
    // We essentially just finished a registration, so kick off a
    // read and register write readiness.
    Inner.postRegister(me, io.deref(), events)
}

internal fun readDone(status: OverlappedEntry, events: Vec<Event, Global>?) {
    val status1 = CompletionStatus.fromEntry(status)
    // SAFETY: reads are started by `Io.submit`.
    var (op, me) = Op.complete(status1.overlapped())
    val io = me.io.lock()
    if (
        !run {
            val matchVal = (io).deref().read
            when {
                matchVal is ReadState.InFlight && matchVal.value == op.id() -> true
                else -> false
            }
        }
    ) {
        // Cancelled by `disconnect`, or by dropping the pipe.
        io.deref().recycle(op)
        return
    }
    (io).deref().read = run {
        val matchVal1 = me.result(op)
        when {
            matchVal1 is Result.Ok -> {
                val n = matchVal1.okValue()
                check(status1.bytesTransferred().toInt() == n)
                // SAFETY: the kernel read `n` bytes into the buffer, at most its
                // capacity.
                op.buf.setLen(n)
                ReadState.Ready(op, 0)
            }
            // This is non-fatal. The buffer was simply too small for the entire message.
            // Deliver the bytes we got, and if the caller wants to read the rest of the
            // message, they can initiate another read.
            matchVal1 is Result.Err && matchVal1.errValue().rawOsError() == ERROR_MORE_DATA.toInt() -> {
                // SAFETY: as above.
                op.buf.setLen(status1.bytesTransferred().toInt())
                ReadState.Ready(op, 0)
            }
            matchVal1 is Result.Err -> {
                val e = matchVal1.errValue()
                check(status1.bytesTransferred() == 0)
                io.deref().recycle(op)
                ReadState.Failed(e)
            }
            else -> error("unreachable")
        }
    }
    // Flag our readiness that we've got data.
    io.deref().notifyReadable(me, events)
}

internal fun writeDone(status: OverlappedEntry, events: Vec<Event, Global>?) {
    val status1 = CompletionStatus.fromEntry(status)
    // SAFETY: writes are started by `Io.submit`.
    var (op, me) = Op.complete(status1.overlapped())
    val io = me.io.lock()
    val pos1 =
        run {
            val matchVal = (io).deref().write
            when {
                matchVal is WriteState.InFlight && matchVal.field0 == op.id() -> {
                    val (_, pos) = matchVal
                    pos
                }
                // Cancelled by `disconnect`.
                else -> {
                    io.deref().recycle(op)
                    return
                }
            }
        }
    (io).deref().write = WriteState.Idle
    // If we wrote the entire buffer then we're writable again and otherwise we
    // schedule another write.
    run {
        val matchVal1 = me.result(op)
        when (matchVal1) { is Result.Ok<*, *> -> {
            val n = matchVal1.okValue()
            check(status1.bytesTransferred().toInt() == n)
            val pos2 = pos1 + n
            if (pos2 == op.buf.len()) {
                // All written.
                io.deref().recycle(op)
                io.deref().notifyWritable(me, events)
            } else if (n == 0) {
                // Nothing written, say to a full `PIPE_NOWAIT` pipe. Writing the
                // rest again would do the same, forever.
                io.deref().recycle(op)
                (io).deref().write = WriteState.Failed(Error.from(ErrorKind.WriteZero))
                io.deref().notifyWritable(me, events)
            } else {
                // A short write, write the rest.
                val res = Inner.scheduleWrite(me, io.deref(), op, pos2)
                if (res is Result.Err) {
                    val e = res.errValue()
                    (io).deref().write = WriteState.Failed(e)
                    io.deref().notifyWritable(me, events)
                }
            }
        }; is Result.Err<*, *> -> {
            val e1 = matchVal1.errValue()
            check(status1.bytesTransferred() == 0)
            io.deref().recycle(op)
            (io).deref().write = WriteState.Failed(e1)
            io.deref().notifyWritable(me, events)
        } }
    }
}

internal fun eventDone(status: OverlappedEntry, events: Vec<Event, Global>?) {
    val status1 = CompletionStatus.fromEntry(status)
    // SAFETY: the reference `Io.scheduleEvent` posted along with the event.
    val me = Arc.fromRaw(constPtrFromRustCast(status1.overlapped()))
    val io = me.io.lock().unwrap()
    // Make sure the I/O handle is still registered with the selector
    if (io.token != null) {
        // This method is also called during `Selector.drop` to perform
        // cleanup. In this case, `events` is `None` and we don't need to track
        // the event.
        if (events != null) {
            val events1 = events
            val ev = Event.fromCompletionStatus(status1)
            // Reverse the `.data` alteration done in `scheduleEvent`. This
            // alteration was done so the selector recognized the event as one from
            // a named pipe.
            ev.data = ev.data shr 1
            events1.push(ev)
        }
    }
}
