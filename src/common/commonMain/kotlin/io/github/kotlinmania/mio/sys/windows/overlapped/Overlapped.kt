// port-lint: source sys/windows/overlapped.rs
package io.github.kotlinmania.mio.sys.windows.overlapped

import io.github.kotlinmania.mio.sys.windows.event.Event
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.cell.UnsafeCell
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.windowssys.windows.win32.system.io.OverlappedEntry

public fun interface OverlappedCallbackCallback {
    public operator fun invoke(arg0: OverlappedEntry, arg1: Vec<Event, Global>?)
}

public open class Overlapped internal constructor(
    innerCtorArg: UnsafeCell<Overlapped>,
    public var callback: OverlappedCallbackCallback,
) {
    public var inner: UnsafeCell<Overlapped> = innerCtorArg
        internal set

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "Overlapped").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        public operator fun invoke(
            inner: UnsafeCell<Overlapped>,
            callback: OverlappedCallbackCallback,
        ): Overlapped = Overlapped(
            innerCtorArg = inner,
            callback = callback,
        )
    }
}
