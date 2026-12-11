// port-lint: tests sys/windows/iocp.rs
package io.github.kotlinmania.mio.sys.windows.iocp

import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.std.os.windows.io.*

// Bindings to IOCP, I/O Completion Ports

public class IocpInlineTests {
    @kotlin.test.Test
    public fun isSendSync() {
        fun <T> isSendSync() {}
        isSendSync<CompletionPort>()
    }

    @kotlin.test.Test
    public fun getMany() {
        val c = CompletionPort.new(1u).unwrap()
        c.post(CompletionStatus.new(1u, 2, MutPtr(3.toLong()))).unwrap()
        c.post(CompletionStatus.new(4u, 5, MutPtr(6.toLong()))).unwrap()
        val s = Vec.fromElem(CompletionStatus.zero(), 4, NativeHandleTypeLayout<CompletionStatus>())
        run {
            val s1 = c.getMany(s.asMutSlice(), null).unwrap()
            check(s1.size == 2)
            check(s1[0].bytesTransferred() == 1u)
            check(s1[0].token() == 2)
            check(s1[0].overlapped() == MutPtr(3.toLong()))
            check(s1[1].bytesTransferred() == 4u)
            check(s1[1].token() == 5)
            check(s1[1].overlapped() == MutPtr(6.toLong()))
        }
        check(s.get(2).bytesTransferred() == 0u)
        check(s.get(2).token() == 0)
        check(s.get(2).overlapped() == MutPtr(0L))
    }
}
