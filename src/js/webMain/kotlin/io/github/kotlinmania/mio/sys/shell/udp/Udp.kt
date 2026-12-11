// port-lint: source sys/shell/udp.rs
package io.github.kotlinmania.mio.sys.shell.udp

import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.UdpSocket
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result

public fun bind(arg0: SocketAddr): Result<UdpSocket, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun onlyV6(arg0: UdpSocket): Result<Boolean, Error> {
    error("mio must be compiled with `os-poll` to run.")
}
