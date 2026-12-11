// port-lint: source sys/windows/handle.rs
package io.github.kotlinmania.mio.sys.windows.handle

import io.github.kotlinmania.rustlang.core.mem.forget
import io.github.kotlinmania.rustlang.std.os.windows.io.RawHandle
import io.github.kotlinmania.windowssys.win32.foundation.CloseHandle

/**
 * Wrapper around a Windows HANDLE so that we close it upon drop in all scenarios
 */
public open class Handle(
    public var value: Handle,
) : AutoCloseable {
    public var field0: Handle
        get() = value
        set(v) {
            value = v
        }

    override fun toString(): String = "Handle(value=$value)"

    override fun close() {
        this.drop()
    }

    public open fun raw(): Handle = this.value

    public open fun intoRaw(): RawHandle {
        val ret = this.value
        // This is super important so that drop is not called!
        forget(this)
        return ((ret as Any?) as RawHandle)
    }

    public open fun drop() {
        CloseHandle(this.value)
    }

    public companion object {
        public fun new(handle: Handle): Handle = Handle(handle)
    }
}
