// port-lint: source sys/unix/udp.rs
package io.github.kotlinmania.mio.sys.unix.udp

import io.github.kotlinmania.libc.fuchsia.IPPROTO_IPV6
import io.github.kotlinmania.libc.fuchsia.IPV6_V6ONLY
import io.github.kotlinmania.libc.fuchsia.SOCK_DGRAM
import io.github.kotlinmania.libc.fuchsia.getsockopt
import io.github.kotlinmania.mio.sys.unix.net.newIpSocket
import io.github.kotlinmania.mio.sys.unix.net.socketAddr
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.std.net.UdpSocket
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd

public fun bind(addr: SocketAddr): Result<UdpSocket, Error> {
    val fd = when (val tryResult = newIpSocket(addr, SOCK_DGRAM)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UdpSocket, Error>(tryResult.errValue()) }
    val socket = UdpSocket.fromRawFd(fd)
    val (rawAddr, rawAddrLength) = socketAddr(addr)
    when (val tryResult = run {
        val res = io.github.kotlinmania.libc.fuchsia.bind(fd, rawAddr.asPtr(), rawAddrLength)
        if (res < 0) {
            Result.Err<UdpSocket, Error>(Error.lastOsError())
        } else {
            Result.Ok<UdpSocket, Error>(res)
        }
    }) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<UdpSocket, Error>(tryResult.errValue())
    }
    return Result.Ok<UdpSocket, Error>(socket)
}

public fun onlyV6(socket: UdpSocket): Result<Boolean, Error> {
    return withStackFrame { stackFrame ->
        val localStorageL24C4 = stackFrame.alloc(PrimitiveLayouts.I32, 0)
        val localStorageL25C4 = stackFrame.alloc(PrimitiveLayouts.U32, sizeOf<CInt>(typeLayoutT = PrimitiveLayouts.I32).toUInt())
        when (val tryResult = run {
            val res = getsockopt(socket.asRawFd(), IPPROTO_IPV6, IPV6_V6ONLY, MutPtr(localStorageL24C4.rawAddress), localStorageL25C4)
            if (res < 0) {
                Result.Err<Boolean, Error>(Error.lastOsError())
            } else {
                Result.Ok<Boolean, Error>(res)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Boolean, Error>(tryResult.errValue())
        }
        return Result.Ok<Boolean, Error>(localStorageL24C4.read() != 0)
    }
}
