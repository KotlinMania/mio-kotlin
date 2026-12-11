// port-lint: source sys/shell/uds.rs
package io.github.kotlinmania.mio.sys.shell.uds.listener

import io.github.kotlinmania.mio.net.uds.stream.UnixStream
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixListener

public fun bindAddr(arg0: SocketAddr): Result<UnixListener, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun accept(arg0: UnixListener): Result<Pair<UnixStream, SocketAddr>, Error> {
    error("mio must be compiled with `os-poll` to run.")
}
