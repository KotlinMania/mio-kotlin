// port-lint: source sys/unix/sourcefd.rs
package io.github.kotlinmania.mio.sys.unix.sourcefd

import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.poll.Registry
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.os.fd.RawFd

/**
 * Adapter for [RawFd] providing an [event.Source] implementation.
 *
 * `SourceFd` enables registering any type with an FD with [Poll].
 *
 * While only implementations for TCP and UDP are provided, Mio supports
 * registering any FD that can be registered with the underlying OS selector.
 * `SourceFd` provides the necessary bridge.
 *
 * Note that `SourceFd` takes a `RawFd`. This is because `SourceFd` **does
 * not** take ownership of the FD. Specifically, it will not manage any
 * lifecycle related operations, such as closing the FD on drop. It is expected
 * that the `SourceFd` is constructed right before a call to
 * [Registry.register]. See the examples for more detail.
 *
 * [event.Source]: ../event/trait.Source.html
 * [Poll]: ../struct.Poll.html
 * [Registry.register]: ../struct.Registry.html#method.register
 *
 * # Examples
 *
 * Basic usage.
 *
 * # use std.error.Error;
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * use mio::(Interest, Poll, Token);
 * @cfg(unix)
 * use mio.unix.SourceFd;
 * @cfg(targetOs = "wasi")
 * use mio.wasi.SourceFd;
 *
 * use std.os.fd.AsRawFd;
 * use std.net.TcpListener;
 *
 * // Bind a std listener
 * let listener = TcpListener.bind("127.0.0.1:0")?;
 *
 * let poll = Poll.new()?;
 *
 * // Register the listener
 * poll.registry().register(
 *     SourceFd(&listener.asRawFd()),
 *     Token(0),
 *     Interest.Readable)?;
 * #     Ok(())
 * # )
 * ```kotlin
 *
 * Implementing [event.Source] for a custom type backed by a [RawFd].
 *
 * import mio.{ event, Interest, Registry, Token };
 * @cfg(unix)
 * import mio.unix.SourceFd;
 * @cfg(targetOs = "wasi")
 * import mio.wasi.SourceFd;
 *
 * import std.os.fd.RawFd;
 * import std.io;
 *
 * pub struct MyIo (
 * fd: RawFd,
 * )
 *
 * impl event.Source for MyIo (
 * fun register(self, registry: Registry, token: Token, interests: Interest)
 * -> io.Result<Unit>
 *     (
 * SourceFd(self.fd).register(registry, token, interests)
 *     )
 *
 * fun reregister(self, registry: Registry, token: Token, interests: Interest)
 * -> io.Result<Unit>
 *     (
 * SourceFd(self.fd).reregister(registry, token, interests)
 *     )
 *
 *     fn deregister(self, registry: &Registry) -> io.Result<()> (
 * SourceFd(self.fd).deregister(registry)
 *     )
 * )
 * ```
 */
public open class SourceFd(
    public var value: RawFd,
) : Source {
    public var field0: RawFd
        get() = value
        set(v) {
            value = v
        }

    override fun toString(): String = "SourceFd(value=$value)"

    public override fun register(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = registry.selector().register(this.value, token, interests)

    public override fun reregister(registry: Registry, token: Token, interests: Interest): Result<Unit, Error> = registry.selector().reregister(this.value, token, interests)

    public override fun deregister(registry: Registry): Result<Unit, Error> = registry.selector().deregister(this.value)

    public companion object
}
