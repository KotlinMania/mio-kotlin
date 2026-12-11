package io.github.kotlinmania.mio.sys.wasip1

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.log
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.mio.warn
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.wasi.EVENTTYPE_CLOCK
import io.github.kotlinmania.wasi.EVENTTYPE_FD_READ
import io.github.kotlinmania.wasi.EVENTTYPE_FD_WRITE
import io.github.kotlinmania.wasi.Fd
import io.github.kotlinmania.wasi.Subscription
import io.github.kotlinmania.wasi.SubscriptionFdReadwrite
import io.github.kotlinmania.wasi.SubscriptionU
import io.github.kotlinmania.wasi.SubscriptionUU
import io.github.kotlinmania.wasi.Userdata
import io.github.kotlinmania.wasi.pollOneoff

public open class Selector internal constructor(
    internal var id: Int,
    subscriptionsCtorArg: Mutex<Vec<Subscription, Global>>,
) {
    /**
     * Subscriptions (reads events) we're interested in.
     */
    public var subscriptions: Mutex<Vec<Subscription, Global>> = subscriptionsCtorArg
        internal set

    public open fun id(): Int = this.id

    public open fun select(events: Events, timeout: Duration?): Result<Unit, Error> {
        events.clear()
        val subscriptions = this.subscriptions.lock()
        // If we want to a use a timeout in the `wasiPollOneoff()` function
        // we need another subscription to the list.
        if (timeout != null) {
            val timeout1 = timeout
            subscriptions.deref().push(timeoutSubscription(timeout1))
        }
        // `pollOneoff` needs the same number of events as subscriptions.
        val length = subscriptions.deref().len()
        events.reserve(length)
        check(events.capacity() >= length)
        if (length == 0) {
            log(warn, "calling mio::Poll::poll with empty subscriptions, this likely not what you want")
        }
        val res = pollOneoff(subscriptions.deref().asPtr(), events.deref().asMutPtr(), length)
        // Remove the timeout subscription we possibly added above.
        if (timeout != null) {
            val timeoutSub = subscriptions.deref().pop()
            check(timeoutSub!!.u.tag == EVENTTYPE_CLOCK.raw())
        }
        drop(subscriptions)
        // Unlock.
        return when (res) { is Result.Ok<*, *> -> {
            val nEvents = res.okValue()
            // Safety: `pollOneoff` initialises the `events` for us.
            events.setLen(nEvents)
            // Remove the timeout event.
            if (timeout != null) {
                when (val matchVal = events.indexOfFirst(::isTimeoutEvent).takeIf { it >= 0 }) {
                    null -> {}
                    else -> {
                        val index = matchVal
                        events.swapRemove(index)
                    }
                }
            }
            checkErrors(events.deref())
        }; is Result.Err<*, *> -> {
            val err = res.errValue()
            Result.Err<Unit, Error>(ioErr(err))
        } }
    }

    public open fun tryClone(): Result<Selector, Error> = Result.Ok<Selector, Error>(Selector(id = this.id, subscriptions = this.subscriptions.clone()))

    public open fun register(fd: Fd, token: Token, interests: Interest): Result<Unit, Error> {
        val subscriptions = this.subscriptions.lock()
        if (interests.isWritable()) {
            val subscription = Subscription(userdata = ((token.value as Any?) as Userdata), u = SubscriptionU(tag = EVENTTYPE_FD_WRITE.raw(), u = SubscriptionUU(fdWrite = SubscriptionFdReadwrite(fileDescriptor = fd))))
            subscriptions.deref().push(subscription)
        }
        if (interests.isReadable()) {
            val subscription1 = Subscription(userdata = ((token.value as Any?) as Userdata), u = SubscriptionU(tag = EVENTTYPE_FD_READ.raw(), u = SubscriptionUU(fdRead = SubscriptionFdReadwrite(fileDescriptor = fd))))
            subscriptions.deref().push(subscription1)
        }
        return Result.Ok<Unit, Error>(Unit)
    }

    public open fun reregister(fd: Fd, token: Token, interests: Interest): Result<Unit, Error> = this.deregister(fd).andThen({ this.register(fd, token, interests) })

    public open fun deregister(fd: Fd): Result<Unit, Error> {
        val subscriptions = this.subscriptions.lock()
        val predicate =
            { subscription: Subscription ->
                // Safety: `subscription.u.tag` defines the type of the union in
                // `subscription.u.u`.
                run {
                    val matchVal = subscription.u.tag
                    when {
                        matchVal == EVENTTYPE_FD_WRITE.raw() -> subscription.u.u.fdWrite.fileDescriptor == fd
                        matchVal == EVENTTYPE_FD_READ.raw() -> subscription.u.u.fdRead.fileDescriptor == fd
                        else -> false
                    }
                }
            }
        var ret = Result.Err<Unit, Error>(Error.from(ErrorKind.NotFound))
        while (true) {
            val matchVal = subscriptions.deref().iter().indexOfFirst(predicate).takeIf { it >= 0 }
            if (matchVal == null) break
            val index = matchVal
            subscriptions.deref().swapRemove(index)
            ret = Result.Ok<Unit, Error>(Unit)
        }
        return ret
    }

    public companion object {
        public operator fun invoke(
            id: Int,
            subscriptions: Mutex<Vec<Subscription, Global>>,
        ): Selector = Selector(
            id = id,
            subscriptionsCtorArg = subscriptions,
        )

        public fun new(): Result<Selector, Error> = Result.Ok<Selector, Error>(Selector(id = NEXT_ID.fetchAdd(1, Ordering.Relaxed), subscriptions = Mutex.new(Vec.new<Subscription>(NativeHandleTypeLayout<Subscription>()))))
    }
}

public open class IoSourceState {
    public open fun <T, R> doIo(f: (T) -> Result<R, Error>, io: T): Result<R, Error> {
        // We don't hold state, so we can just call the function and
        // return.
        return f(io)
    }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<IoSourceState> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "IoSourceState",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    IoSourceState()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<IoSourceState> = TYPE_LAYOUT

        public fun new(): IoSourceState = IoSourceState()
    }
}
