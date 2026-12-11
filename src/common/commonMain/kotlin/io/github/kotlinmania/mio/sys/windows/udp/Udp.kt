// port-lint: source sys/windows/udp.rs
package io.github.kotlinmania.mio.sys.windows.udp

import io.github.kotlinmania.mio.sys.windows.net.newIpSocket
import io.github.kotlinmania.mio.sys.windows.net.socketAddr
import io.github.kotlinmania.mio.sys.windows.syscall
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.UdpSocket
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.constptr.cast
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.ptr.mutptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.IPPROTO_IPV6
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.IPV6_V6ONLY
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCKET_ERROR
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCK_DGRAM
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.getsockopt
import io.github.kotlinmania.rustlang.std.os.windows.raw.Socket as StdSocket
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.bind as winBind

public fun bind(addr: SocketAddr): Result<UdpSocket, Error> {
    val rawSocket = when (val tryResult = newIpSocket(addr, SOCK_DGRAM)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<UdpSocket, Error>(tryResult.errValue()) }
    val socket = UdpSocket.fromRawSocket(((rawSocket as Any?) as StdSocket))
    val (rawAddr, rawAddrLength) = socketAddr(addr)
    when (val tryResult = syscall(winBind(rawSocket, rawAddr.asPtr(), rawAddrLength), PartialEq::eq, SOCKET_ERROR)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<UdpSocket, Error>(tryResult.errValue())
    }
    return Result.Ok<UdpSocket, Error>(socket)
}

public fun onlyV6(socket: UdpSocket): Result<Boolean, Error> {
    return withStackFrame { stackFrame ->
        val optval: MaybeUninit<Int> = MaybeUninit.uninit(PrimitiveLayouts.I32)
        val localStorageL28C4 = stackFrame.alloc(PrimitiveLayouts.I32, sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32).toInt())
        when (val tryResult = syscall(getsockopt(socket.asRawSocket().toInt(), IPPROTO_IPV6, IPV6_V6ONLY, optval.asMutPtr().cast(), localStorageL28C4), PartialEq::eq, SOCKET_ERROR)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Boolean, Error>(tryResult.errValue())
        }
        check(localStorageL28C4.read() == sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32))
        // Safety: `getsockopt` initialised `optval` for us.
        val optval1 = optval.assumeInit()
        return Result.Ok<Boolean, Error>(optval1 != 0)
    }
}
