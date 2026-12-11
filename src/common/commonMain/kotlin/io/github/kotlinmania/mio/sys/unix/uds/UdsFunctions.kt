package io.github.kotlinmania.mio.sys.unix.uds

import io.github.kotlinmania.libc.fuchsia.AF_UNIX
import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.F_SETFL
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SOCK_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.SOCK_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.SockaddrUn
import io.github.kotlinmania.libc.fuchsia.SocklenT
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.socketpair
import io.github.kotlinmania.rustlang.core.ffi.primitives.CInt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.cast
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.copyNonoverlapping
import io.github.kotlinmania.rustlang.core.ptr.mutptr.add
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.std.os.fd.FromRawFd

/**
 * Get the `sunPath` field offset of `sockaddrUn` for the target OS.
 *
 * On Linux, this function equates to the same value as
 * `sizeOf<saFamilyT>()`, but some other implementations include
 * other fields before `sunPath`, so the expression more portably
 * describes the size of the address structure.
 */
internal fun pathOffset(sockaddr: SockaddrUn): Int {
    val base = (constPtrFromRustCast(sockaddr)).rawAddress.toInt()
    val path = (constPtrFromRustCast(sockaddr.sunPath)).rawAddress.toInt()
    return path - base
}

/**
 * Converts a Rust `SocketAddr` into the system representation.
 */
internal fun unixAddr(address: SocketAddr): Pair<SockaddrUn, SocklenT> {
    // SAFETY: `libc.sockaddrUn` zero filled is properly initialized.
    //
    // `0` is a valid value for `sockaddrUn.sunFamily`; it is
    // `libc.AF_UNSPEC`.
    //
    // `[0; 108]` is a valid value for `sockaddrUn.sunPath`; it begins an
    // abstract path.
    val sockaddr = Pair<SockaddrUn, SocklenT>(null as SockaddrUn, 0u)
    sockaddr.sunFamily = AF_UNIX.toUShort()
    var offset = 0
    val addr =
        run {
            val matchVal = address.asPathname()
            when {
                matchVal != null -> {
                    val path = matchVal
                    path.asOsStr().encodeToByteArray().map { it.toUByte() }
                }
                matchVal == null -> when (val matchVal1 = address.asAbstractName()) {
                    null -> UNNAMED_ADDRESS
                    else -> {
                        val name = matchVal1
                        offset += 1
                        name
                    }
                }
                else -> UNNAMED_ADDRESS
            }
        }
    // SAFETY: `addr` and `sockaddr.sunPath` are not overlapping and both point
    // to valid memory.
    // SAFETY: since `addr` is a valid Unix address, it must not be larger than
    // `SUN_LEN` bytes, thus we won't overwrite the size of sockaddr.sunPath.
    // SAFETY: null byte is already written because we zeroed the address above.
    check(offset + addr.size <= sockaddr.sunPath.len())
    copyNonoverlapping(addr.asPtr(), sockaddr.sunPath.asMutPtr().add(offset).cast(), addr.size, typeLayoutT = PrimitiveLayouts.U8)
    var addrlen = pathOffset(sockaddr) + addr.size
    // +1 for null byte at the end of the path, not needed for abstract
    // namespaces (which start with a null byte).
    when (addr.firstOrNull()) {
        0u.toUByte() -> {}
        null -> {}
        else -> addrlen += 1
    }
    // SAFETY: the length is fine to cast to `socklenT` as it's 32 bits and the
    // address can be at most `SUN_LEN` bytes.
    return Pair(sockaddr, addrlen)
}

internal fun <T> pair(flags: CInt, fromRawFdTFn: (Any?) -> Any?): Result<Pair<T, T>, Error> where T : FromRawFd {
    val flags1 = flags or SOCK_NONBLOCK or SOCK_CLOEXEC
    val fds = MutableList(2) { -1 }
    when (val tryResult = run {
        val res = socketpair(AF_UNIX, flags1, 0, fds.asMutPtr())
        if (res < 0) {
            Result.Err<Pair<T, T>, Error>(Error.lastOsError())
        } else {
            Result.Ok<Pair<T, T>, Error>(res)
        }
    }) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Pair<T, T>, Error>(tryResult.errValue())
    }
    val pair = Pair(fromRawFdTFn(fds[0]), fromRawFdTFn(fds[1]))
    // Darwin (and others) doesn't have SOCK_NONBLOCK or SOCK_CLOEXEC.
    //
    // In order to set those flags, additional `fcntl` sys calls must be
    // performed. If a `fnctl` fails after the sockets have been created,
    // the file descriptors will leak. Creating `pair` above ensures that if
    // there is an error, the file descriptors are closed.
    run {
        when (val tryResult = run {
            val res1 = fcntl(fds[0], F_SETFL, O_NONBLOCK)
            if (res1 < 0) {
                Result.Err<Pair<T, T>, Error>(Error.lastOsError())
            } else {
                Result.Ok<Pair<T, T>, Error>(res1)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Pair<T, T>, Error>(tryResult.errValue())
        }
        when (val tryResult = run {
            val res2 = fcntl(fds[0], F_SETFD, FD_CLOEXEC)
            if (res2 < 0) {
                Result.Err<Pair<T, T>, Error>(Error.lastOsError())
            } else {
                Result.Ok<Pair<T, T>, Error>(res2)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Pair<T, T>, Error>(tryResult.errValue())
        }
        when (val tryResult = run {
            val res3 = fcntl(fds[1], F_SETFL, O_NONBLOCK)
            if (res3 < 0) {
                Result.Err<Pair<T, T>, Error>(Error.lastOsError())
            } else {
                Result.Ok<Pair<T, T>, Error>(res3)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Pair<T, T>, Error>(tryResult.errValue())
        }
        when (val tryResult = run {
            val res4 = fcntl(fds[1], F_SETFD, FD_CLOEXEC)
            if (res4 < 0) {
                Result.Err<Pair<T, T>, Error>(Error.lastOsError())
            } else {
                Result.Ok<Pair<T, T>, Error>(res4)
            }
        }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Pair<T, T>, Error>(tryResult.errValue())
        }
    }
    return Result.Ok<Pair<T, T>, Error>(pair)
}
