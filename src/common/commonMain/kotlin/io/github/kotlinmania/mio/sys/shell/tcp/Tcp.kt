// port-lint: source sys/shell/tcp.rs
package io.github.kotlinmania.mio.sys.shell.tcp

import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.net.TcpListener
import io.github.kotlinmania.rustlang.core.net.TcpStream
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result

public fun newForAddr(arg0: SocketAddr): Result<Int, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun bind(arg0: TcpListener, arg1: SocketAddr): Result<Unit, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun connect(arg0: TcpStream, arg1: SocketAddr): Result<Unit, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun listen(arg0: TcpListener, arg1: Int): Result<Unit, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun setReuseaddr(arg0: TcpListener, arg1: Boolean): Result<Unit, Error> {
    error("mio must be compiled with `os-poll` to run.")
}

public fun accept(arg0: TcpListener): Result<Pair<TcpStream, SocketAddr>, Error> {
    error("mio must be compiled with `os-poll` to run.")
}
