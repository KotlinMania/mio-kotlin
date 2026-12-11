// port-lint: source poll.rs
package io.github.kotlinmania.mio.poll

import io.github.kotlinmania.mio.event.events.Events
import io.github.kotlinmania.mio.event.source.Source
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.log
import io.github.kotlinmania.mio.sys.windows.selector.Selector
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.trace
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.swap
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.os.fd.AsFd
import io.github.kotlinmania.rustlang.std.os.fd.BorrowedFd
import io.github.kotlinmania.rustlang.std.os.fd.RawFd
import io.github.kotlinmania.rustlang.std.os.fd.asRawFd

/**
 * Polls for readiness events on all registered values.
 *
 * `Poll` allows a program to monitor a large number of [event.Source]s,
 * waiting until one or more become "ready" for some class of operations; e.g.
 * reading and writing. An event source is considered ready if it is possible
 * to immediately perform a corresponding operation; e.g. [read] or
 * [write].
 *
 * To use `Poll`, an `event.Source` must first be registered with the `Poll`
 * instance using the [register] method on its associated `Register`,
 * supplying readiness interest. The readiness interest tells `Poll` which
 * specific operations on the handle to monitor for readiness. A `Token` is
 * also passed to the [register] function. When `Poll` returns a readiness
 * event, it will include this token.  This associates the event with the
 * event source that generated the event.
 *
 * [event.Source]: ./event/trait.Source.html
 * [read]: ./net/struct.TcpStream.html#method.read
 * [write]: ./net/struct.TcpStream.html#method.write
 * [register]: struct.Registry.html#method.register
 *
 * # Examples
 *
 * A basic example -- establishing a `TcpStream` connection.
 *
 * # use std.error.Error;
 * # fn main() -> Result<(), Holder<dynamic Error>> (
 * use mio::(Events, Poll, Interest, Token);
 * use mio.net.TcpStream;
 *
 * use std.net::(self, SocketAddr);
 *
 * // Bind a server socket to connect to.
 * let addr: SocketAddr = "127.0.0.1:0".parse()?;
 * let server = net.TcpListener.bind(addr)?;
 *
 * // Construct a new `Poll` handle as well as the `Events` we'll store into
 * let mut poll = Poll.new()?;
 * let mut events = Events.withCapacity(1024);
 *
 * // Connect the stream
 * let mut stream = TcpStream.connect(server.localAddr()?)?;
 *
 * // Register the stream with `Poll`
 * poll.registry().register(stream, Token(0), Interest.Readable | Interest.Writable)?;
 *
 * // Wait for the socket to become ready. This has to happen in a loop to
 * // handle spurious wakeups.
 * loop (
 *     poll.poll(events, None)?;
 *
 *     for event in &events (
 *         if event.token() == Token(0) && event.isWritable() (
 *             // The socket connected (probably, it could still be a spurious
 *             // wakeup)
 *             return Ok(());
 *         )
 *     )
 * )
 * # )
 * ```kotlin
 *
 * Using `Poll` provides a portable interface across supported platforms as
 * long as the caller takes the following into consideration:
 *
 * # # # Spurious events
 *
 * [Poll.poll] may return readiness events even if the associated
 * event source is not actually ready.Given the same code, this may
 * happen more on some platforms than others.It is important to never assume
 * that, just because a readiness event was received, that the associated
 * operation will succeed as well.
 *
 * If operation fails with [WouldBlock], then the caller should not treat
 * this as an error, but instead should wait until another readiness event is
 * received.
 *
 * # # # Draining readiness
 *
 * Once a readiness event is received, the corresponding operation must be
 * performed repeatedly until it returns [WouldBlock]. Unless this is done,
 * there is no guarantee that another readiness event will be delivered, even
 * if further data is received for the event source.
 *
 * [WouldBlock]: std.io.ErrorKind.WouldBlock
 *
 * # # # Readiness operations
 *
 * The only readiness operations that are guaranteed to be present on all
 * supported platforms are [readable] and [writable]. All other readiness
 * operations may have false negatives and as such should be considered
 * **hints**. This means that if a socket is registered with [readable]
 * interest and either an error or close is received, a readiness event will
 * be generated for the socket, but it **may** only include `readable`
 * readiness.Also note that, given the potential for spurious events,
 * receiving a readiness event with `readClosed`, `writeClosed`, or `error`
 * doesn't actually mean that a `read` on the socket will return a result
 * matching the readiness event.
 *
 * In other words, portable programs that explicitly check for [readClosed],
 * [writeClosed], or [error] readiness should be doing so as an
 * * * optimization * * and always be able to handle an error or close situation
 * when performing the actual read operation.
 *
 * [readable]: ./event/struct.Event.html#method.isReadable
 * [writable]: ./event/struct.Event.html#method.isWritable
 * [error]: ./event/struct.Event.html#method.isError
 * [readClosed]: ./event/struct.Event.html#method.isReadClosed
 * [writeClosed]: ./event/struct.Event.html#method.isWriteClosed
 *
 * # # # Registering handles
 *
 * Unless otherwise noted, it should be assumed that types implementing
 * [event.Source] will never become ready unless they are registered with
 * `Poll`.
 *
 * For example:
 *
 * import mio.{ Poll, Interest, Token };
 * import mio.net.TcpStream;
 * import std.net.SocketAddr;
 * import std.time.Duration;
 * import std.thread;
 *
 * val address: SocketAddr = "127.0.0.1:0".parse();
 * val listener = net.TcpListener.bind(address);
 * val sock = TcpStream.connect(listener.localAddr());
 *
 * thread.sleep(Duration.fromSecs(1));
 *
 * val poll = Poll.new();
 *
 * poll.registry().register(sock, Token(0), Interest.READABLE | Interest.WRITABLE);
 * ```
 *
 * ### Dropping `Poll`
 *
 * When the `Poll` instance is dropped it may cancel in-flight operations for
 * the registered [event sources], meaning that no further events for them may
 * be received. It also means operations on the registered event sources may no
 * longer work. It is up to the user to keep the `Poll` instance alive while
 * registered event sources are being used.
 *
 * [event sources]: ./event/trait.Source.html
 *
 * ### Accessing raw fd/socket/handle
 *
 * Mio makes it possible for many types to be converted into a raw file
 * descriptor (fd, Unix), socket (Windows) or handle (Windows). This makes it
 * possible to support more operations on the type than Mio supports, for
 * example it makes [mio-aio] possible. However accessing the raw fd is not
 * without it's pitfalls.
 *
 * Specifically performing I/O operations outside of Mio on these types (via
 * the raw fd) has unspecified behaviour. It could cause no more events to be
 * generated for the type even though it returned `WouldBlock` (in an operation
 * directly accessing the fd). The behaviour is OS specific and Mio can only
 * guarantee cross-platform behaviour if it can control the I/O.
 *
 * [mio-aio]: https://github.com/asomers/mio-aio
 *
 * *The following is **not** guaranteed, just a description of the current
 * situation!* Mio is allowed to change the following without it being considered
 * a breaking change, don't depend on this, it's just here to inform the user.
 * Currently the kqueue and epoll implementation support direct I/O operations
 * on the fd without Mio's knowledge. Windows however needs **all** I/O
 * operations to go through Mio otherwise it is not able to update it's
 * internal state properly and won't generate events.
 *
 * ### Polling without registering event sources
 *
 * *The following is **not** guaranteed, just a description of the current
 * situation!* Mio is allowed to change the following without it being
 * considered a breaking change, don't depend on this, it's just here to inform
 * the user. On platforms that use epoll, kqueue or IOCP (see implementation
 * notes below) polling without previously registering [event sources] will
 * result in sleeping forever, only a process signal will be able to wake up
 * the thread.
 *
 * On WASM/WASI this is different as it doesn't support process signals,
 * furthermore the WASI specification doesn't specify a behaviour in this
 * situation, thus it's up to the implementation what to do here. As an
 * example, the wasmtime runtime will return `EINVAL` in this situation, but
 * different runtimes may return different results. If you have further
 * insights or thoughts about this situation (and/or how Mio should handle it)
 * please add you comment to [pull request#1580].
 *
 * [pull request#1580]: https://github.com/tokio-rs/mio/pull/1580
 *
 * # Implementation notes
 *
 * `Poll` is backed by the selector provided by the operating system.
 *
 * |      OS       |  Selector |
 * |---------------|-----------|
 * | Android       | [epoll]   |
 * | DragonFly BSD | [kqueue]  |
 * | FreeBSD       | [kqueue]  |
 * | iOS           | [kqueue]  |
 * | illumos       | [epoll]   |
 * | Linux         | [epoll]   |
 * | NetBSD        | [kqueue]  |
 * | OpenBSD       | [kqueue]  |
 * | Solaris       | [event ports] |
 * | Windows       | [IOCP]    |
 * | macOS         | [kqueue]  |
 *
 * On all supported platforms, socket operations are handled by using the
 * system selector. Platform specific extensions (e.g. [SourceFd]) allow
 * accessing other features provided by individual system selectors. For
 * example, Linux's [signalfd] feature can be used by registering the FD with
 * `Poll` via [SourceFd].
 *
 * On all platforms except windows, a call to [Poll.poll] is mostly just a
 * direct call to the system selector. However, [IOCP] uses a completion model
 * instead of a readiness model. In this case, `Poll` must adapt the completion
 * model Mio's API. While non-trivial, the bridge layer is still quite
 * efficient. The most expensive part being calls to `read` and `write` require
 * data to be copied into an intermediate buffer before it is passed to the
 * kernel.
 *
 * [epoll]: https://man7.org/linux/man-pages/man7/epoll.7.html
 * [event ports]: https://docs.oracle.com/cd/E88353_01/html/E37843/port-create-3c.html
 * [kqueue]: https://www.freebsd.org/cgi/man.cgi?query=kqueue&sektion=2
 * [IOCP]: https://docs.microsoft.com/en-us/windows/win32/fileio/i-o-completion-ports
 * [signalfd]: https://man7.org/linux/man-pages/man2/signalfd.2.html
 * [SourceFd]: unix/struct.SourceFd.html
 * [Poll.poll]: struct.Poll.html#method.poll
 */
public open class Poll(
    internal var registry: Registry,
) : AsRawFd {
    /**
     * Returns a `Registry` which can be used to register
     * `event.Source`s.
     */
    public open fun registry(): Registry = this.registry

    /**
     * Wait for readiness events
     *
     * Blocks the current thread and waits for readiness events for any of the
     * [event.Source]s that have been registered with this `Poll` instance.
     * The function will block until either at least one readiness event has
     * been received or `timeout` has elapsed. A `timeout` of `None` means that
     * `poll` will block until a readiness event has been received.
     *
     * The supplied `events` will be cleared and newly received readiness events
     * will be pushed onto the end. At most `events.capacity()` events will be
     * returned. If there are further pending readiness events, they will be
     * returned on the next call to `poll`.
     *
     * A single call to `poll` may result in multiple readiness events being
     * returned for a single event source. For example, if a TCP socket becomes
     * both readable and writable, it may be possible for a single readiness
     * event to be returned with both [readable] and [writable] readiness
     * **OR** two separate events may be returned, one with [readable] set
     * and one with [writable] set.
     *
     * Note that the `timeout` will be rounded up to the system clock
     * granularity (usually 1ms), and kernel scheduling delays mean that
     * the blocking interval may be overrun by a small amount. A timeout
     * of [Duration.Zero] is not affected by this rounding.
     *
     * See the [struct] level documentation for a higher level discussion of
     * polling.
     *
     * [event.Source]: ./event/trait.Source.html
     * [readable]: struct.Interest.html#associatedconstant.READABLE
     * [writable]: struct.Interest.html#associatedconstant.WRITABLE
     * [struct]: struct.Poll.html
     * [iter]: ./event/struct.Events.html#method.iter
     *
     * # Notes
     *
     * This returns any errors without attempting to retry, previous versions
     * of Mio would automatically retry the poll call if it was interrupted
     * (if `EINTR` was returned).
     *
     * Currently if the `timeout` elapses without any readiness events
     * triggering this will return `Ok(())`. However we're not guaranteeing
     * this behaviour as this depends on the OS.
     *
     * # Examples
     *
     * A basic example -- establishing a `TcpStream` connection.
     *
     * # use std.error.Error;
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * # // WASI does not yet support multithreading:
     * # if cfg(targetOs = "wasi") ( return Ok(()) )
     * use mio::(Events, Poll, Interest, Token);
     * use mio.net.TcpStream;
     *
     * use std.net::(TcpListener, SocketAddr);
     * use std.thread;
     *
     * // Bind a server socket to connect to.
     * let addr: SocketAddr = "127.0.0.1:0".parse()?;
     * let server = TcpListener.bind(addr)?;
     * let addr = server.localAddr()?.clone();
     *
     * // Spawn a thread to accept the socket
     * thread.spawn(move || (
     *     let _ = server.accept();
     * ));
     *
     * // Construct a new `Poll` handle as well as the `Events` we'll store into
     * let mut poll = Poll.new()?;
     * let mut events = Events.withCapacity(1024);
     *
     * // Connect the stream
     * let mut stream = TcpStream.connect(addr)?;
     *
     * // Register the stream with `Poll`
     * poll.registry().register(
     *     stream,
     *     Token(0),
     *     Interest.Readable | Interest.Writable)?;
     *
     * // Wait for the socket to become ready. This has to happen in a loop to
     * // handle spurious wakeups.
     * loop (
     *     poll.poll(events, None)?;
     *
     *     for event in &events (
     *         if event.token() == Token(0) && event.isWritable() (
     *             // The socket connected (probably, it could still be a spurious
     *             // wakeup)
     *             return Ok(());
     *         )
     *     )
     * )
     * # )
     * ```kotlin
     * [class]: #
     * ```
     */
    public open fun poll(events: Events, timeout: Duration?): Result<Unit, Error> = this.registry.selector.select(events.sys(), timeout)

    public open fun asRawFd(): RawFd = this.registry.asRawFd()

    public open fun fmt(fmt: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            debugStructNew(fmt, "Poll").finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        /**
         * Return a new `Poll` handle.
         *
         * This function will make a syscall to the operating system to create
         * the system selector. If this syscall fails, `Poll.new` will return
         * with the error.
         *
         * close-on-exec flag is set on the file descriptors used by the selector to prevent
         * leaking it to executed processes.
         *
         * See [struct] level docs for more details.
         *
         * [struct]: struct.Poll.html
         *
         * # Examples
         *
         * ```kotlin
         * import io.github.kotlinmania.rustlang.core.result.Result
         * import io.github.kotlinmania.rustlang.core.time.Duration
         * import mio.Events
         * import mio.Poll
         *
         * var poll1 = run {
         *     val matchVal = Poll.new()
         *     when (matchVal) { is Result.Ok<*, *> -> {
         *         val poll = matchVal.okValue()
         *         poll
         *     }; is Result.Err<*, *> -> {
         *         val e = matchVal.errValue()
         *         error("failed to create Poll instance; err=$e")
         *     } }
         * }
         * // Create a structure to receive polled events
         * var events = Events.withCapacity(1024)
         * // Wait for events, but none will be received because no
         * // `event.Source`s have been registered with this `Poll` instance.
         * when (val tryResult = poll1.poll(events, Duration.fromMillis(500))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
         * check(events.isEmpty())
         * return Result.Ok(Unit)
         * ```
         */
        public fun new(): Result<Poll, Error> = Selector.new().map({ selector -> Poll(registry = Registry(selector = selector, hasWaker = AtomicBool.new(false))) })
    }
}

/**
 * Registers I/O resources.
 */
public open class Registry(
    internal var selector: Selector,
    /**
     * Whether this selector currently has an associated waker.
     */
    public var hasWaker: AtomicBool,
) : AsFd,
    AsRawFd {
    /**
     * Register an [event.Source] with the `Poll` instance.
     *
     * Once registered, the `Poll` instance will monitor the event source for
     * readiness state changes. When it notices a state change, it will return
     * a readiness event for the handle the next time [poll] is called.
     *
     * See [Poll] docs for a high level overview.
     *
     * # Arguments
     *
     * `source: S: event.Source`: This is the source of events that the
     * `Poll` instance should monitor for readiness state changes.
     *
     * `token: Token`: The caller picks a token to associate with the socket.
     * When [poll] returns an event for the handle, this token is included.
     * This allows the caller to map the event to its source. The token
     * associated with the `event.Source` can be changed at any time by
     * calling [reregister].
     *
     * See documentation on [Token] for an example showing how to pick
     * [Token] values.
     *
     * `interest: Interest`: Specifies which operations `Poll` should monitor
     * for readiness. `Poll` will only return readiness events for operations
     * specified by this argument.
     *
     * If a socket is registered with readable interest and the socket becomes
     * writable, no event will be returned from [poll].
     *
     * The readiness interest for an `event.Source` can be changed at any time
     * by calling [reregister].
     *
     * # Notes
     *
     * Callers must ensure that if a source being registered with a `Poll`
     * instance was previously registered with that `Poll` instance, then a
     * call to [deregister] has already occurred. Consecutive calls to
     * `register` is unspecified behavior.
     *
     * Unless otherwise specified, the caller should assume that once an event
     * source is registered with a `Poll` instance, it is bound to that `Poll`
     * instance for the scope of the event source. This remains true even
     * if the event source is deregistered from the poll instance using
     * [deregister].
     *
     * [event.Source]: ./event/trait.Source.html
     * [poll]: struct.Poll.html#method.poll
     * [reregister]: struct.Registry.html#method.reregister
     * [deregister]: struct.Registry.html#method.deregister
     * [Token]: struct.Token.html
     *
     * # Examples
     *
     * # use std.error.Error;
     * # use std.net;
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio::(Events, Poll, Interest, Token);
     * use mio.net.TcpStream;
     * use std.net.SocketAddr;
     * use std.time::(Duration, Instant);
     *
     * let mut poll = Poll.new()?;
     *
     * let address: SocketAddr = "127.0.0.1:0".parse()?;
     * let listener = net.TcpListener.bind(address)?;
     * let mut socket = TcpStream.connect(listener.localAddr()?)?;
     *
     * // Register the socket with `poll`
     * poll.registry().register(
     *     socket,
     *     Token(0),
     *     Interest.Readable | Interest.Writable)?;
     *
     * let mut events = Events.withCapacity(1024);
     * let start = Instant.now();
     * let timeout = Duration.fromMillis(500);
     *
     * loop (
     *     let elapsed = start.elapsed();
     *
     *     if elapsed >= timeout (
     *         // Connection timed out
     *         return Ok(());
     *     )
     *
     *     let remaining = timeout - elapsed;
     *     poll.poll(events, Some(remaining))?;
     *
     *     for event in &events (
     *         if event.token() == Token(0) (
     *             // Something (probably) happened on the socket.
     *             return Ok(());
     *         )
     *     )
     * )
     * # )
     * ```kotlin
     */
    public open fun <S> register(source: S, token: Token, interests: Interest): Result<Unit, Error> where S : Source {
        log(trace, "registering event source with poller: token={:?}, interests={:?}", token, interests)
        return source.register(this, token, interests)
    }

    /**
     * Re-register an [event.Source] with the `Poll` instance.
     *
     * Re-registering an event source allows changing the details of the
     * registration. Specifically, it allows updating the associated `token`
     * and `interests` specified in previous `register` and `reregister` calls.
     *
     * The `reregister` arguments fully override the previous values. In other
     * words, if a socket is registered with [readable] interest and the call
     * to `reregister` specifies [writable], then read interest is no longer
     * requested for the handle.
     *
     * The event source must have previously been registered with this instance
     * of `Poll`, otherwise the behavior is unspecified.
     *
     * See the [register] documentation for details about the function
     * arguments and see the [struct] docs for a high level overview of
     * polling.
     *
     * # Examples
     *
     * # use std.error.Error;
     * # use std.net;
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio::(Poll, Interest, Token);
     * use mio.net.TcpStream;
     * use std.net.SocketAddr;
     *
     * let poll = Poll.new()?;
     *
     * let address: SocketAddr = "127.0.0.1:0".parse()?;
     * let listener = net.TcpListener.bind(address)?;
     * let mut socket = TcpStream.connect(listener.localAddr()?)?;
     *
     * // Register the socket with `poll`, requesting readable
     * poll.registry().register(
     *     socket,
     *     Token(0),
     *     Interest.Readable)?;
     *
     * // Reregister the socket specifying write interest instead. Even though
     * // the token is the same it must be specified.
     * poll.registry().reregister(
     *     socket,
     *     Token(0),
     *     Interest.Writable)?;
     * #     Ok(())
     * # )
     * ```kotlin
     *
     * [event.Source]: ./event/trait.Source.html
     * [struct]: struct.Poll.html
     * [register]: struct.Registry.html#method.register
     * [readable]: ./event/struct.Event.html#isReadable
     * [writable]: ./event/struct.Event.html#isWritable
     * ```
     */
    public open fun <S> reregister(source: S, token: Token, interests: Interest): Result<Unit, Error> where S : Source {
        log(trace, "reregistering event source with poller: token={:?}, interests={:?}", token, interests)
        return source.reregister(this, token, interests)
    }

    /**
     * Deregister an [event.Source] with the `Poll` instance.
     *
     * When an event source is deregistered, the `Poll` instance will no longer
     * monitor it for readiness state changes. Deregistering clears up any
     * internal resources needed to track the handle.  After an explicit call
     * to this method completes, it is guaranteed that the token previously
     * registered to this handle will not be returned by a future poll, so long
     * as a happens-before relationship is established between this call and
     * the poll.
     *
     * The event source must have previously been registered with this instance
     * of `Poll`, otherwise the behavior is unspecified.
     *
     * A handle can be passed back to `register` after it has been
     * deregistered; however, it must be passed back to the **same** `Poll`
     * instance, otherwise the behavior is unspecified.
     *
     * # Examples
     *
     * # use std.error.Error;
     * # use std.net;
     * # fn main() -> Result<(), Holder<dynamic Error>> (
     * use mio::(Events, Poll, Interest, Token);
     * use mio.net.TcpStream;
     * use std.net.SocketAddr;
     * use std.time.Duration;
     *
     * let mut poll = Poll.new()?;
     *
     * let address: SocketAddr = "127.0.0.1:0".parse()?;
     * let listener = net.TcpListener.bind(address)?;
     * let mut socket = TcpStream.connect(listener.localAddr()?)?;
     *
     * // Register the socket with `poll`
     * poll.registry().register(
     *     socket,
     *     Token(0),
     *     Interest.Readable)?;
     *
     * poll.registry().deregister(socket)?;
     *
     * let mut events = Events.withCapacity(1024);
     *
     * // Set a timeout because this poll should never receive any events.
     * poll.poll(events, Some(Duration.fromSecs(1)))?;
     * assert(events.isEmpty());
     * #     Ok(())
     * # )
     * ```kotlin
     */
    public open fun <S> deregister(source: S): Result<Unit, Error> where S : Source {
        log(trace, "deregistering event source from poller")
        return source.deregister(this)
    }

    /**
     * Creates a new independently owned `Registry`.
     *
     * Event sources registered with this `Registry` will be registered with
     * the original `Registry` and `Poll` instance.
     */
    public open fun tryClone(): Result<Registry, Error> = this.selector.tryClone().map({ selector -> Registry(selector = selector, hasWaker = this.hasWaker) })

    /**
     * Internal check to ensure only a single `Waker` is active per [Poll]
     * instance.
     */
    public open fun registerWaker() {
        check(!this.hasWaker.swap(true, Ordering.AcqRel)) { "Only a single `Waker` can be active per `Poll` instance" }
    }

    /**
     * Get access to the `sys.Selector`.
     */
    public open fun selector(): Selector = this.selector

    public open fun fmt(fmt: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            debugStructNew(fmt, "Registry").finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public open fun asFd(): BorrowedFd = this.selector.asFd()

    public open fun asRawFd(): RawFd = this.selector.asRawFd()

    public companion object
}
