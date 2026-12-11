// port-lint: source sys/windows/io_status_block.rs
package io.github.kotlinmania.mio.sys.windows.iostatusblock

import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.windowssys.windows.win32.system.io.IoStatusBlock0

public open class IoStatusBlock(
    public var value: IoStatusBlock,
) {
    public var field0: IoStatusBlock
        get() = value
        set(v) {
            value = v
        }

    public open fun deref(): IoStatusBlock = this.value

    public open fun derefMut(): IoStatusBlock = this.value

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "IoStatusBlock").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        public fun zeroed(): IoStatusBlock = IoStatusBlock(IoStatusBlock(anonymous = IoStatusBlock0(status = 0), information = 0))
    }
}
