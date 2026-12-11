package io.github.kotlinmania.mio.sys.unix.uds

import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.std.path.Path

public class UdsInlineTests {
    @kotlin.test.Test
    public fun pathnameAddress() {
        val PATH: String = "./foo/bar.txt"
        val PATH_LEN: Int = 13
        // Pathname addresses do have a null terminator, so `socklen` is
        // expected to be `PATH_LEN` + `offset` + 1.
        val address = SocketAddr.fromPathname(Path.new(PATH)).unwrap()
        val (sockaddr, actual) = unixAddr(address)
        val offset = pathOffset(sockaddr)
        val expected = PATH_LEN + offset + 1
        check(expected.toUInt() == actual)
    }
}
