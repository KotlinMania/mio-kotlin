// port-lint: tests tests/win_named_pipe.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.mio.winnamedpipe

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Poll
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.sys.windows.event.Events
import io.github.kotlinmania.mio.sys.windows.namedpipe.NamedPipe
import io.github.kotlinmania.mio.sys.windows.waker.Waker
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.winnamedpipe.util.ExpectEvent
import io.github.kotlinmania.mio.winnamedpipe.util.assertWouldBlock
import io.github.kotlinmania.mio.winnamedpipe.util.expectEvents
import io.github.kotlinmania.rand.random
import io.github.kotlinmania.rand.randomRange
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSliceMut
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.forget
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.ops.deref.Receiver
import io.github.kotlinmania.rustlang.core.panic.resumeUnwind
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.splitAtMut
import io.github.kotlinmania.rustlang.core.ptr.mutptr.write
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.slice.splitAtMut
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering.Relaxed
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.ffi.OsStr
import io.github.kotlinmania.rustlang.std.fs.File
import io.github.kotlinmania.rustlang.std.fs.OpenOptions
import io.github.kotlinmania.rustlang.std.sync.mpsc.RecvTimeoutError
import io.github.kotlinmania.rustlang.std.sync.mpsc.Sender
import io.github.kotlinmania.rustlang.std.sync.mpsc.channel
import io.github.kotlinmania.rustlang.std.thread.functions.panicking
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.rustlang.std.thread.joinhandle.JoinHandle
import io.github.kotlinmania.rustlang.std.time.Instant
import io.github.kotlinmania.windowssys.win32.foundation.CloseHandle
import io.github.kotlinmania.windowssys.win32.foundation.GetHandleInformation
import io.github.kotlinmania.windowssys.win32.system.io.CreateIoCompletionPort
import io.github.kotlinmania.windowssys.win32.system.pipes.CreateNamedPipeW
import io.github.kotlinmania.windowssys.win32.system.pipes.SetNamedPipeHandleState
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_ACCESS_DENIED
import io.github.kotlinmania.windowssys.windows.win32.foundation.ERROR_NO_DATA
import io.github.kotlinmania.windowssys.windows.win32.foundation.INVALID_HANDLE_VALUE
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_FLAG_FIRST_PIPE_INSTANCE
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.FILE_FLAG_OVERLAPPED
import io.github.kotlinmania.windowssys.windows.win32.storage.filesystem.PIPE_ACCESS_DUPLEX
import io.github.kotlinmania.windowssys.windows.win32.system.pipes.PIPE_NOWAIT
import io.github.kotlinmania.windowssys.windows.win32.system.pipes.PIPE_READMODE_MESSAGE
import io.github.kotlinmania.windowssys.windows.win32.system.pipes.PIPE_TYPE_MESSAGE
import io.github.kotlinmania.windowssys.windows.win32.system.pipes.PIPE_UNLIMITED_INSTANCES

public fun interface RaceRoundCallback {
    public operator fun invoke(arg0: Registry, arg1: Driver)
}

public fun interface FnCallback {
    public operator fun invoke(): Pair<NamedPipe, RustAllocString>
}

internal fun assertKinds() {
    fun <T> assertSend() {}
    fun <T> assertSync() {}
    assertSend<NamedPipe>()
    assertSync<NamedPipe>()
}

internal fun server(): Pair<NamedPipe, RustAllocString> {
    val num: ULong = random()
    val name = RustAllocString.from("\\\\.\\pipe\\my-pipe-$num")
    val pipe =
        run {
            val matchVal = NamedPipe.new(name)
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("NamedPipe :: new (& name)" + " failed with " + e1)
            } }
        }
    return Pair(pipe, name)
}

internal fun client(name: String): NamedPipe {
    val opts = OpenOptions.new()
    opts.read(true).write(true).customFlags(FILE_FLAG_OVERLAPPED)
    val file =
        run {
            val matchVal = opts.open(name)
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("opts . open (name)" + " failed with " + e1)
            } }
        }
    return NamedPipe.fromRawHandle(file.intoRawHandle())
}

internal fun pipe(): Pair<NamedPipe, NamedPipe> {
    val (pipe, name) = server()
    return Pair(pipe, client(name.asStr()))
}

/**
 * Like `server`, but in message mode.
 */
internal fun messageServer(): Pair<NamedPipe, RustAllocString> {
    val num: ULong = random()
    val name = RustAllocString.from("\\\\.\\pipe\\my-pipe-$num")
    val wide: Vec<UShort, Global> =
        Vec.from((OsStr
            .new(name.asStr())
            .encodeWide()
            .chain(0)).toList(), PrimitiveLayouts.U16)
    val handle = CreateNamedPipeW(wide.asPtr(), PIPE_ACCESS_DUPLEX or FILE_FLAG_FIRST_PIPE_INSTANCE or FILE_FLAG_OVERLAPPED, PIPE_TYPE_MESSAGE or PIPE_READMODE_MESSAGE, PIPE_UNLIMITED_INSTANCES, 65536, 65536, 0, ConstPtr(0L))
    check(handle != INVALID_HANDLE_VALUE) { "${Error.lastOsError()}" }
    val pipe = NamedPipe.fromRawHandle(handle)
    return Pair(pipe, name)
}

/**
 * Calls `read` until it returns data, polling while it would block.
 */
internal fun readWhenReady(poll: Poll, read: () -> Result<Int, Error>): Int {
    val events = Events.withCapacity(16)
    val timeout = Instant.now() + Duration.fromSecs(10uL)
    while (true) {
        run {
            val matchVal = read()
            when {
                matchVal is Result.Ok && matchVal.okValue() == 0 -> error("unexpected EOF")
                matchVal is Result.Ok -> {
                    val n = matchVal.okValue()
                    return n
                }
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                    val e = matchVal.errValue()
                    run {
                        val matchVal1 = poll.poll(events, Duration.fromMillis(100uL))
                        when (matchVal1) { is Result.Ok<*, *> -> {
                            val e1 = matchVal1.okValue()
                            e1
                        }; is Result.Err<*, *> -> {
                            val e2 = matchVal1.errValue()
                            error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e2)
                        } }
                    }
                }
                matchVal is Result.Err -> {
                    val e3 = matchVal.errValue()
                    error("unexpected error: $e3")
                }
                else -> error("unreachable")
            }
        }
        check(Instant.now() < timeout) { "no data to read" }
    }
}

public val WAKE: Token = Token(1)

/**
 * Polls on a dedicated thread, blocking until a completion or wake-up arrives.
 * A separate peer thread disconnects clients, so polling can race with both
 * the disconnect and the submission, rather than waiting for the close to return.
 */
public open class Driver internal constructor(
    clientsCtorArg: Sender<Pair<File, Vec<UByte, Global>>>?,
    public var waker: Waker,
    wakesCtorArg: Receiver<Unit>,
    public var stop: AtomicBool,
    threadCtorArg: JoinHandle<Unit>?,
    peerCtorArg: JoinHandle<Unit>?,
) : AutoCloseable {
    public var clients: Sender<Pair<File, Vec<UByte, Global>>>? = clientsCtorArg
        internal set

    public var wakes: Receiver<Unit> = wakesCtorArg
        internal set

    public var thread: JoinHandle<Unit>? = threadCtorArg
        internal set

    public var peer: JoinHandle<Unit>? = peerCtorArg
        internal set

    override fun close() {
        this.drop()
    }

    public open fun disconnect(client: File, after: Vec<UByte, Global>) {
        check(this.clients!!
            .send(Pair(client, after))
            .isOk()) { "peer thread panicked" }
    }

    /**
     * Waits until everything queued so far has been handled: the wake-up is
     * queued after it.
     */
    public open fun sync() {
        check(!this.peer!!.isFinished()) { "peer thread panicked" }
        run {
            val matchVal = this.waker.wake()
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("self . waker . wake ()" + " failed with " + e1)
            } }
        }
        run {
            val matchVal1 = this.wakes.recvTimeout(Duration.fromSecs(10uL))
            when {
                matchVal1 is Result.Ok -> {}
                matchVal1 is Result.Err && matchVal1.errValue() == RecvTimeoutError.Timeout -> error("poll thread stuck")
                matchVal1 is Result.Err && matchVal1.errValue() == RecvTimeoutError.Disconnected -> error("poll thread panicked")
                else -> error("unreachable")
            }
        }
    }

    public open fun drop() {
        drop(this.clients.also { this.clients = null })
        this.stop.store(true, Relaxed)
        this.waker.wake()
        // If the test is already failing don't wait, the thread may be stuck in
        // broken code.
        if (!panicking()) {
            for (thread in listOf((this.peer.also { this.peer = null })!!, (this.thread.also { this.thread = null })!!)) {
                when (val matchVal = thread.join()) {
                    is Result.Err -> {
                        val err = matchVal.errValue()
                        resumeUnwind(err)
                    }
                    else -> {}
                }
            }
        }
    }

    public companion object {
        public operator fun invoke(
            clients: Sender<Pair<File, Vec<UByte, Global>>>?,
            waker: Waker,
            wakes: Receiver<Unit>,
            stop: AtomicBool,
            thread: JoinHandle<Unit>?,
            peer: JoinHandle<Unit>?,
        ): Driver = Driver(
            clientsCtorArg = clients,
            waker = waker,
            wakesCtorArg = wakes,
            stop = stop,
            threadCtorArg = thread,
            peerCtorArg = peer,
        )

        public fun new(poll: Poll): Driver {
            val waker =
                run {
                    val matchVal = Waker.new(poll.registry(), WAKE)
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val e = matchVal.okValue()
                        e
                    }; is Result.Err<*, *> -> {
                        val e1 = matchVal.errValue()
                        error("Waker :: new (poll . registry () , WAKE)" + " failed with " + e1)
                    } }
                }
            val (clients, rx) = channel<Pair<File, Vec<UByte, Global>>>()
            val peer =
                spawn({
                    for ((client, after) in rx) {
                        run {
                            val matchVal1 = client.writeAll(after)
                            when (matchVal1) { is Result.Ok<*, *> -> {
                                val e2 = matchVal1.okValue()
                                e2
                            }; is Result.Err<*, *> -> {
                                val e3 = matchVal1.errValue()
                                error("client . write_all (& after)" + " failed with " + e3)
                            } }
                        }
                        drop(client)
                    }
                })
            val (done, wakes) = channel()
            val stop = AtomicBool.new(false)
            val stopped = stop.clone()
            val thread =
                spawn({
                    var events = Events.withCapacity(16)
                    while (!stopped.load(Relaxed)) {
                        run {
                            val matchVal1 = poll.poll(events, null)
                            when (matchVal1) { is Result.Ok<*, *> -> {
                                val e2 = matchVal1.okValue()
                                e2
                            }; is Result.Err<*, *> -> {
                                val e3 = matchVal1.errValue()
                                error("poll . poll (& mut events , None)" + " failed with " + e3)
                            } }
                        }
                        for (event in events) {
                            if (event.token() == WAKE) {
                                done.send(Unit)
                            }
                        }
                    }
                })
            return Driver(clients = clients, waker = waker, wakes = wakes, stop = stop, thread = thread, peer = peer)
        }
    }
}

/**
 * Runs `round` on three threads, each with its own driver, until `budget`
 * runs out. The races need some contention, parallel rounds provide it.
 */
internal fun race(budget: Duration, round: RaceRoundCallback) {
    val threads =
        (0 until 3).map({
            spawn({
                val poll =
                    run {
                        val matchVal = Poll.new()
                        when (matchVal) { is Result.Ok<*, *> -> {
                            val e = matchVal.okValue()
                            e
                        }; is Result.Err<*, *> -> {
                            val e1 = matchVal.errValue()
                            error("Poll :: new ()" + " failed with " + e1)
                        } }
                    }
                val registry =
                    run {
                        val matchVal1 = poll.registry().tryClone()
                        when (matchVal1) { is Result.Ok<*, *> -> {
                            val e2 = matchVal1.okValue()
                            e2
                        }; is Result.Err<*, *> -> {
                            val e3 = matchVal1.errValue()
                            error("poll . registry () . try_clone ()" + " failed with " + e3)
                        } }
                    }
                val driver = Driver.new(poll)
                val deadline = Instant.now() + budget
                while (Instant.now() < deadline) {
                    round(registry, driver)
                }
            })
        })
            .collect()
    for (thread in threads) {
        when (val matchVal = thread.join()) {
            is Result.Err -> {
                val err = matchVal.errValue()
                resumeUnwind(err)
            }
            else -> {}
        }
    }
}

internal fun blockingClient(name: String): File =
    run {
        val matchVal = OpenOptions
        .new()
        .read(true)
        .write(true)
        .open(name)
        when (matchVal) { is Result.Ok<*, *> -> {
            val e = matchVal.okValue()
            e
        }; is Result.Err<*, *> -> {
            val e1 = matchVal.errValue()
            error("OpenOptions :: new () . read (true) . write (true) . open (name)" + " failed with " + e1)
        } }
    }

/**
 * Reads until EOF, letting `driver` catch up whenever the read would block.
 */
internal fun readToEnd(server: NamedPipe, driver: Driver): Vec<UByte, Global> {
    val timeout = Instant.now() + Duration.fromSecs(10uL)
    val buf = MutableList(8192) { 0 }
    val read = Vec.new<UByte>(PrimitiveLayouts.U8)
    while (true) {
        run {
            val matchVal = server.read(buf)
            when {
                matchVal is Result.Ok && matchVal.okValue() == 0 -> {
                    return read
                }
                matchVal is Result.Ok -> {
                    val n = matchVal.okValue()
                    read.extendFromSlice(buf[0 until n])
                }
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> driver.sync()
                matchVal is Result.Err -> {
                    val e = matchVal.errValue()
                    error("unexpected error: $e")
                }
                else -> error("unreachable")
            }
        }
        check(Instant.now() < timeout) { "EOF never delivered" }
    }
}

/**
 * Waits until the pipe `name` is gone, i.e. no reference to it leaked, calling
 * `sync` to let completions be handled. Every server is its first instance, so
 * creating it again fails while it exists.
 */
internal fun waitFreed(name: String, sync: () -> Unit) {
    val timeout = Instant.now() + Duration.fromSecs(10uL)
    while (true) {
        run {
            val matchVal = NamedPipe.new(name)
            when {
                matchVal is Result.Ok -> {
                    return
                }
                matchVal is Result.Err && matchVal.errValue().rawOsError() == ERROR_ACCESS_DENIED.toInt() -> {}
                matchVal is Result.Err -> {
                    val e = matchVal.errValue()
                    error("unexpected error: $e")
                }
                else -> error("unreachable")
            }
        }
        check(Instant.now() < timeout) { "pipe leaked" }
        sync()
    }
}

/**
 * Reads until EOF, polling whenever the read would block.
 */
internal fun readToEof(pipe: NamedPipe, poll: Poll, events: Events): Vec<UByte, Global> {
    val timeout = Instant.now() + Duration.fromSecs(10uL)
    val buf = MutableList(8192) { 0 }
    val read = Vec.new<UByte>(PrimitiveLayouts.U8)
    while (true) {
        run {
            val matchVal = pipe.read(buf)
            when {
                matchVal is Result.Ok && matchVal.okValue() == 0 -> {
                    return read
                }
                matchVal is Result.Ok -> {
                    val n = matchVal.okValue()
                    read.extendFromSlice(buf[0 until n])
                }
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                    val e = matchVal.errValue()
                    run {
                        val matchVal1 = poll.poll(events, Duration.fromMillis(100uL))
                        when (matchVal1) { is Result.Ok<*, *> -> {
                            val e1 = matchVal1.okValue()
                            e1
                        }; is Result.Err<*, *> -> {
                            val e2 = matchVal1.errValue()
                            error("poll . poll (events , Some (Duration :: from_millis (100)))" + " failed with " + e2)
                        } }
                    }
                }
                matchVal is Result.Err -> {
                    val e3 = matchVal.errValue()
                    error("unexpected error: $e3")
                }
                else -> error("unreachable")
            }
        }
        check(Instant.now() < timeout) { "EOF never delivered" }
    }
}

/**
 * Reads the first data that arrives, polling whenever the read would block.
 */
internal fun readSome(pipe: NamedPipe, poll: Poll, events: Events): Vec<UByte, Global> {
    val timeout = Instant.now() + Duration.fromSecs(10uL)
    val buf = MutableList(8192) { 0 }
    while (true) {
        run {
            val matchVal = pipe.read(buf)
            when {
                matchVal is Result.Ok && matchVal.okValue() == 0 -> error("unexpected EOF")
                matchVal is Result.Ok -> {
                    val n = matchVal.okValue()
                    return Vec.from(buf[0 until n])
                }
                matchVal is Result.Err && matchVal.errValue().kind() == ErrorKind.WouldBlock -> {
                    val e = matchVal.errValue()
                    run {
                        val matchVal1 = poll.poll(events, Duration.fromMillis(100uL))
                        when (matchVal1) { is Result.Ok<*, *> -> {
                            val e1 = matchVal1.okValue()
                            e1
                        }; is Result.Err<*, *> -> {
                            val e2 = matchVal1.errValue()
                            error("poll . poll (events , Some (Duration :: from_millis (100)))" + " failed with " + e2)
                        } }
                    }
                }
                matchVal is Result.Err -> {
                    val e3 = matchVal.errValue()
                    error("unexpected error: $e3")
                }
                else -> error("unreachable")
            }
        }
        check(Instant.now() < timeout) { "data never delivered" }
    }
}

/**
 * A server registered for both readiness kinds, with nothing connected yet.
 */
internal fun registeredServer(): List<Any?> {
    var (server, name) = server()
    val poll =
        run {
            val matchVal = Poll.new()
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("Poll :: new ()" + " failed with " + e1)
            } }
        }
    run {
        val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
        when (matchVal1) { is Result.Ok<*, *> -> {
            val e2 = matchVal1.okValue()
            e2
        }; is Result.Err<*, *> -> {
            val e3 = matchVal1.errValue()
            error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
        } }
    }
    return listOf(server, name, poll, Events.withCapacity(16))
}

public class WinNamedPipeTests {
    @kotlin.test.Test
    public fun writableAfterRegister() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.WRITABLE or Interest.READABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: WRITABLE | Interest :: READABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: WRITABLE)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        val events1 = Vec.from(events.iter().toList())
        check(ArrayDeque(events1.asSlice()).any({ e8 ->
            e8.token() == Token(0) && e8.isWritable()
        }))
        check(ArrayDeque(events1.asSlice()).any({ e8 ->
            e8.token() == Token(1) && e8.isWritable()
        }))
    }

    @kotlin.test.Test
    public fun writeThenRead() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        check(run {
            val matchVal4 = client.write("1234".encodeToByteArray().map { it.toUByte() })
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client . write (b\"1234\")" + " failed with " + e9)
            } }
        } == 4)
        while (true) {
            run {
                val matchVal5 = poll.poll(events, null)
                when (matchVal5) { is Result.Ok<*, *> -> {
                    val e10 = matchVal5.okValue()
                    e10
                }; is Result.Err<*, *> -> {
                    val e11 = matchVal5.errValue()
                    error("poll . poll (& mut events , None)" + " failed with " + e11)
                } }
            }
            val events1 = Vec.from(events.iter().toList())
            when (val matchVal6 = ArrayDeque(events1.asSlice()).find({ e12 -> e12.token() == Token(0) })) {
                null -> {}
                else -> {
                    val event = matchVal6
                    if (event.isReadable()) {
                        break
                    }
                }
            }
        }
        val buf = MutableList(10) { 0 }
        check(run {
            val matchVal7 = server.read(buf)
            when (matchVal7) { is Result.Ok<*, *> -> {
                val e12 = matchVal7.okValue()
                e12
            }; is Result.Err<*, *> -> {
                val e13 = matchVal7.errValue()
                error("server . read (& mut buf)" + " failed with " + e13)
            } }
        } == 4)
        check(buf[0 until 4] == "1234".encodeToByteArray())
    }

    @kotlin.test.Test
    public fun connectBeforeClient() {
        var (server, name) = server()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal2 = poll.poll(events, Duration.new(0uL, 0u))
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . poll (& mut events , Some (Duration :: new (0 , 0)))" + " failed with " + e5)
            } }
        }
        check(events.iter().count() == 0)
        check((server
            .connect()
            .err())!!
            .kind() == ErrorKind.WouldBlock)
        val client = client(name.asStr())
        run {
            val matchVal3 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e7)
            } }
        }
        while (true) {
            run {
                val matchVal4 = poll.poll(events, null)
                when (matchVal4) { is Result.Ok<*, *> -> {
                    val e8 = matchVal4.okValue()
                    e8
                }; is Result.Err<*, *> -> {
                    val e9 = matchVal4.errValue()
                    error("poll . poll (& mut events , None)" + " failed with " + e9)
                } }
            }
            val e10 = Vec.from(events.iter().toList())
            when (val matchVal5 = ArrayDeque(e10.asSlice()).find({ e11 -> e11.token() == Token(0) })) {
                null -> {}
                else -> {
                    val event = matchVal5
                    if (event.isWritable()) {
                        break
                    }
                }
            }
        }
    }

    @kotlin.test.Test
    public fun connectAfterClient() {
        var (server, name) = server()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal2 = poll.poll(events, Duration.new(0uL, 0u))
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . poll (& mut events , Some (Duration :: new (0 , 0)))" + " failed with " + e5)
            } }
        }
        check(events.iter().count() == 0)
        val client = client(name.asStr())
        run {
            val matchVal3 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e7)
            } }
        }
        run {
            val matchVal4 = server.connect()
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("server . connect ()" + " failed with " + e9)
            } }
        }
        while (true) {
            run {
                val matchVal5 = poll.poll(events, null)
                when (matchVal5) { is Result.Ok<*, *> -> {
                    val e10 = matchVal5.okValue()
                    e10
                }; is Result.Err<*, *> -> {
                    val e11 = matchVal5.errValue()
                    error("poll . poll (& mut events , None)" + " failed with " + e11)
                } }
            }
            val e12 = Vec.from(events.iter().toList())
            when (val matchVal6 = ArrayDeque(e12.asSlice()).find({ e13 -> e13.token() == Token(0) })) {
                null -> {}
                else -> {
                    val event = matchVal6
                    if (event.isWritable()) {
                        break
                    }
                }
            }
        }
    }

    @kotlin.test.Test
    public fun writeDisconnected() {
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        var (server, client) = pipe()
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        drop(client)
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        check(events.iter().count() > 0)
        // this should not hang
        var i = 0
        while (true) {
            i += 1
            check(i < 16) { "too many iterations" }
            run {
                val matchVal4 = server.write(listOf(0u.toUByte()))
                when {
                    matchVal4 is Result.Err && matchVal4.errValue().kind() == ErrorKind.WouldBlock -> {
                        val e8 = matchVal4.errValue()
                        run {
                            val matchVal5 = poll.poll(events, null)
                            when (matchVal5) { is Result.Ok<*, *> -> {
                                val e9 = matchVal5.okValue()
                                e9
                            }; is Result.Err<*, *> -> {
                                val e10 = matchVal5.errValue()
                                error("poll . poll (& mut events , None)" + " failed with " + e10)
                            } }
                        }
                        check(events.iter().count() > 0)
                    }
                    matchVal4 is Result.Err && matchVal4.errValue().rawOsError() == ERROR_NO_DATA.toInt() -> {
                        break
                    }
                    else -> {
                        val e11 = matchVal4
                        error("$e11")
                    }
                }
            }
        }
    }

    @kotlin.test.Test
    public fun writeThenDrop() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        check(run {
            val matchVal3 = client.write("1234".encodeToByteArray().map { it.toUByte() })
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("client . write (b\"1234\")" + " failed with " + e7)
            } }
        } == 4)
        drop(client)
        val events = Events.withCapacity(128)
        while (true) {
            run {
                val matchVal4 = poll.poll(events, null)
                when (matchVal4) { is Result.Ok<*, *> -> {
                    val e8 = matchVal4.okValue()
                    e8
                }; is Result.Err<*, *> -> {
                    val e9 = matchVal4.errValue()
                    error("poll . poll (& mut events , None)" + " failed with " + e9)
                } }
            }
            val events1 = Vec.from(events.iter().toList())
            for (event in events1) {
                if (event.isReadable() && event.token() == Token(0)) {
                    break
                }
            }
        }
        val buf = MutableList(10) { 0 }
        check(run {
            val matchVal5 = server.read(buf)
            when (matchVal5) { is Result.Ok<*, *> -> {
                val e10 = matchVal5.okValue()
                e10
            }; is Result.Err<*, *> -> {
                val e11 = matchVal5.errValue()
                error("server . read (& mut buf)" + " failed with " + e11)
            } }
        } == 4)
        check(buf[0 until 4] == "1234".encodeToByteArray())
    }

    @kotlin.test.Test
    public fun connectTwice() {
        var (server, name) = server()
        val c1 = client(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(c1, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut c1 , Token (1) , Interest :: READABLE | Interest :: WRITABLE)" + " failed with " + e5)
            } }
        }
        drop(c1)
        val events = Events.withCapacity(128)
        // Don't wait for the readable event: it can be behind a writable one for
        // the same token, in the same poll.
        check(readToEof(server, poll, events).isEmpty())
        run {
            val matchVal3 = server.disconnect()
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("server . disconnect ()" + " failed with " + e7)
            } }
        }
        check((server
            .connect()
            .err())!!
            .kind() == ErrorKind.WouldBlock)
        val c2 = client(name.asStr())
        run {
            val matchVal4 = poll.registry().register(c2, Token(2), Interest.READABLE or Interest.WRITABLE)
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("poll . registry () . register (& mut c2 , Token (2) , Interest :: READABLE | Interest :: WRITABLE)" + " failed with " + e9)
            } }
        }
        while (true) {
            run {
                val matchVal5 = poll.poll(events, null)
                when (matchVal5) { is Result.Ok<*, *> -> {
                    val e10 = matchVal5.okValue()
                    e10
                }; is Result.Err<*, *> -> {
                    val e11 = matchVal5.errValue()
                    error("poll . poll (& mut events , None)" + " failed with " + e11)
                } }
            }
            val events1 = Vec.from(events.iter().toList())
            for (event in events1) {
                if (event.isWritable() && event.token() == Token(0)) {
                    break
                }
            }
        }
    }

    @kotlin.test.Test
    public fun reregisterDeregisterBeforeRegister() {
        var (pipe, _) = server()
        val poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        check(poll
            .registry()
            .reregister(pipe, Token(0), Interest.READABLE)
            .unwrapErr()
            .kind() == ErrorKind.NotFound)
        check(poll
            .registry()
            .deregister(pipe)
            .unwrapErr()
            .kind() == ErrorKind.NotFound)
    }

    @kotlin.test.Test
    public fun reregisterDeregisterDifferentPoll() {
        var (pipe, _) = server()
        val poll1 =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        val poll2 =
            run {
                val matchVal1 = Poll.new()
                when (matchVal1) { is Result.Ok<*, *> -> {
                    val e2 = matchVal1.okValue()
                    e2
                }; is Result.Err<*, *> -> {
                    val e3 = matchVal1.errValue()
                    error("Poll :: new ()" + " failed with " + e3)
                } }
            }
        run {
            val matchVal2 = poll1.registry().register(pipe, Token(0), Interest.READABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll1 . registry () . register (& mut pipe , Token (0) , Interest :: READABLE)" + " failed with " + e5)
            } }
        }
        check(poll2
            .registry()
            .reregister(pipe, Token(0), Interest.READABLE)
            .unwrapErr()
            .kind() == ErrorKind.AlreadyExists)
        check(poll2
            .registry()
            .deregister(pipe)
            .unwrapErr()
            .kind() == ErrorKind.AlreadyExists)
    }

    // Registering again announces data that's read but not handed out yet.
    @kotlin.test.Test
    public fun readableAfterRegisteringAgain() {
        var (server, name) = server()
        val client = blockingClient(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        val events = Events.withCapacity(16)
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val matchVal2 = client.writeAll("data".encodeToByteArray())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("client . write_all (b\"data\")" + " failed with " + e5)
            } }
        }
        // Readable means the data is read into the internal buffer, leave it there.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val matchVal3 = poll.registry().deregister(server)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . registry () . deregister (& mut server)" + " failed with " + e7)
            } }
        }
        run {
            val matchVal4 = poll.registry().register(server, Token(1), Interest.READABLE)
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("poll . registry () . register (& mut server , Token (1) , Interest :: READABLE)" + " failed with " + e9)
            } }
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(1), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(16) { 0 }
        check(run {
            val matchVal5 = server.read(buf)
            when (matchVal5) { is Result.Ok<*, *> -> {
                val e10 = matchVal5.okValue()
                e10
            }; is Result.Err<*, *> -> {
                val e11 = matchVal5.errValue()
                error("server . read (& mut buf)" + " failed with " + e11)
            } }
        } == 4)
        check(buf[0 until 4] == "data".encodeToByteArray())
    }

    // A failed registration leaves the pipe unregistered, so registering again
    // fails again rather than pretending it worked.
    @kotlin.test.Test
    public fun registerFailsAgainAfterFailure() {
        var (pipe, name) = server()
        // A handle can only be associated with one completion port.
        val port = CreateIoCompletionPort(INVALID_HANDLE_VALUE, MutPtr(0L), 0, 0)
        check(!port.isNull()) { "${Error.lastOsError()}" }
        val associated = CreateIoCompletionPort(pipe.asRawHandle(), port, 0, 0)
        check(!associated.isNull()) { "${Error.lastOsError()}" }
        val poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        for (unused in 0 until 2) {
            check(poll.registry().register(pipe, Token(0), Interest.READABLE).isErr())
        }
        CloseHandle(port)
    }

    // Starting I/O before registering fails, as its event would never come. A
    // connect started anyway would also keep the pipe alive.
    @kotlin.test.Test
    public fun ioBeforeRegister() {
        var (pipe, name) = server()
        val results =
            listOf(
                pipe.connect().map({ 0 }),
                pipe.read(MutableList(8) { 0u.toUByte() }),
                pipe.readVectored(mutableListOf(IoSliceMut.new(MutableList(8) { 0u.toUByte() }))),
                pipe.write("data".encodeToByteArray().map { it.toUByte() }),
                pipe.writeVectored(listOf(IoSlice.new("data".encodeToByteArray().map { it.toUByte() }))),
            )
        for (res in results) {
            when {
                res is Result.Err && res.errValue().kind() == ErrorKind.NotFound -> {}
                else -> {
                    val res1 = res
                    error("expected a `NotFound` error, got $res1")
                }
            }
        }
        drop(pipe)
        run {
            val matchVal = NamedPipe.new(name)
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("NamedPipe :: new (& name)" + " failed with " + e1)
            } }
        }
    }

    // After deregistering, I/O already in flight still would block.
    @kotlin.test.Test
    public fun ioInFlightAfterDeregister() {
        var (server, name) = server()
        blockingClient(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        val events = Events.withCapacity(16)
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Larger than the pipe's buffer, so the write stays in flight.
        val data = Vec.fromElem(0, (128 * 1024).toInt())
        check(run {
            val matchVal2 = server.write(data.asSlice())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write (& data)" + " failed with " + e5)
            } }
        } == data.len())
        run {
            val matchVal3 = poll.registry().deregister(server)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . registry () . deregister (& mut server)" + " failed with " + e7)
            } }
        }
        assertWouldBlock(server.write("next".encodeToByteArray().map { it.toUByte() }))
        // The client wrote nothing, so the read is still in flight too.
        assertWouldBlock(server.read(MutableList(8) { 0u.toUByte() }))
    }

    @kotlin.test.Test
    public fun readMessageLargerThanInternalBuffer() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        // Send message larger than the IPC kernel buffer (4096 bytes)
        val expectedMsg = Vec.fromElem(0x5u.toUByte(), 8192, PrimitiveLayouts.U8)
        check(run {
            val matchVal4 = client.write(expectedMsg.asSlice())
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client . write (& expected_msg)" + " failed with " + e9)
            } }
        } == 8192)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = UByteArray(4000) { 0u.toUByte() }
        val actualMsg = Vec.new()
        while (true) {
            run {
                val matchVal5 = server.read(buf.toMutableList())
                when {
                    matchVal5 is Result.Ok && matchVal5.okValue() == 0 -> {
                        break
                    }
                    matchVal5 is Result.Ok -> {
                        val n = matchVal5.okValue()
                        actualMsg.extendFromSlice(((buf).sliceArray(0 until n)))
                        if (actualMsg.len() >= expectedMsg.len()) {
                            break
                        }
                    }
                    matchVal5 is Result.Err && matchVal5.errValue().kind() == ErrorKind.WouldBlock -> {
                        val e10 = matchVal5.errValue()
                        run {
                            val matchVal6 = poll.poll(events, Duration.fromSecs(1uL))
                            when (matchVal6) { is Result.Ok<*, *> -> {
                                val e11 = matchVal6.okValue()
                                e11
                            }; is Result.Err<*, *> -> {
                                val e12 = matchVal6.errValue()
                                error("poll . poll (& mut events , Some (Duration :: from_secs (1)))" + " failed with " + e12)
                            } }
                        }
                    }
                    matchVal5 is Result.Err -> {
                        val e13 = matchVal5.errValue()
                        error("error reading message: $e13")
                    }
                    else -> error("unreachable")
                }
            }
        }
        check(expectedMsg == actualMsg)
    }

    @kotlin.test.Test
    public fun readWithSmallBufferProvided() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        val expectedMsg = Vec.fromElem(1u.toUByte(), 10000, PrimitiveLayouts.U8)
        check(run {
            val matchVal4 = client.write(expectedMsg.asSlice())
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client . write (& expected_msg)" + " failed with " + e9)
            } }
        } == 10000)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = UByteArray(128) { 0u.toUByte() }
        val actualMsg = Vec.new()
        while (true) {
            run {
                val matchVal5 = server.read(buf.toMutableList())
                when {
                    matchVal5 is Result.Ok && matchVal5.okValue() == 0 -> {
                        break
                    }
                    matchVal5 is Result.Ok -> {
                        val n = matchVal5.okValue()
                        actualMsg.extendFromSlice(((buf).sliceArray(0 until n)))
                        if (actualMsg.len() >= expectedMsg.len()) {
                            break
                        }
                    }
                    matchVal5 is Result.Err && matchVal5.errValue().kind() == ErrorKind.WouldBlock -> {
                        val e10 = matchVal5.errValue()
                        run {
                            val matchVal6 = poll.poll(events, Duration.fromMillis(100uL))
                            when (matchVal6) { is Result.Ok<*, *> -> {
                                val e11 = matchVal6.okValue()
                                e11
                            }; is Result.Err<*, *> -> {
                                val e12 = matchVal6.errValue()
                                error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e12)
                            } }
                        }
                    }
                    matchVal5 is Result.Err -> {
                        val e13 = matchVal5.errValue()
                        error("error reading message: $e13")
                    }
                    else -> error("unreachable")
                }
            }
        }
        check(actualMsg == expectedMsg)
    }

    @kotlin.test.Test
    public fun writeVectoredThenRead() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        val bufs =
            listOf(
                IoSlice.new("12".encodeToByteArray().map { it.toUByte() }),
                IoSlice.new("".encodeToByteArray().map { it.toUByte() }),
                IoSlice.new("345".encodeToByteArray().map { it.toUByte() }),
                IoSlice.new("6789".encodeToByteArray().map { it.toUByte() }),
            )
        check(run {
            val matchVal4 = client.writeVectored(bufs)
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client . write_vectored (& bufs)" + " failed with " + e9)
            } }
        } == 9)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf = MutableList(16) { 0 }
        check(run {
            val matchVal5 = server.read(buf)
            when (matchVal5) { is Result.Ok<*, *> -> {
                val e10 = matchVal5.okValue()
                e10
            }; is Result.Err<*, *> -> {
                val e11 = matchVal5.errValue()
                error("server . read (& mut buf)" + " failed with " + e11)
            } }
        } == 9)
        check(buf[0 until 9] == "123456789".encodeToByteArray())
    }

    @kotlin.test.Test
    public fun writeThenReadVectored() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        check(run {
            val matchVal4 = client.write("123456789".encodeToByteArray().map { it.toUByte() })
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client . write (b\"123456789\")" + " failed with " + e9)
            } }
        } == 9)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf1 = MutableList(2) { 0 }
        val buf2 = MutableList(0) { 0 }
        val buf3 = MutableList(3) { 0 }
        val buf4 = MutableList(8) { 0 }
        val bufs = mutableListOf(IoSliceMut.new(buf1), IoSliceMut.new(buf2), IoSliceMut.new(buf3), IoSliceMut.new(buf4))
        check(run {
            val matchVal5 = server.readVectored(bufs)
            when (matchVal5) { is Result.Ok<*, *> -> {
                val e10 = matchVal5.okValue()
                e10
            }; is Result.Err<*, *> -> {
                val e11 = matchVal5.errValue()
                error("server . read_vectored (& mut bufs)" + " failed with " + e11)
            } }
        } == 9)
        check(buf1 == "12".encodeToByteArray())
        check(buf3 == "345".encodeToByteArray())
        check(buf4[0 until 4] == "6789".encodeToByteArray())
    }

    @kotlin.test.Test
    public fun readVectoredKeepsRemainder() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = poll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e5)
            } }
        }
        val events = Events.withCapacity(128)
        run {
            val matchVal3 = poll.poll(events, null)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , None)" + " failed with " + e7)
            } }
        }
        check(run {
            val matchVal4 = client.write("123456789".encodeToByteArray().map { it.toUByte() })
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client . write (b\"123456789\")" + " failed with " + e9)
            } }
        } == 9)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val buf1 = MutableList(2) { 0 }
        val buf2 = MutableList(0) { 0 }
        val buf3 = MutableList(3) { 0 }
        val bufs = mutableListOf(IoSliceMut.new(buf1), IoSliceMut.new(buf2), IoSliceMut.new(buf3))
        check(run {
            val matchVal5 = server.readVectored(bufs)
            when (matchVal5) { is Result.Ok<*, *> -> {
                val e10 = matchVal5.okValue()
                e10
            }; is Result.Err<*, *> -> {
                val e11 = matchVal5.errValue()
                error("server . read_vectored (& mut bufs)" + " failed with " + e11)
            } }
        } == 5)
        check(buf1 == "12".encodeToByteArray())
        check(buf3 == "345".encodeToByteArray())
        // The rest is kept for the next read.
        val buf = MutableList(16) { 0 }
        check(run {
            val matchVal6 = server.read(buf)
            when (matchVal6) { is Result.Ok<*, *> -> {
                val e12 = matchVal6.okValue()
                e12
            }; is Result.Err<*, *> -> {
                val e13 = matchVal6.errValue()
                error("server . read (& mut buf)" + " failed with " + e13)
            } }
        } == 4)
        check(buf[0 until 4] == "6789".encodeToByteArray())
        run {
            val matchVal7 = server.read(buf)
            when {
                matchVal7 is Result.Err && matchVal7.errValue().kind() == ErrorKind.WouldBlock -> {}
                else -> {
                    val res = matchVal7
                    error("expected the data to be used up, got $res")
                }
            }
        }
    }

    // A vectored write is sent as a single message.
    @kotlin.test.Test
    public fun writeVectoredMessageMode() {
        var (server, name) = messageServer()
        val client = blockingClient(name.asStr())
        // Read whole messages, so a split write shows up as a short read.
        val mode = PIPE_READMODE_MESSAGE
        val ok = SetNamedPipeHandleState(client.asRawHandle(), mode, ConstPtr(0L), ConstPtr(0L))
        check(ok != 0) { "${Error.lastOsError()}" }
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: WRITABLE)" + " failed with " + e3)
            } }
        }
        val events = Events.withCapacity(16)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        val bufs =
            listOf(
                IoSlice.new("12".encodeToByteArray().map { it.toUByte() }),
                IoSlice.new("".encodeToByteArray().map { it.toUByte() }),
                IoSlice.new("345".encodeToByteArray().map { it.toUByte() }),
                IoSlice.new("6789".encodeToByteArray().map { it.toUByte() }),
            )
        check(run {
            val matchVal2 = server.writeVectored(bufs)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write_vectored (& bufs)" + " failed with " + e5)
            } }
        } == 9)
        val buf = MutableList(16) { 0 }
        check(run {
            val matchVal3 = client.read(buf)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("client . read (& mut buf)" + " failed with " + e7)
            } }
        } == 9)
        check(buf[0 until 9] == "123456789".encodeToByteArray())
    }

    // A message larger than the internal buffer arrives in pieces, all but the last
    // read completing with `ERROR_MORE_DATA`, whether the message is sent before
    // or after the read is submitted.
    @kotlin.test.Test
    public fun readMessageModeLargerThanInternalBuffer() {
        for (sendFirst in booleanArrayOf(false, true)) {
            var (server, name) = messageServer()
            val client = blockingClient(name.asStr())
            var poll =
                run {
                    val matchVal = Poll.new()
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val e = matchVal.okValue()
                        e
                    }; is Result.Err<*, *> -> {
                        val e1 = matchVal.errValue()
                        error("Poll :: new ()" + " failed with " + e1)
                    } }
                }
            val msg: Vec<UByte, Global> = Vec.from((0 until 10000).map({ i -> i.toUByte() }).toList(), PrimitiveLayouts.U8)
            var send =
                {
                    check(run {
                        val matchVal1 = client.write(msg)
                        when (matchVal1) { is Result.Ok<*, *> -> {
                            val e2 = matchVal1.okValue()
                            e2
                        }; is Result.Err<*, *> -> {
                            val e3 = matchVal1.errValue()
                            error("client . write (& msg)" + " failed with " + e3)
                        } }
                    } == msg.len())
                }
            if (sendFirst) {
                send()
            }
            run {
                val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE)
                when (matchVal1) { is Result.Ok<*, *> -> {
                    val e2 = matchVal1.okValue()
                    e2
                }; is Result.Err<*, *> -> {
                    val e3 = matchVal1.errValue()
                    error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE)" + " failed with " + e3)
                } }
            }
            if (!sendFirst) {
                send()
            }
            // Turns a lost byte into an early EOF.
            drop(client)
            val events = Events.withCapacity(16)
            val buf = MutableList(8192) { 0 }
            val read = Vec.new()
            val timeout = Instant.now() + Duration.fromSecs(10uL)
            while (true) {
                run {
                    val matchVal2 = server.read(buf)
                    when {
                        matchVal2 is Result.Ok && matchVal2.okValue() == 0 -> {
                            break
                        }
                        matchVal2 is Result.Ok -> {
                            val n = matchVal2.okValue()
                            read.extendFromSlice(buf[0 until n])
                        }
                        matchVal2 is Result.Err && matchVal2.errValue().kind() == ErrorKind.WouldBlock -> {
                            val e4 = matchVal2.errValue()
                            run {
                                val matchVal3 = poll.poll(events, Duration.fromMillis(100uL))
                                when (matchVal3) { is Result.Ok<*, *> -> {
                                    val e5 = matchVal3.okValue()
                                    e5
                                }; is Result.Err<*, *> -> {
                                    val e6 = matchVal3.errValue()
                                    error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e6)
                                } }
                            }
                        }
                        matchVal2 is Result.Err -> {
                            val e7 = matchVal2.errValue()
                            error("unexpected error: $e7")
                        }
                        else -> error("unreachable")
                    }
                }
                check(Instant.now() < timeout) { "EOF never delivered" }
            }
            check(read == msg) { "got ${read.len()} of ${msg.len()} bytes" }
        }
    }

    // Once the size of the caller's buffer is known, reads from the pipe use it.
    @kotlin.test.Test
    public fun readWithLargeBuffer() {
        for (vectored in booleanArrayOf(false, true)) {
            var (server, name) = server()
            val client = blockingClient(name.asStr())
            var poll =
                run {
                    val matchVal = Poll.new()
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val e = matchVal.okValue()
                        e
                    }; is Result.Err<*, *> -> {
                        val e1 = matchVal.errValue()
                        error("Poll :: new ()" + " failed with " + e1)
                    } }
                }
            run {
                val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE)
                when (matchVal1) { is Result.Ok<*, *> -> {
                    val e2 = matchVal1.okValue()
                    e2
                }; is Result.Err<*, *> -> {
                    val e3 = matchVal1.errValue()
                    error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE)" + " failed with " + e3)
                } }
            }
            // Returns once all of it is read or in the pipe's buffer.
            val data: Vec<UByte, Global> = Vec.from((0 until 64 * 1024).map({ i -> (i % 251).toUByte() }).toList(), PrimitiveLayouts.U8)
            run {
                val matchVal2 = client.writeAll(data)
                when (matchVal2) { is Result.Ok<*, *> -> {
                    val e4 = matchVal2.okValue()
                    e4
                }; is Result.Err<*, *> -> {
                    val e5 = matchVal2.errValue()
                    error("client . write_all (& data)" + " failed with " + e5)
                } }
            }
            // The first read was submitted on register, at the default size. The
            // next one is sized like `buf` and gets all the rest.
            val buf = Vec.fromElem(0, (64 * 1024).toInt())
            val read = Vec.new()
            for (unused in 0 until 2) {
                val n =
                    readWhenReady(poll, {
                        if (vectored) {
                            val (a, b) = buf.splitAtMut(32 * 1024)
                            server.readVectored(mutableListOf(IoSliceMut.new(a), IoSliceMut.new(b)))
                        } else {
                            server.read(buf.asMutSlice())
                        }
                    })
                read.extendFromSlice(((buf).asSlice().subList(0, n)))
            }
            check(read == data) { "got ${read.len()} of ${data.len()} bytes" }
        }
    }

    // The read size follows the caller's buffer as it changes, and data read for a
    // larger buffer is kept for the next calls.
    @kotlin.test.Test
    public fun readBufferSizeChanges() {
        var (server, name) = server()
        val client = blockingClient(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE)" + " failed with " + e3)
            } }
        }
        val data: Vec<UByte, Global> = Vec.from((0 until 64 * 1024).map({ i -> (i % 251).toUByte() }).toList(), PrimitiveLayouts.U8)
        val buf = Vec.fromElem(0, (64 * 1024).toInt())
        val read = Vec.new()
        run {
            val matchVal2 = client.writeAll(data)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("client . write_all (& data)" + " failed with " + e5)
            } }
        }
        // Submitted on register, at the default size.
        val n = readWhenReady(poll, { server.read(buf.asMutSlice()) })
        read.extendFromSlice(((buf).asSlice().subList(0, n)))
        // The next read is sized like `buf` and gets all the rest, which smaller
        // buffers then take in parts.
        for (len in listOf(1024, 16 * 1024)) {
            val n1 = readWhenReady(poll, { run { val subSlice0 = buf.asSlice().subList(0, len).toMutableList(); try { server.read(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf.set(subIdx0, subSlice0[subIdx0]) } } })
            check(n1 == len)
            read.extendFromSlice(((buf).asSlice().subList(0, n1)))
        }
        while (read.len() < data.len()) {
            val n2 = readWhenReady(poll, { run { val subSlice0 = buf.asSlice().subList(0, 1024).toMutableList(); try { server.read(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf.set(subIdx0, subSlice0[subIdx0]) } } })
            read.extendFromSlice(((buf).asSlice().subList(0, n2)))
        }
        check(read == data) { "got ${read.len()} of ${data.len()} bytes" }
        // The last 1 KiB read sized the next one down to the minimum, the one
        // after it is sized like `buf` again.
        read.clear()
        run {
            val matchVal3 = client.writeAll(data)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("client . write_all (& data)" + " failed with " + e7)
            } }
        }
        val n3 = readWhenReady(poll, { server.read(buf.asMutSlice()) })
        check(n3 == 4096)
        read.extendFromSlice(((buf).asSlice().subList(0, n3)))
        val n4 = readWhenReady(poll, { server.read(buf.asMutSlice()) })
        read.extendFromSlice(((buf).asSlice().subList(0, n4)))
        check(read == data) { "got ${read.len()} of ${data.len()} bytes" }
    }

    // In message mode, a message larger than the default read size arrives in one
    // read once the size of the caller's buffer is known.
    @kotlin.test.Test
    public fun readMessageModeWithLargeBuffer() {
        var (server, name) = messageServer()
        val client = blockingClient(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE)" + " failed with " + e3)
            } }
        }
        val first: Vec<UByte, Global> = Vec.from((0 until 10000).map({ i -> (i % 251).toUByte() }).toList(), PrimitiveLayouts.U8)
        val second: Vec<UByte, Global> = Vec.from((0 until 10000).map({ i -> (i % 241).toUByte() }).toList(), PrimitiveLayouts.U8)
        for (msg in listOf(first, second)) {
            check(run {
                val matchVal2 = client.write(msg)
                when (matchVal2) { is Result.Ok<*, *> -> {
                    val e4 = matchVal2.okValue()
                    e4
                }; is Result.Err<*, *> -> {
                    val e5 = matchVal2.errValue()
                    error("client . write (msg)" + " failed with " + e5)
                } }
            } == msg.len())
        }
        // The first message arrives in parts: the first read was submitted on
        // register, at the default size.
        val buf = Vec.fromElem(0, (16 * 1024).toInt())
        val read = Vec.new()
        while (read.len() < first.len()) {
            val n = readWhenReady(poll, { server.read(buf.asMutSlice()) })
            read.extendFromSlice(((buf).asSlice().subList(0, n)))
        }
        check(read == first) { "got ${read.len()} of ${first.len()} bytes" }
        // The second one in a single read.
        val n1 = readWhenReady(poll, { server.read(buf.asMutSlice()) })
        check(n1 == second.len())
        check(((buf).asSlice().subList(0, n1)) == (second).asSlice().toInt())
    }

    // A pending write that fails is reported as writable, then as the error.
    @kotlin.test.Test
    public fun writeFailsAfterSubmit() {
        var (server, name) = server()
        val client = blockingClient(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: WRITABLE)" + " failed with " + e3)
            } }
        }
        val events = Events.withCapacity(16)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Larger than the pipe's buffer, so the write pends until the client goes.
        val data = Vec.fromElem(0, (128 * 1024).toInt())
        check(run {
            val matchVal2 = server.write(data.asSlice())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write (& data)" + " failed with " + e5)
            } }
        } == data.len())
        drop(client)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val matchVal3 = server.write(data.asSlice())
            when {
                matchVal3 is Result.Err && matchVal3.errValue().kind() != ErrorKind.WouldBlock -> {}
                else -> {
                    val res = matchVal3
                    error("expected the write's error, got $res")
                }
            }
        }
    }

    // A write that completes without writing anything, as to a full `PIPE_NOWAIT`
    // pipe, fails instead of being written again forever.
    @kotlin.test.Test
    public fun writeWithoutProgressFails() {
        var (server, name) = messageServer()
        blockingClient(name.asStr())
        val mode = PIPE_NOWAIT or PIPE_READMODE_MESSAGE
        val ok = SetNamedPipeHandleState(server.asRawHandle(), mode, ConstPtr(0L), ConstPtr(0L))
        check(ok != 0) { "${Error.lastOsError()}" }
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: WRITABLE)" + " failed with " + e3)
            } }
        }
        val events = Events.withCapacity(16)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Larger than the pipe's buffer, so nothing of it is written.
        val data = Vec.fromElem(1, (128 * 1024).toInt())
        check(run {
            val matchVal2 = server.write(data.asSlice())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write (& data)" + " failed with " + e5)
            } }
        } == data.len())
        run {
            val matchVal3 = poll.poll(events, Duration.fromSecs(1uL))
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("poll . poll (& mut events , Some (Duration :: from_secs (1)))" + " failed with " + e7)
            } }
        }
        val writable = events.iter().any({ e8 -> e8.token() == Token(0) && e8.isWritable() })
        val res = server.write("next".encodeToByteArray().map { it.toUByte() })
        run {
            val matchVal4 = server.disconnect()
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("server . disconnect ()" + " failed with " + e9)
            } }
        }
        check(writable) { "not writable after the write" }
        when {
            res is Result.Err && res.errValue().kind() == ErrorKind.WriteZero -> {}
            else -> {
                val res1 = res
                error("expected a `WriteZero` error, got $res1")
            }
        }
    }

    // Issue #2011: the peer disconnects right as a read is resubmitted, and the
    // driver dequeues the failed completion before `read` returns. Its callback
    // then redeems a reference that was never reserved, freeing the pipe, and so
    // closing its handle, while `server` still uses it.
    @kotlin.test.Test
    public fun readDisconnectRace() {
        withStackFrame { stackFrame ->
            race(Duration.fromSecs(3uL), { registry, driver ->
                var (server, name) = server()
                val handle = server.asRawHandle()
                var client = blockingClient(name.asStr())
                run {
                    val matchVal = registry.register(server, Token(0), Interest.READABLE)
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val e = matchVal.okValue()
                        e
                    }; is Result.Err<*, *> -> {
                        val e1 = matchVal.errValue()
                        error("registry . register (& mut server , Token (0) , Interest :: READABLE)" + " failed with " + e1)
                    } }
                }
                run {
                    val matchVal1 = client.writeAll(listOf(1))
                    when (matchVal1) { is Result.Ok<*, *> -> {
                        val e2 = matchVal1.okValue()
                        e2
                    }; is Result.Err<*, *> -> {
                        val e3 = matchVal1.errValue()
                        error("client . write_all (& [1])" + " failed with " + e3)
                    } }
                }
                driver.sync()
                driver.disconnect(client, Vec.new<UByte>(PrimitiveLayouts.U8))
                check(readToEnd(server, driver).asSlice() == listOf(1u.toUByte()))
                driver.sync()
                val localStorageL1161C8 = stackFrame.alloc(PrimitiveLayouts.I32, 0)
                if (GetHandleInformation(handle, localStorageL1161C8) == 0) {
                    val err = Error.lastOsError()
                    forget(server)
                    error("pipe freed while still in use: $err")
                }
                drop(server)
                waitFreed(name.asStr(), { driver.sync() })
            })
        }
    }

    // Same race for writes: the failed completion then finds no write in flight.
    @kotlin.test.Test
    public fun writeDisconnectRace() {
        race(Duration.fromSecs(3uL), { registry, driver ->
            var (server, name) = server()
            val client = blockingClient(name.asStr())
            run {
                val matchVal = registry.register(server, Token(0), Interest.WRITABLE)
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("registry . register (& mut server , Token (0) , Interest :: WRITABLE)" + " failed with " + e1)
                } }
            }
            driver.sync()
            val data = Vec.fromElem(0, (randomRange(66000 until 130000)).toInt())
            driver.disconnect(client, Vec.new<UByte>(PrimitiveLayouts.U8))
            val timeout = Instant.now() + Duration.fromSecs(10uL)
            while (true) {
                run {
                    val matchVal1 = server.write(data.asSlice())
                    when {
                        matchVal1 is Result.Ok -> {}
                        matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.WouldBlock -> driver.sync()
                        matchVal1 is Result.Err -> {
                            break
                        }
                        else -> error("unreachable")
                    }
                }
                check(Instant.now() < timeout) { "write never failed" }
            }
            drop(server)
            waitFreed(name.asStr(), { driver.sync() })
        })
    }

    // A message arrives right as a read is submitted, and the driver handles its
    // `ERROR_MORE_DATA` completion before the submit returns. Treating that as a
    // failed submit loses the data.
    @kotlin.test.Test
    public fun readMoreDataRace() {
        race(Duration.fromSecs(1uL), { registry, driver ->
            val msg: Vec<UByte, Global> = Vec.from((0 until 6000).map({ i -> i.toUByte() }).toList(), PrimitiveLayouts.U8)
            var (server, name) = messageServer()
            val client = blockingClient(name.asStr())
            driver.disconnect(client, msg.clone())
            run {
                val matchVal = registry.register(server, Token(0), Interest.READABLE)
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("registry . register (& mut server , Token (0) , Interest :: READABLE)" + " failed with " + e1)
                } }
            }
            val read = readToEnd(server, driver)
            check(read == msg) { "got ${read.len()} of ${msg.len()} bytes" }
            drop(server)
            waitFreed(name.asStr(), { driver.sync() })
        })
    }

    // Issue #1983: a pipe instance reused through `disconnect` and `connect` must
    // not hand anything of the previous client to the next one. Here the previous
    // client's EOF.
    @kotlin.test.Test
    public fun reconnectAfterEof() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        for (round in 0 until 2) {
            assertWouldBlock(server.connect())
            val msg = RustAllocString.from("round-$round")
            val client = blockingClient(name)
            run {
                val matchVal = client.writeAll(msg.asBytes())
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("client . write_all (msg . as_bytes ())" + " failed with " + e1)
                } }
            }
            drop(client)
            check(readToEof(server, poll, events).asSlice() == msg.asBytes())
            run {
                val matchVal1 = server.disconnect()
                when (matchVal1) { is Result.Ok<*, *> -> {
                    val e2 = matchVal1.okValue()
                    e2
                }; is Result.Err<*, *> -> {
                    val e3 = matchVal1.errValue()
                    error("server . disconnect ()" + " failed with " + e3)
                } }
            }
        }
    }

    // Same, with a read still in flight when the pipe disconnects.
    @kotlin.test.Test
    public fun reconnectWithReadInFlight() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        assertWouldBlock(server.connect())
        val first = blockingClient(name)
        run {
            val matchVal = first.writeAll("first".encodeToByteArray())
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("first . write_all (b\"first\")" + " failed with " + e1)
            } }
        }
        // Using up the data submits the next read, which stays in flight as the
        // client is still connected.
        check(readSome(server, poll, events) == "first".encodeToByteArray())
        run {
            val matchVal1 = server.disconnect()
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("server . disconnect ()" + " failed with " + e3)
            } }
        }
        drop(first)
        assertWouldBlock(server.connect())
        val second = blockingClient(name)
        run {
            val matchVal2 = second.writeAll("second".encodeToByteArray())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("second . write_all (b\"second\")" + " failed with " + e5)
            } }
        }
        drop(second)
        check(readToEof(server, poll, events) == "second".encodeToByteArray())
    }

    // Same, with read data not handed out yet when the pipe disconnects.
    @kotlin.test.Test
    public fun reconnectWithUnreadData() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        assertWouldBlock(server.connect())
        val first = blockingClient(name)
        run {
            val matchVal = first.writeAll("first".encodeToByteArray())
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("first . write_all (b\"first\")" + " failed with " + e1)
            } }
        }
        drop(first)
        // Readable means the data is read into the internal buffer, leave it there.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        run {
            val matchVal1 = server.disconnect()
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("server . disconnect ()" + " failed with " + e3)
            } }
        }
        assertWouldBlock(server.connect())
        val second = blockingClient(name)
        run {
            val matchVal2 = second.writeAll("second".encodeToByteArray())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("second . write_all (b\"second\")" + " failed with " + e5)
            } }
        }
        drop(second)
        check(readToEof(server, poll, events) == "second".encodeToByteArray())
    }

    // Same, with a write in flight when the client goes away, which then fails.
    @kotlin.test.Test
    public fun reconnectWithWriteInFlight() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        assertWouldBlock(server.connect())
        val first = blockingClient(name)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Larger than the pipe's buffer, so the write pends as the client never
        // reads.
        val data = Vec.fromElem(0, (128 * 1024).toInt())
        check(run {
            val matchVal = server.write(data)
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("server . write (& data)" + " failed with " + e1)
            } }
        } == data.len())
        drop(first)
        run {
            val matchVal1 = server.disconnect()
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("server . disconnect ()" + " failed with " + e3)
            } }
        }
        assertWouldBlock(server.connect())
        blockingClient(name)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        check(run {
            val matchVal2 = server.write("second".encodeToByteArray())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write (b\"second\")" + " failed with " + e5)
            } }
        } == 6)
    }

    // Same, with a connect in flight when the pipe disconnects, which then fails.
    @kotlin.test.Test
    public fun reconnectAfterAbortedConnect() {
        val tupleVal = registeredServer()
        val server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        assertWouldBlock(server.connect())
        // Wine doesn't abort the connect, but fails here instead.
        server.disconnect()
        val timeout = Instant.now() + Duration.fromSecs(10uL)
        var client = null
        while (true) {
            run {
                val matchVal = poll.poll(events, Duration.fromMillis(100uL))
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e1)
                } }
            }
            run {
                val matchVal1 = server.connect()
                when {
                    matchVal1 is Result.Ok -> {
                        break
                    }
                    // A client can only open the pipe while a connect is in flight.
                    matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.WouldBlock && client == null -> {
                        client = blockingClient(name)
                    }
                    matchVal1 is Result.Err && matchVal1.errValue().kind() == ErrorKind.WouldBlock -> {}
                    matchVal1 is Result.Err -> {
                        val e2 = matchVal1.errValue()
                        error("unexpected error: $e2")
                    }
                    else -> error("unreachable")
                }
            }
            check(Instant.now() < timeout) { "never connected" }
        }
        run {
            val matchVal2 = server.takeError()
            when {
                matchVal2 is Result.Ok && matchVal2.okValue() == null -> {}
                else -> {
                    val res = matchVal2
                    error("expected no error, got $res")
                }
            }
        }
    }

    // A reply written right before disconnecting, as servers typically do. Its
    // completion, handled after the disconnect, doesn't hold up the next client.
    @kotlin.test.Test
    public fun writeThenDisconnect() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        assertWouldBlock(server.connect())
        val first = blockingClient(name)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        check(run {
            val matchVal = server.write("first".encodeToByteArray())
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("server . write (b\"first\")" + " failed with " + e1)
            } }
        } == 5)
        run {
            val matchVal1 = server.disconnect()
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("server . disconnect ()" + " failed with " + e3)
            } }
        }
        drop(first)
        // Without polling, so the first write's completion is still to be handled.
        assertWouldBlock(server.connect())
        val second = blockingClient(name)
        check(run {
            val matchVal2 = server.write("second".encodeToByteArray())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write (b\"second\")" + " failed with " + e5)
            } }
        } == 6)
        val buf = MutableList(6) { 0 }
        run {
            val matchVal3 = second.readExact(buf)
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("second . read_exact (& mut buf)" + " failed with " + e7)
            } }
        }
        check(buf == "second".encodeToByteArray())
        // Handles the completions, including the first write's.
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
    }

    // Data read before deregistering is still handed out, but then reading fails
    // instead of starting a read nothing would announce.
    @kotlin.test.Test
    public fun readAfterDeregister() {
        for (vectored in booleanArrayOf(false, true)) {
            val tupleVal = registeredServer()
            var server = tupleVal[0]
            val name = tupleVal[1]
            var poll = tupleVal[2]
            var events = tupleVal[3]
            assertWouldBlock(server.connect())
            val client = blockingClient(name)
            expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
            run {
                val matchVal = client.writeAll("data".encodeToByteArray())
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("client . write_all (b\"data\")" + " failed with " + e1)
                } }
            }
            // Readable means the data is read into the internal buffer.
            expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.READABLE)), NativeHandleTypeLayout<ExpectEvent>()))
            run {
                val matchVal1 = poll.registry().deregister(server)
                when (matchVal1) { is Result.Ok<*, *> -> {
                    val e2 = matchVal1.okValue()
                    e2
                }; is Result.Err<*, *> -> {
                    val e3 = matchVal1.errValue()
                    error("poll . registry () . deregister (& mut server)" + " failed with " + e3)
                } }
            }
            val buf = MutableList(4) { 0 }
            val n =
                if (vectored) {
                    run {
                        val matchVal2 = server.readVectored(mutableListOf(IoSliceMut.new(buf)))
                        when (matchVal2) { is Result.Ok<*, *> -> {
                            val e4 = matchVal2.okValue()
                            e4
                        }; is Result.Err<*, *> -> {
                            val e5 = matchVal2.errValue()
                            error("server . read_vectored (& mut [IoSliceMut :: new (& mut buf)])" + " failed with " + e5)
                        } }
                    }
                } else {
                    run {
                        val matchVal3 = server.read(buf)
                        when (matchVal3) { is Result.Ok<*, *> -> {
                            val e6 = matchVal3.okValue()
                            e6
                        }; is Result.Err<*, *> -> {
                            val e7 = matchVal3.errValue()
                            error("server . read (& mut buf)" + " failed with " + e7)
                        } }
                    }
                }
            check(buf[0 until n] == "data".encodeToByteArray())
            run {
                val matchVal4 = server.read(buf)
                when {
                    matchVal4 is Result.Err && matchVal4.errValue().kind() == ErrorKind.NotFound -> {}
                    else -> {
                        val res = matchVal4
                        error("expected a `NotFound` error, got $res")
                    }
                }
            }
            run {
                val matchVal5 = poll.registry().register(server, Token(1), Interest.READABLE)
                when (matchVal5) { is Result.Ok<*, *> -> {
                    val e8 = matchVal5.okValue()
                    e8
                }; is Result.Err<*, *> -> {
                    val e9 = matchVal5.errValue()
                    error("poll . registry () . register (& mut server , Token (1) , Interest :: READABLE)" + " failed with " + e9)
                } }
            }
            run {
                val matchVal6 = client.writeAll("next".encodeToByteArray())
                when (matchVal6) { is Result.Ok<*, *> -> {
                    val e10 = matchVal6.okValue()
                    e10
                }; is Result.Err<*, *> -> {
                    val e11 = matchVal6.errValue()
                    error("client . write_all (b\"next\")" + " failed with " + e11)
                } }
            }
            check(readSome(server, poll, events) == "next".encodeToByteArray())
        }
    }

    // A connect in flight when deregistering still would block. Once it completes,
    // still deregistered, reading only starts after registering again.
    @kotlin.test.Test
    public fun connectCompletesWhileDeregistered() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        assertWouldBlock(server.connect())
        run {
            val matchVal = poll.registry().deregister(server)
            when (matchVal) { is Result.Ok<*, *> -> {
                val e = matchVal.okValue()
                e
            }; is Result.Err<*, *> -> {
                val e1 = matchVal.errValue()
                error("poll . registry () . deregister (& mut server)" + " failed with " + e1)
            } }
        }
        assertWouldBlock(server.connect())
        val client = blockingClient(name)
        run {
            val matchVal1 = poll.poll(events, Duration.fromMillis(100uL))
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e3)
            } }
        }
        check(events.isEmpty())
        for (res in listOf(server.connect().map({ 0 }), server.read(MutableList(4) { 0 }))) {
            when {
                res is Result.Err && res.errValue().kind() == ErrorKind.NotFound -> {}
                else -> {
                    val res1 = res
                    error("expected a `NotFound` error, got $res1")
                }
            }
        }
        run {
            val matchVal2 = poll.registry().register(server, Token(1), Interest.READABLE)
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("poll . registry () . register (& mut server , Token (1) , Interest :: READABLE)" + " failed with " + e5)
            } }
        }
        run {
            val matchVal3 = client.writeAll("data".encodeToByteArray())
            when (matchVal3) { is Result.Ok<*, *> -> {
                val e6 = matchVal3.okValue()
                e6
            }; is Result.Err<*, *> -> {
                val e7 = matchVal3.errValue()
                error("client . write_all (b\"data\")" + " failed with " + e7)
            } }
        }
        check(readSome(server, poll, events) == "data".encodeToByteArray())
        run {
            val matchVal4 = server.connect()
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("server . connect ()" + " failed with " + e9)
            } }
        }
        run {
            val matchVal5 = server.takeError()
            when {
                matchVal5 is Result.Ok && matchVal5.okValue() == null -> {}
                else -> {
                    val res2 = matchVal5
                    error("expected no error, got $res2")
                }
            }
        }
    }

    // Many clients in turn on one pipe: each only sees its own data, and nothing
    // leaks.
    @kotlin.test.Test
    public fun reconnectManyClients() {
        val tupleVal = registeredServer()
        var server = tupleVal[0]
        val name = tupleVal[1]
        var poll = tupleVal[2]
        var events = tupleVal[3]
        for (round in 0 until 50) {
            assertWouldBlock(server.connect())
            val client = blockingClient(name)
            val ping = RustAllocString.from("ping-$round")
            run {
                val matchVal = client.writeAll(ping.asBytes())
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("client . write_all (ping . as_bytes ())" + " failed with " + e1)
                } }
            }
            check(readSome(server, poll, events).asSlice() == ping.asBytes())
            val pong = RustAllocString.from("pong-$round")
            check(run {
                val matchVal1 = server.write(pong.asBytes())
                when (matchVal1) { is Result.Ok<*, *> -> {
                    val e2 = matchVal1.okValue()
                    e2
                }; is Result.Err<*, *> -> {
                    val e3 = matchVal1.errValue()
                    error("server . write (pong . as_bytes ())" + " failed with " + e3)
                } }
            } == pong.len())
            val buf = MutableList(16) { 0 }
            val n =
                run {
                    val matchVal2 = client.read(buf)
                    when (matchVal2) { is Result.Ok<*, *> -> {
                        val e4 = matchVal2.okValue()
                        e4
                    }; is Result.Err<*, *> -> {
                        val e5 = matchVal2.errValue()
                        error("client . read (& mut buf)" + " failed with " + e5)
                    } }
                }
            check(buf[0 until n] == pong.asBytes())
            drop(client)
            check(readToEof(server, poll, events).isEmpty())
            run {
                val matchVal3 = server.disconnect()
                when (matchVal3) { is Result.Ok<*, *> -> {
                    val e6 = matchVal3.okValue()
                    e6
                }; is Result.Err<*, *> -> {
                    val e7 = matchVal3.errValue()
                    error("server . disconnect ()" + " failed with " + e7)
                } }
            }
        }
        drop(server)
        waitFreed(name, {
            run {
                val matchVal4 = poll.poll(events, Duration.fromMillis(100uL))
                when (matchVal4) { is Result.Ok<*, *> -> {
                    val e8 = matchVal4.okValue()
                    e8
                }; is Result.Err<*, *> -> {
                    val e9 = matchVal4.errValue()
                    error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e9)
                } }
            }
        })
    }

    // Dropping a pipe doesn't cancel its write in flight, it's still delivered.
    @kotlin.test.Test
    public fun dropFlushesWriteInFlight() {
        var (server, name) = server()
        val client = blockingClient(name.asStr())
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: WRITABLE)" + " failed with " + e3)
            } }
        }
        val events = Events.withCapacity(16)
        expectEvents(poll, events, Vec.from(listOf(ExpectEvent.new(Token(0), Interest.WRITABLE)), NativeHandleTypeLayout<ExpectEvent>()))
        // Larger than the pipe's buffer, so the write pends until the client reads.
        val data = Vec.fromElem(1, (1024 * 1024).toInt())
        check(run {
            val matchVal2 = server.write(data.asSlice())
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . write (& data)" + " failed with " + e5)
            } }
        } == data.len())
        drop(server)
        val reader =
            spawn({
                var client1 = client
                val read = Vec.new()
                run {
                    val matchVal3 = client1.readToEnd(read)
                    when (matchVal3) { is Result.Ok<*, *> -> {
                        val e6 = matchVal3.okValue()
                        e6
                    }; is Result.Err<*, *> -> {
                        val e7 = matchVal3.errValue()
                        error("client . read_to_end (& mut read)" + " failed with " + e7)
                    } }
                }
                read
            })
        // The write only finishes, and closes the pipe, while polling.
        val timeout = Instant.now() + Duration.fromSecs(10uL)
        while (!reader.isFinished()) {
            run {
                val matchVal3 = poll.poll(events, Duration.fromMillis(100uL))
                when (matchVal3) { is Result.Ok<*, *> -> {
                    val e6 = matchVal3.okValue()
                    e6
                }; is Result.Err<*, *> -> {
                    val e7 = matchVal3.errValue()
                    error("poll . poll (& mut events , Some (Duration :: from_millis (100)))" + " failed with " + e7)
                } }
            }
            check(Instant.now() < timeout) { "EOF never delivered" }
        }
        val read = reader.join().unwrap()
        check(read == data) { "got ${read.len()} of ${data.len()} bytes" }
    }

    // Issue #1944: dropping a pipe with a write in flight, and then its `Poll`,
    // must still close the pipe. Nothing dequeues the write's completion anymore,
    // so the pipe can't wait for it.
    //
    // Ignored until we agree on #1944. The plan: close the handle on drop, and
    // make `flush` wait for the write in flight, so a write is only guaranteed
    // once `flush` returns `Ok`.
    @kotlin.test.Test
    public fun dropWithWriteInFlightThenPollCloses() {
        var (server, client) = pipe()
        var poll =
            run {
                val matchVal = Poll.new()
                when (matchVal) { is Result.Ok<*, *> -> {
                    val e = matchVal.okValue()
                    e
                }; is Result.Err<*, *> -> {
                    val e1 = matchVal.errValue()
                    error("Poll :: new ()" + " failed with " + e1)
                } }
            }
        run {
            val matchVal1 = poll.registry().register(server, Token(0), Interest.READABLE or Interest.WRITABLE)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val e2 = matchVal1.okValue()
                e2
            }; is Result.Err<*, *> -> {
                val e3 = matchVal1.errValue()
                error("poll . registry () . register (& mut server , Token (0) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e3)
            } }
        }
        run {
            val matchVal2 = server.connect()
            when (matchVal2) { is Result.Ok<*, *> -> {
                val e4 = matchVal2.okValue()
                e4
            }; is Result.Err<*, *> -> {
                val e5 = matchVal2.errValue()
                error("server . connect ()" + " failed with " + e5)
            } }
        }
        // As if the client were another process, with its own event loop.
        val clientPoll =
            run {
                val matchVal3 = Poll.new()
                when (matchVal3) { is Result.Ok<*, *> -> {
                    val e6 = matchVal3.okValue()
                    e6
                }; is Result.Err<*, *> -> {
                    val e7 = matchVal3.errValue()
                    error("Poll :: new ()" + " failed with " + e7)
                } }
            }
        run {
            val matchVal4 = clientPoll.registry().register(client, Token(1), Interest.READABLE or Interest.WRITABLE)
            when (matchVal4) { is Result.Ok<*, *> -> {
                val e8 = matchVal4.okValue()
                e8
            }; is Result.Err<*, *> -> {
                val e9 = matchVal4.errValue()
                error("client_poll . registry () . register (& mut client , Token (1) , Interest :: READABLE | Interest :: WRITABLE ,)" + " failed with " + e9)
            } }
        }
        // Larger than the pipe's buffer, so the write pends until the server reads.
        val data = Vec.fromElem(1, (1024 * 1024).toInt())
        check(run {
            val matchVal5 = client.write(data.asSlice())
            when (matchVal5) { is Result.Ok<*, *> -> {
                val e10 = matchVal5.okValue()
                e10
            }; is Result.Err<*, *> -> {
                val e11 = matchVal5.errValue()
                error("client . write (& data)" + " failed with " + e11)
            } }
        } == data.len())
        drop(client)
        drop(clientPoll)
        val events = Events.withCapacity(16)
        readToEof(server, poll, events)
    }
}
