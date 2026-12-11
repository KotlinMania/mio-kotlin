// port-lint: source sys/unix/uds/stream.rs
package io.github.kotlinmania.mio.sys.unix.uds.stream

import io.github.kotlinmania.libc.fuchsia.AF_UNIX
import io.github.kotlinmania.libc.fuchsia.EINPROGRESS
import io.github.kotlinmania.libc.fuchsia.SOCK_STREAM
import io.github.kotlinmania.libc.fuchsia.connect
import io.github.kotlinmania.mio.sys.unix.net.newSocket
import io.github.kotlinmania.mio.sys.unix.uds.unixAddr
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream

public fun connectAddr(address: SocketAddr): Result<UnixStream, Error> {
    val fd = when (val tryResult = newSocket(AF_UNIX, SOCK_STREAM)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixStream, Error>(tryResult.errValue()) }
    val socket = UnixStream.fromRawFd(fd)
    val (unixAddress, addrlen) = unixAddr(address)
    val sockaddr = (constPtrFromRustCast(unixAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
    run {
        val matchVal = run {
        val res = connect(fd, sockaddr, addrlen)
        if (res < 0) {
            Result.Err<Result<Unit>, Error>(Error.lastOsError())
        } else {
            Result.Ok<Result<Unit>, Error>(res)
        }
    }
        when {
            matchVal is Result.Ok -> {}
            matchVal is Result.Err && matchVal.errValue().rawOsError() == EINPROGRESS -> {}
            matchVal is Result.Err -> {
                val e = matchVal.errValue()
                return Result.Err<UnixStream, Error>(e)
            }
            else -> error("unreachable")
        }
    }
    return Result.Ok<UnixStream, Error>(socket)
}

public fun pair(): Result<Pair<UnixStream, UnixStream>, Error> = io.github.kotlinmania.mio.sys.unix.uds.pair(SOCK_STREAM)
