// port-lint: source sys/shell/uds.rs
package io.github.kotlinmania.mio.sys.shell.uds.stream

import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.unix.net.UnixStream

public fun connectAddr(arg0: SocketAddr): Result<UnixStream, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

// Emscripten has no `socketpair(2)` (no `uvSocketpair` exposed by node).
public fun pair(): Result<Pair<UnixStream, UnixStream>, Error> {
    error("mio must be compiled with `os-poll` to run.")
}
