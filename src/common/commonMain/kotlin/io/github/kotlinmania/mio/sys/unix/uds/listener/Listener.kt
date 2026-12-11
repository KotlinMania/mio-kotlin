// port-lint: source sys/unix/uds/listener.rs
package io.github.kotlinmania.mio.sys.unix.uds.listener

import io.github.kotlinmania.libc.fuchsia.AF_UNIX
import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.F_SETFL
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOCK_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.SOCK_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOCK_STREAM
import io.github.kotlinmania.libc.fuchsia.SOMAXCONN
import io.github.kotlinmania.libc.fuchsia.accept4
import io.github.kotlinmania.libc.fuchsia.bind
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.listen
import io.github.kotlinmania.mio.net.uds.stream.UnixStream
import io.github.kotlinmania.mio.sys.unix.net.newSocket
import io.github.kotlinmania.mio.sys.unix.uds.pathOffset
import io.github.kotlinmania.mio.sys.unix.uds.unixAddr
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.sizeOfVal
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.ffi.OsStr
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener
import io.github.kotlinmania.rustlang.std.path.Path

public fun bindAddr(address: SocketAddr): Result<UnixListener, Error> {
    val fd = when (val tryResult = newSocket(AF_UNIX, SOCK_STREAM)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixListener, Error>(tryResult.errValue()) }
    val socket = UnixListener.fromRawFd(fd)
    val (unixAddress, addrlen) = unixAddr(address)
    val sockaddr = (constPtrFromRustCast(unixAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
    when (val tryResult = run {
        val res = bind(fd, sockaddr, addrlen)
        if (res < 0) {
            Result.Err<UnixListener, Error>(Error.lastOsError())
        } else {
            Result.Ok<UnixListener, Error>(res)
        }
    }) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<UnixListener, Error>(tryResult.errValue())
    }
    // Use the same backlog value as the standard library.
    // <https://github.com/rust-lang/rust/blob/0028f344ce9f64766259577c998a1959ca1f6a0b/library/std/src/os/unix/net/listener.rs#L75-L106>
    val backlog2 = SOMAXCONN
    when (val tryResult = run {
        val res1 = listen(fd, backlog2)
        if (res1 < 0) {
            Result.Err<Result<Unit>, Error>(Error.lastOsError())
        } else {
            Result.Ok<Result<Unit>, Error>(res1)
        }
    }) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<UnixListener, Error>(tryResult.errValue())
    }
    return Result.Ok<UnixListener, Error>(socket)
}

public fun accept(listener: UnixListener): Result<Pair<UnixStream, SocketAddr>, Error> {
    return withStackFrame { stackFrame ->
        // SAFETY: `libc.sockaddrUn` zero filled is properly initialized.
        //
        // `0` is a valid value for `sockaddrUn.sunFamily`; it is
        // `libc.AF_UNSPEC`.
        //
        // `[0; 108]` is a valid value for `sockaddrUn.sunPath`; it begins an
        // abstract path.
        val localStorageL61C4 = stackFrame.alloc(NativeHandleTypeLayout<Any?>(), null)
        val localStorageL63C4 = stackFrame.alloc(PrimitiveLayouts.U32, sizeOfVal(localStorageL61C4.read()).toUInt())
        val socket = run {
            val flags = SOCK_NONBLOCK or SOCK_CLOEXEC
            run {
                val res = accept4(listener.asRawFd(), (MutPtr(localStorageL61C4.rawAddress)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, localStorageL63C4, flags)
                if (res < 0) {
                    Result.Err<Pair<UnixStream, SocketAddr>, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Pair<UnixStream, SocketAddr>, Error>(res)
                }
            }.map({ socket -> io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream.fromRawFd(socket) })
        }
        // Emscripten's `accept4(2)` ignores its flags argument.
        val socket1 =
            run {
                val res1 = io.github.kotlinmania.libc.fuchsia.accept(listener.asRawFd(), (MutPtr(localStorageL61C4.rawAddress)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, localStorageL63C4)
                if (res1 < 0) {
                    Result.Err<Pair<UnixStream, SocketAddr>, Error>(Error.lastOsError())
                } else {
                    Result.Ok<Pair<UnixStream, SocketAddr>, Error>(res1)
                }
            }.andThen(
                closure@{ socket1 ->
                    // Ensure the socket is closed if either of the `fcntl` calls
                    // error below.
                    val s = io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream.fromRawFd(socket1)
                    when (val tryResult = run {
                        val res2 = fcntl(socket1, F_SETFD, FD_CLOEXEC)
                        if (res2 < 0) {
                            Result.Err(Error.lastOsError())
                        } else {
                            Result.Ok<Pair<UnixStream, SocketAddr>, Error>(res2)
                        }
                    }) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return@closure Result.Err(tryResult.errValue())
                    }
                    // See https://github.com/tokio-rs/mio/issues/1450
                    when (val tryResult = run {
                        val res3 = fcntl(socket1, F_SETFL, O_NONBLOCK)
                        if (res3 < 0) {
                            Result.Err(Error.lastOsError())
                        } else {
                            Result.Ok<Pair<UnixStream, SocketAddr>, Error>(res3)
                        }
                    }) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return@closure Result.Err(tryResult.errValue())
                    }
                    Result.Ok<Pair<UnixStream, SocketAddr>, Error>(s)
                },
            )
        val socket2 = when (val tryResult = socket1.map({ UnixStream.fromStd(it) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pair<UnixStream, SocketAddr>, Error>(tryResult.errValue()) }
        var pathLen = (localStorageL63C4.read()).toInt() - pathOffset(localStorageL61C4.read())
        // On FreeBSD and Darwin, it returns a length of 14/16, but an unnamed (all
        // zero) address. Map that to a length of 0 to match other OS.
        if ((localStorageL61C4.read())!!.sunPath[0] == 0) {
            pathLen = 0
        }
        // SAFETY: going from i8 to u8 is fine in this context.
        var path = rustDerefPtr<List<UByte>>(((constPtrFromRustCast((localStorageL61C4.read())!!.sunPath[0 until pathLen])).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
        // Remove last null as `SocketAddr.fromPathname` doesn't accept it.
        run {
            val matchVal = path.lastOrNull()
            if (true) {
                path = ((path).subList(0, path.size - 1))
            }
        }
        val address = when (val tryResult = SocketAddr.fromPathname(Path.new(OsStr.fromBytes(path)))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Pair<UnixStream, SocketAddr>, Error>(tryResult.errValue()) }
        return Result.Ok<Pair<UnixStream, SocketAddr>, Error>(Pair(socket2, address))
    }
}
