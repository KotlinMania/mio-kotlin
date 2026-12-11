package io.github.kotlinmania.mio.sys.unix.uds

import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.std.os.android.net.SocketAddrExt

public class UdsAndroidNativeInlineTests {
    @kotlin.test.Test
    public fun abstractAddress() {
        val PATH: List<UByte> = listOf(0u.toUByte(), 116u.toUByte(), 111u.toUByte(), 107u.toUByte(), 105u.toUByte(), 111u.toUByte())
        val PATH_LEN: Int = 6
        // Abstract addresses do not have a null terminator, so `socklen` is
        // expected to be `PATH_LEN` + `offset`.
        val address = SocketAddr.fromAbstractName(PATH).unwrap()
        val (sockaddr, actual) = unixAddr(address)
        val offset = pathOffset(sockaddr)
        val expected = PATH_LEN + offset
        check(expected.toUInt() == actual)
    }
}
