// port-lint: source sys/unix/pipe.rs
package io.github.kotlinmania.mio.sys.unix.pipe

import io.github.kotlinmania.libc.fuchsia.FD_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.F_SETFD
import io.github.kotlinmania.libc.fuchsia.F_SETFL
import io.github.kotlinmania.libc.fuchsia.O_CLOEXEC
import io.github.kotlinmania.libc.fuchsia.O_NONBLOCK
import io.github.kotlinmania.libc.fuchsia.close
import io.github.kotlinmania.libc.fuchsia.fcntl
import io.github.kotlinmania.libc.fuchsia.pipe
import io.github.kotlinmania.libc.fuchsia.pipe2
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.std.os.fd.RawFd

// Unix pipe.
//
// See the [new] function for documentation.

// Used by pipe waker, but not for all OS.
public fun newRaw(): Result<List<RawFd>, Error> {
    return withStackFrame { stackFrame ->
        val localStorageL10C4 = (listOf(-1, -1)).let { initSlice -> stackFrame.allocSlice(NativeHandleTypeLayout<RawFd>(), initSlice.size) { initSlice[it] } }
        val fds = localStorageL10C4.toMutableList()
        if (pipe2(localStorageL10C4.asMutPtr(), O_CLOEXEC or O_NONBLOCK) != 0) {
            return Result.Err<List<RawFd>, Error>(Error.lastOsError())
        }
        run {
            // For platforms that don't have `pipe2(2)` we need to manually set the
            // correct flags on the file descriptor.
            if (pipe(localStorageL10C4.asMutPtr()) != 0) {
                return Result.Err<List<RawFd>, Error>(Error.lastOsError())
            }
            for (fd in fds) {
                if (fcntl(fd, F_SETFL, O_NONBLOCK) != 0 || fcntl(fd, F_SETFD, FD_CLOEXEC) != 0) {
                    val err = Error.lastOsError()
                    // Don't leak file descriptors. Can't handle closing error though.
                    close(fds[0])
                    close(fds[1])
                    return Result.Err<List<RawFd>, Error>(err)
                }
            }
        }
        return Result.Ok<List<RawFd>, Error>(fds)
    }
}

// `cfgOsExt`.
