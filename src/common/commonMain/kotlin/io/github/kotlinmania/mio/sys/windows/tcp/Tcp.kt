// port-lint: source sys/windows/tcp.rs
package io.github.kotlinmania.mio.sys.windows.tcp

import io.github.kotlinmania.mio.sys.windows.net.newIpSocket
import io.github.kotlinmania.mio.sys.windows.net.socketAddr
import io.github.kotlinmania.mio.sys.windows.syscall
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.net.TcpListener
import io.github.kotlinmania.rustlang.core.net.TcpStream
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.windowssys.win32.networking.WinSock
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCKET_ERROR
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SOCK_STREAM
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.Socket

public fun newForAddr(address: SocketAddr): Result<Socket, Error> = newIpSocket(address, SOCK_STREAM)

public fun bind(socket: TcpListener, addr: SocketAddr): Result<Unit, Error> {
    val (rawAddr, rawAddrLength) = socketAddr(addr)
    when (val tryResult = syscall(bind(((socket.asRawSocket() as Any?) as TcpListener), rawAddr.asPtr(), rawAddrLength), PartialEq::eq, SOCKET_ERROR)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
    }
    return Result.Ok<Unit, Error>(Unit)
}

public fun connect(socket: TcpStream, addr: SocketAddr): Result<Unit, Error> {
    val (rawAddr, rawAddrLength) = socketAddr(addr)
    val res = syscall(connect(((socket.asRawSocket() as Any?) as TcpStream), rawAddr.asPtr(), rawAddrLength), PartialEq::eq, SOCKET_ERROR)
    return when {
        res is Result.Err && res.errValue().kind() != ErrorKind.WouldBlock -> {
            val err = res.errValue()
            Result.Err<Unit, Error>(err)
        }
        else -> Result.Ok<Unit, Error>(Unit)
    }
}

public fun listen(socket: TcpListener, backlog: Int): Result<Unit, Error> {
    when (val tryResult = syscall(listen(((socket.asRawSocket() as Any?) as TcpListener), backlog), PartialEq::eq, SOCKET_ERROR)) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Unit, Error>(tryResult.errValue())
    }
    return Result.Ok<Unit, Error>(Unit)
}

public fun accept(listener: TcpListener): Result<Pair<TcpStream, SocketAddr>, Error> {
    // The non-blocking state of `listener` is inherited. See
    // https://docs.microsoft.com/en-us/windows/win32/api/winsock2/nf-winsock2-accept#remarks.
    return listener.accept()
}
