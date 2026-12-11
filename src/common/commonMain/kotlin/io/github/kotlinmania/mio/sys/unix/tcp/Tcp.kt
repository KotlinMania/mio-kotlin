// port-lint: source sys/unix/tcp.rs
package io.github.kotlinmania.mio.sys.unix.tcp

import io.github.kotlinmania.libc.fuchsia.AF_INET
import io.github.kotlinmania.libc.fuchsia.AF_INET6
import io.github.kotlinmania.libc.fuchsia.EINPROGRESS
import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.F_SETFL
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOCK_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.SOCK_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOCK_STREAM
import io.github.kotlinmania.libc.fuchsia.SOL_SOCKET
import io.github.kotlinmania.libc.fuchsia.SO_REUSEADDR
import io.github.kotlinmania.libc.fuchsia.SockaddrStorage
import io.github.kotlinmania.libc.fuchsia.accept4
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.setsockopt
import io.github.kotlinmania.mio.sys.unix.net.newSocket
import io.github.kotlinmania.mio.sys.unix.net.socketAddr
import io.github.kotlinmania.mio.sys.unix.net.toSocketAddr
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.mutPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.rustlang.std.net.TcpStream
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd

public fun newForAddr(address: SocketAddr): Result<CInt, Error> {
    val domain =
        when (address) {
            is SocketAddr.V4 -> AF_INET
            is SocketAddr.V6 -> AF_INET6
        }
    return newSocket(domain, SOCK_STREAM)
}

public fun bind(socket: TcpListener, addr: SocketAddr): Result<Unit, Error> {
    val (rawAddr, rawAddrLength) = socketAddr(addr)
    when (val tryResult = run {
        val res = io.github.kotlinmania.libc.fuchsia.bind(socket.asRawFd(), rawAddr.asPtr(), rawAddrLength)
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

public fun connect(socket: TcpStream, addr: SocketAddr): Result<Unit, Error> {
    val (rawAddr, rawAddrLength) = socketAddr(addr)
    return run {
        val matchVal = run {
        val res = io.github.kotlinmania.libc.fuchsia.connect(socket.asRawFd(), rawAddr.asPtr(), rawAddrLength)
        if (res < 0) {
            Result.Err<Result<Unit>, Error>(Error.lastOsError())
        } else {
            Result.Ok<Result<Unit>, Error>(res)
        }
    }
        when {
            matchVal is Result.Err && matchVal.errValue().rawOsError() != EINPROGRESS -> {
                val err = matchVal.errValue()
                Result.Err<Unit, Error>(err)
            }
            else -> Result.Ok<Unit, Error>(Unit)
        }
    }
}

public fun listen(socket: TcpListener, backlog: Int): Result<Unit, Error> {
    when (val tryResult = run {
        val res = io.github.kotlinmania.libc.fuchsia.listen(socket.asRawFd(), backlog)
        if (res < 0) {
            Result.Err<Result<Unit>, Error>(Error.lastOsError())
        } else {
            Result.Ok<Result<Unit>, Error>(res)
        }
    }) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
    }
    return Result.Ok<Unit, Error>(Unit)
}

public fun setReuseaddr(socket: TcpListener, reuseaddr: Boolean): Result<Unit, Error> {
    return withStackFrame { stackFrame ->
        val localStorageL46C4 = stackFrame.alloc(PrimitiveLayouts.I32, (if (reuseaddr) 1 else 0))
        when (val tryResult = run {
            val res = setsockopt(socket.asRawFd(), SOL_SOCKET, SO_REUSEADDR, (ConstPtr(localStorageL46C4.rawAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<CInt>(typeLayoutT = PrimitiveLayouts.I32).toUInt())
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
}

public fun accept(listener: TcpListener): Result<Pair<TcpStream, SocketAddr>, Error> {
    return withStackFrame { stackFrame ->
        val addr: MaybeUninit<SockaddrStorage> = MaybeUninit.uninit(NativeHandleTypeLayout<SockaddrStorage>())
        val localStorageL59C4 = stackFrame.alloc(PrimitiveLayouts.U32, sizeOf<SockaddrStorage>(typeLayoutT = NativeHandleTypeLayout<SockaddrStorage>()).toUInt())
        // On platforms that support it we can use `accept4(2)` to set `NONBLOCK`
        // and `CLOEXEC` in the call to accept the connection.
        val stream =
            when (val tryResult = run {
                val res = accept4(listener.asRawFd(), mutPtrFromRustCast(addr.asMutPtr()), localStorageL59C4, SOCK_CLOEXEC or SOCK_NONBLOCK)
                if (res < 0) {
                    Result.Err<Pair<TcpStream, SocketAddr>, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Pair<TcpStream, SocketAddr>, Error>(res)
                }
            }.map({ socket -> TcpStream.fromRawFd(socket) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pair<TcpStream, SocketAddr>, Error>(tryResult.errValue()) }
        // But not all platforms have the `accept4(2)` call. Luckily BSD (derived)
        // OSs inherit the non-blocking flag from the listener, so we just have to
        // set `CLOEXEC`.
        // Emscripten's `accept4(2)` ignores its flags argument.
        val stream1 =
            when (val tryResult = run {
                val res1 = io.github.kotlinmania.libc.fuchsia.accept(listener.asRawFd(), mutPtrFromRustCast(addr.asMutPtr()), localStorageL59C4)
                if (res1 < 0) {
                    Result.Err<Pair<TcpStream, SocketAddr>, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Pair<TcpStream, SocketAddr>, Error>(res1)
                }
            }.map({ socket -> TcpStream.fromRawFd(socket) }).andThen(
                closure@{ s ->
                    when (val tryResult = run {
                        val res2 = fcntl(s.asRawFd(), F_SETFD, FD_CLOEXEC)
                        if (res2 < 0) {
                            Result.Err(Error.lastOsError())
                        } else {
                            Result.Ok<Pair<TcpStream, SocketAddr>, Error>(res2)
                        }
                    }) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return@closure Result.Err(tryResult.errValue())
                    }
                    // See https://github.com/tokio-rs/mio/issues/1450
                    when (val tryResult = run {
                        val res3 = fcntl(s.asRawFd(), F_SETFL, O_NONBLOCK)
                        if (res3 < 0) {
                            Result.Err(Error.lastOsError())
                        } else {
                            Result.Ok<Pair<TcpStream, SocketAddr>, Error>(res3)
                        }
                    }) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return@closure Result.Err(tryResult.errValue())
                    }
                    Result.Ok<Pair<TcpStream, SocketAddr>, Error>(s)
                },
            )) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pair<TcpStream, SocketAddr>, Error>(tryResult.errValue()) }
        // This is safe because `accept` calls above ensures the address
        // initialised.
        return toSocketAddr(addr.asPtr()).map({ addr1 -> Pair(stream1, addr1) })
    }
}
