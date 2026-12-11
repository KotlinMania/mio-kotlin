// port-lint: source sys/windows/net.rs
package io.github.kotlinmania.mio.sys.windows.net

import io.github.kotlinmania.mio.sys.windows.syscall
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.num.toBe
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutRef
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.net.UdpSocket
import io.github.kotlinmania.rustlang.std.sync.once.Once
import io.github.kotlinmania.windowssys.win32.networking.winsock.WSASocketW
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.AF_INET
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.AF_INET6
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.FIONBIO
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.INVALID_SOCKET
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.In6Addr
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.In6Addr0
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.InAddr
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.InAddr0
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.Sockaddr
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SockaddrIn
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SockaddrIn6
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.SockaddrIn60
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.Socket
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.WSA_FLAG_NO_HANDLE_INHERIT
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.WSA_FLAG_OVERLAPPED
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.closesocket
import io.github.kotlinmania.windowssys.windows.win32.networking.winsock.ioctlsocket

/**
 * Initialise the network stack for Windows.
 */
internal fun init() {
    val INIT: Once = Once.new()
    INIT.callOnce({
        // Let standard library call `WSAStartup` for us, we can't do it
        // ourselves because otherwise using any type in `std.net` would panic
        // when it tries to call `WSAStartup` a second time.
        drop(UdpSocket.bind("127.0.0.1:0"))
    })
}

/**
 * Create a new non-blocking socket.
 */
public fun newIpSocket(addr: SocketAddr, socketType: Int): Result<Socket, Error> {
    val domain =
        when (addr) {
            is SocketAddr.V4 -> AF_INET
            is SocketAddr.V6 -> AF_INET6
        }
    return newSocket(domain.into(), socketType)
}

public fun newSocket(domain: UInt, socketType: Int): Result<Socket, Error> {
    init()
    val flags = WSA_FLAG_OVERLAPPED or WSA_FLAG_NO_HANDLE_INHERIT
    val socket = when (val tryResult = syscall(WSASocketW(domain.toInt(), socketType, 0, ConstPtr(0L), 0, flags), PartialEq::eq, INVALID_SOCKET)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Socket, Error>(tryResult.errValue()) }
    when (val matchVal = syscall(ioctlsocket(socket, FIONBIO, MutRef(allocateNativeCell(1, PrimitiveLayouts.I32).rawAddress, PrimitiveLayouts.I32)), PartialEq::ne, 0)) {
        is Result.Err -> {
            val err = matchVal.errValue()
            closesocket(socket)
            return Result.Err<Socket, Error>(err)
        }
        else -> {}
    }
    return Result.Ok<Socket, Error>(((socket as Any?) as Socket))
}

/**
 * A type with the same memory layout as `SOCKADDR`. Used in converting Rust level
 * SocketAddr* types into their system representation. The benefit of this specific
 * type over using `SOCKADDR_STORAGE` is that this type is exactly as large as it
 * needs to be and not a lot larger. And it can be initialized cleaner from Rust.
 */
public open class SocketAddrCRepr(
    public var v4: SockaddrIn? = null,
    public var v6: SockaddrIn6? = null,
) {
    public open fun asPtr(): ConstPtr = (constPtrFromRustCast(this)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
}

public fun socketAddr(addr: SocketAddr): Pair<SocketAddrCRepr, Int> =
    when (addr) {
        is SocketAddr.V4 -> {
            val (addr1) = addr
            // `sAddr` is stored as BE on all machine and the array is in BE order.
            // So the native endian conversion method is used so that it's never swapped.
            val sinAddr =
                run {
                    var sUn = Pair<SocketAddrCRepr, Int>(null as SocketAddrCRepr, 0)
                    sUn.sAddr = run {
                        val bytesTmp0 = addr1.ip().octets()
                        ((bytesTmp0[3].toUInt() shl 24) or (bytesTmp0[2].toUInt() shl 16) or (bytesTmp0[1].toUInt() shl 8) or bytesTmp0[0].toUInt())
                    }
                    InAddr(sUn = sUn)
                }
            val sockaddrIn = SockaddrIn(sinFamily = AF_INET, sinPort = addr1.port().toBe(), sinAddr = sinAddr, sinZero = List(8) { 0 })
            val sockaddr = SocketAddrCRepr(v4 = sockaddrIn)
            Pair(sockaddr, sizeOf(SOCKADDR_IN, typeLayoutT = NativeHandleTypeLayout<SockaddrIn>()))
        }
        is SocketAddr.V6 -> {
            val (addr2) = addr
            val sin6Addr =
                run {
                    var u = Pair<SocketAddrCRepr, Int>(null as SocketAddrCRepr, 0)
                    u.byte = addr2.ip().octets()
                    In6Addr(u = u)
                }
            val u2 =
                run {
                    val u1 = Pair<SocketAddrCRepr, Int>(null as SocketAddrCRepr, 0)
                    u1.sin6ScopeId = addr2.scopeId()
                    u1
                }
            val sockaddrIn6 = SockaddrIn6(sin6Family = AF_INET6, sin6Port = addr2.port().toBe(), sin6Addr = sin6Addr, sin6Flowinfo = addr2.flowinfo(), anonymous = u2)
            val sockaddr1 = SocketAddrCRepr(v6 = sockaddrIn6)
            Pair(sockaddr1, sizeOf(SOCKADDR_IN6, typeLayoutT = NativeHandleTypeLayout<SockaddrIn6>()))
        }
    }
