// port-lint: source sys/unix/uds/datagram.rs
package io.github.kotlinmania.mio.sys.unix.uds.datagram

import io.github.kotlinmania.libc.fuchsia.AF_UNIX
import io.github.kotlinmania.libc.fuchsia.SOCK_DGRAM
import io.github.kotlinmania.libc.fuchsia.bind
import io.github.kotlinmania.mio.sys.unix.net.newSocket
import io.github.kotlinmania.mio.sys.unix.uds.unixAddr
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram

public fun bindAddr(address: SocketAddr): Result<UnixDatagram, Error> {
    val socket = when (val tryResult = unbound()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixDatagram, Error>(tryResult.errValue()) }
    val (unixAddress, addrlen) = unixAddr(address)
    val sockaddr = (constPtrFromRustCast(unixAddress)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
    when (val tryResult = run {
        val res = bind(socket.asRawFd(), sockaddr, addrlen)
        if (res < 0) {
            Result.Err<UnixDatagram, Error>(Error.lastOsError())
        } else {
            Result.Ok<UnixDatagram, Error>(res)
        }
    }) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<UnixDatagram, Error>(tryResult.errValue())
    }
    return Result.Ok<UnixDatagram, Error>(socket)
}

public fun unbound(): Result<UnixDatagram, Error> {
    val fd = when (val tryResult = newSocket(AF_UNIX, SOCK_DGRAM)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UnixDatagram, Error>(tryResult.errValue()) }
    return Result.Ok<UnixDatagram, Error>(UnixDatagram.fromRawFd(fd))
}

public fun pair(): Result<Pair<UnixDatagram, UnixDatagram>, Error> = io.github.kotlinmania.mio.sys.unix.uds.pair(SOCK_DGRAM)
