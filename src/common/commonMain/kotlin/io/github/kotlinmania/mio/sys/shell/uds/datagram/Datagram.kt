// port-lint: source sys/shell/uds.rs
package io.github.kotlinmania.mio.sys.shell.uds.datagram

import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixDatagram

public fun bindAddr(arg0: SocketAddr): Result<UnixDatagram, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun unbound(): Result<UnixDatagram, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun pair(): Result<Pair<UnixDatagram, UnixDatagram>, Error> {
    error("mio must be compiled with `os-poll` to run.")
}
