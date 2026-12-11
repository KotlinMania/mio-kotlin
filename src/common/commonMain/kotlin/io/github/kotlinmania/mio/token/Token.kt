// port-lint: source token.rs
package io.github.kotlinmania.mio.token

import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout

/**
 * Associates readiness events with [event.Source]s.
 *
 * `Token` is a wrapper around `Int` and is used as an argument to
 * [Registry.register] and [Registry.reregister].
 *
 * See [Poll] for more documentation on polling.
 *
 * [event.Source]: ./event/trait.Source.html
 * [Poll]: struct.Poll.html
 * [Registry.register]: struct.Registry.html#method.register
 * [Registry.reregister]: struct.Registry.html#method.reregister
 *
 * # Example
 *
 * Using `Token` to track which socket generated the event. In this example,
 * `HashMap` is used, but usually something like [slab] is better.
 *
 * [slab]: https://crates.io/crates/slab
 *
 * # use std.error.Error;
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * # // WASI does not yet support multithreading:
 * # if cfg(targetOs = "wasi") ( return Ok(()) )
 * use mio::(Events, Interest, Poll, Token);
 * use mio.net.TcpListener;
 *
 * use std.thread;
 * use std.io::(self, Read);
 * use std.collections.HashMap;
 *
 * // After this number of sockets is accepted, the server will shutdown.
 * const MAX_SOCKETS: Int = 32;
 *
 * // Pick a token that will not be used by any other socket and use that one
 * // for the listener.
 * const LISTENER: Token = Token(1024);
 *
 * // Used to store the sockets.
 * let mut sockets = HashMap.new();
 *
 * // This is used to generate a unique token for a socket
 * let mut nextSocketIndex = 0;
 *
 * // The `Poll` instance
 * let mut poll = Poll.new()?;
 *
 * // Tcp listener
 * let mut listener = TcpListener.bind("127.0.0.1:0".parse()?)?;
 *
 * // Register the listener
 * poll.registry().register(listener, LISTENER, Interest.Readable)?;
 *
 * // Spawn a thread that will connect a bunch of sockets then close them
 * let addr = listener.localAddr()?;
 * thread.spawn(move || (
 *     use std.net.TcpStream;
 *
 *     // +1 here is to connect an extra socket to signal the socket to close
 *     for _ in 0..(MAX_SOCKETS+1) (
 *         // Connect then drop the socket
 *         let _ = TcpStream.connect(addr).unwrap();
 *     )
 * ));
 *
 * // Event storage
 * let mut events = Events.withCapacity(1024);
 *
 * // Read buffer, this will never actually get filled
 * let mut buf = [0; 256];
 *
 * // The main event loop
 * loop (
 *     // Wait for events
 *     poll.poll(events, None)?;
 *
 *     for event in &events (
 *         match event.token() (
 *             LISTENER => (
 *                 // Perform operations in a loop until `WouldBlock` is
 *                 // encountered.
 *                 loop (
 *                     match listener.accept() (
 *                         Ok((mut socket, _)) => (
 *                             // Shutdown the server
 *                             if nextSocketIndex == MAX_SOCKETS (
 *                                 return Ok(());
 *                             )
 *
 *                             // Get the token for the socket
 *                             let token = Token(nextSocketIndex);
 *                             nextSocketIndex += 1;
 *
 *                             // Register the new socket w/ poll
 *                             poll.registry().register(socket, token, Interest.Readable)?;
 *
 *                             // Store the socket
 *                             sockets.insert(token, socket);
 *                         )
 *                         Err(ref e) if e.kind() == io.ErrorKind.WouldBlock => (
 *                             // Socket is not ready anymore, stop accepting
 *                             break;
 *                         )
 *                         e => panic("err=(:?)", e), // Unexpected error
 *                     )
 *                 )
 *             )
 *             token => (
 *                 // Always operate in a loop
 *                 loop (
 *                     match sockets.getMut(&token).unwrap().read(buf) (
 *                         Ok(0) => (
 *                             // Socket is closed, remove it from the map
 *                             sockets.remove(&token);
 *                             break;
 *                         )
 *                         // Data is not actually sent in this example
 *                         Ok(_) => unreachable(),
 *                         Err(ref e) if e.kind() == io.ErrorKind.WouldBlock => (
 *                             // Socket is not ready anymore, stop reading
 *                             break;
 *                         )
 *                         e => panic("err=(:?)", e), // Unexpected error
 *                     )
 *                 )
 *             )
 *         )
 *     )
 * )
 * # )
 * ```kotlin
 */
public open class Token(
    public var value: Int,
) {
    public var field0: Int
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Token = Token(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Token) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Token(value=$value)"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Token> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Token",
                    fields = listOf(
                        FieldSpec("value", 4L, 4L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Token(
                        (PrimitiveLayouts.USIZE32).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.USIZE32).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<Token> = TYPE_LAYOUT
    }
}

public fun Int.Companion.from(value: Token): Int = value.value
