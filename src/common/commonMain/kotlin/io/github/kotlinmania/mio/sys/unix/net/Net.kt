// port-lint: source sys/unix/net.rs
package io.github.kotlinmania.mio.sys.unix.net

import io.github.kotlinmania.libc.fuchsia.AF_INET
import io.github.kotlinmania.libc.fuchsia.AF_INET6
import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.F_SETFL
import io.github.kotlinmania.libc.fuchsia.In6Addr
import io.github.kotlinmania.libc.fuchsia.InAddr
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOCK_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.SOCK_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOL_SOCKET
import io.github.kotlinmania.libc.fuchsia.SockaddrIn
import io.github.kotlinmania.libc.fuchsia.SockaddrIn6
import io.github.kotlinmania.libc.fuchsia.SockaddrStorage
import io.github.kotlinmania.libc.fuchsia.SocklenT
import io.github.kotlinmania.libc.fuchsia.close
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.setsockopt
import io.github.kotlinmania.libc.fuchsia.socket
import io.github.kotlinmania.libc.unix.newlib.SO_NOSIGPIPE
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV4
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV6
import io.github.kotlinmania.rustlang.core.num.fromBeUShort
import io.github.kotlinmania.rustlang.core.num.toBe
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.result.Result

public fun newIpSocket(addr: SocketAddr, socketType: CInt): Result<CInt, Error> {
    val domain =
        when (addr) {
            is SocketAddr.V4 -> AF_INET
            is SocketAddr.V6 -> AF_INET6
        }
    return newSocket(domain, socketType)
}

/**
 * Create a new non-blocking socket.
 */
public fun newSocket(domain: CInt, socketType: CInt): Result<CInt, Error> {
    val socketType1 = socketType or SOCK_NONBLOCK or SOCK_CLOEXEC
    // WASI doesn't have the concept of `fork`ing or `exec`ing processes, so
    // `SOCK_CLOEXEC` neither exists nor is relevant:
    val socketType2 = socketType1 or SOCK_NONBLOCK
    val socket =
        when (val tryResult = run {
            val res = socket(domain, socketType2, 0)
            if (res < 0) {
                Result.Err<CInt, Error>(Error.lastOsError())
            } else {
                Result.Ok<CInt, Error>(res)
            }
        }) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<CInt, Error>(tryResult.errValue()) }
    // Mimic `libstd` and set `SO_NOSIGPIPE` on apple systems.
    when (val matchVal = run {
        val res1 = setsockopt(socket, SOL_SOCKET, SO_NOSIGPIPE, (constPtrFromRustCast(1)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, sizeOf<CInt>(typeLayoutT = PrimitiveLayouts.I32).toUInt())
        if (res1 < 0) {
            Result.Err<CInt, Error>(Error.lastOsError())
        } else {
            Result.Ok<CInt, Error>(res1)
        }
    }) {
        is Result.Err -> {
            val err = matchVal.errValue()
            val unused = run {
                val res2 = close(socket)
                if (res2 < 0) {
                    Result.Err<CInt, Error>(Error.lastOsError())
                } else {
                    Result.Ok<CInt, Error>(res2)
                }
            }
            return Result.Err<CInt, Error>(err)
        }
        else -> {}
    }
    // Darwin (and others) doesn't have SOCK_NONBLOCK or SOCK_CLOEXEC.
    run {
        when (val matchVal1 = run {
            val res3 = fcntl(socket, F_SETFL, O_NONBLOCK)
            if (res3 < 0) {
                Result.Err<CInt, Error>(Error.lastOsError())
            } else {
                Result.Ok<CInt, Error>(res3)
            }
        }) {
            is Result.Err -> {
                val err1 = matchVal1.errValue()
                val unused = run {
                    val res4 = close(socket)
                    if (res4 < 0) {
                        Result.Err<CInt, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<CInt, Error>(res4)
                    }
                }
                return Result.Err<CInt, Error>(err1)
            }
            else -> {}
        }
        when (val matchVal2 = run {
            val res5 = fcntl(socket, F_SETFD, FD_CLOEXEC)
            if (res5 < 0) {
                Result.Err<CInt, Error>(Error.lastOsError())
            } else {
                Result.Ok<CInt, Error>(res5)
            }
        }) {
            is Result.Err -> {
                val err2 = matchVal2.errValue()
                val unused = run {
                    val res6 = close(socket)
                    if (res6 < 0) {
                        Result.Err<CInt, Error>(Error.lastOsError())
                    } else {
                        Result.Ok<CInt, Error>(res6)
                    }
                }
                return Result.Err<CInt, Error>(err2)
            }
            else -> {}
        }
    }
    return Result.Ok<CInt, Error>(socket)
}

/**
 * A type with the same memory layout as `libc.sockaddr`. Used in converting Rust level
 * SocketAddr* types into their system representation. The benefit of this specific
 * type over using `libc.sockaddrStorage` is that this type is exactly as large as it
 * needs to be and not a lot larger. And it can be initialized cleaner from Rust.
 */
public open class SocketAddrCRepr(
    public var v4: SockaddrIn? = null,
    public var v6: SockaddrIn6? = null,
) {
    public open fun asPtr(): ConstPtr = (constPtrFromRustCast(this)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
}

/**
 * Converts a Rust `SocketAddr` into the system representation.
 */
public fun socketAddr(addr: SocketAddr): Pair<SocketAddrCRepr, SocklenT> =
    when (addr) {
        is SocketAddr.V4 -> {
            val (addr1) = addr
            // `sAddr` is stored as BE on all machine and the array is in BE order.
            // So the native endian conversion method is used so that it's never swapped.
            val sinAddr =
                InAddr(sAddr = run {
                    val bytesTmp0 = addr1.ip().octets()
                    ((bytesTmp0[3].toUInt() shl 24) or (bytesTmp0[2].toUInt() shl 16) or (bytesTmp0[1].toUInt() shl 8) or bytesTmp0[0].toUInt())
                })
            val sockaddrIn = SockaddrIn(sinFamily = AF_INET.toUShort(), sinPort = addr1.port().toBe(), sinAddr = sinAddr, sinZero = List(8) { 0 }, sinLen = 0)
            val sockaddr = SocketAddrCRepr(v4 = sockaddrIn)
            val socklen = sizeOf<SockaddrIn>(typeLayoutT = NativeHandleTypeLayout<SockaddrIn>()).toUInt()
            Pair(sockaddr, socklen)
        }
        is SocketAddr.V6 -> {
            val (addr2) = addr
            val sockaddrIn6 = SockaddrIn6(sin6Family = AF_INET6.toUShort(), sin6Port = addr2.port().toBe(), sin6Addr = In6Addr(s6Addr = addr2.ip().octets()), sin6Flowinfo = addr2.flowinfo(), sin6ScopeId = addr2.scopeId(), sin6Len = 0)
            val sockaddr1 = SocketAddrCRepr(v6 = sockaddrIn6)
            val socklen1 = sizeOf<SockaddrIn6>(typeLayoutT = NativeHandleTypeLayout<SockaddrIn6>()).toUInt()
            Pair(sockaddr1, socklen1)
        }
    }

/**
 * Converts a `libc.sockaddr` compatible struct into a native Rust `SocketAddr`.
 *
 * # Safety
 *
 * `storage` must have the `ssFamily` field correctly initialized.
 * `storage` must be initialised to a `sockaddrIn` or `sockaddrIn6`.
 */
public fun toSocketAddr(storage: ConstPtr): Result<SocketAddr, Error> =
    when ((rustDerefPtr<SockaddrStorage>(storage).ssFamily).toInt()) {
        AF_INET -> {
            // Safety: if the ssFamily field is AF_INET then storage must be a sockaddrIn.
            val addr: SockaddrIn = rustDerefPtr<SockaddrIn>((ConstPtr(storage.rawAddress, storage.rawMeta)))
            val ip = Ipv4Addr.from(addr.sinAddr.sAddr.toNeBytes())
            val port = fromBeUShort(addr.sinPort)
            Result.Ok<SocketAddr, Error>(SocketAddr.V4(SocketAddrV4.new(ip, port)))
        }
        AF_INET6 -> {
            // Safety: if the ssFamily field is AF_INET6 then storage must be a sockaddrIn6.
            val addr1: SockaddrIn6 = rustDerefPtr<SockaddrIn6>((ConstPtr(storage.rawAddress, storage.rawMeta)))
            val ip1 = Ipv6Addr.from(addr1.sin6Addr.s6Addr)
            val port1 = fromBeUShort(addr1.sin6Port)
            Result.Ok<SocketAddr, Error>(SocketAddr.V6(SocketAddrV6.new(ip1, port1, addr1.sin6Flowinfo, addr1.sin6ScopeId)))
        }
        else -> Result.Err<SocketAddr, Error>(Error.from(ErrorKind.InvalidInput))
    }
