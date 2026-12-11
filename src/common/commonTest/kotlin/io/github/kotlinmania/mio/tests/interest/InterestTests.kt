// port-lint: tests tests/interest.rs
package io.github.kotlinmania.mio.tests.interest

import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString

public class InterestTests {
    @kotlin.test.Test
    public fun isTests() {
        check(Interest.READABLE.isReadable())
        check(!Interest.READABLE.isWritable())
        check(!Interest.WRITABLE.isReadable())
        check(Interest.WRITABLE.isWritable())
        check(!Interest.WRITABLE.isAio())
        check(!Interest.WRITABLE.isLio())
    }

    @kotlin.test.Test
    public fun bitOr() {
        val interests = Interest.READABLE or Interest.WRITABLE
        check(interests.isReadable())
        check(interests.isWritable())
    }

    @kotlin.test.Test
    public fun fmtDebug() {
        check(RustAllocString.from("${Interest.READABLE}") == "READABLE")
        check(RustAllocString.from("${Interest.WRITABLE}") == "WRITABLE")
        check(RustAllocString.from("${Interest.READABLE or Interest.WRITABLE}") == "READABLE | WRITABLE")
        run {
            check(RustAllocString.from("${Interest.AIO}") == "AIO")
        }
    }

    @kotlin.test.Test
    public fun add() {
        val interest: Interest = Interest.READABLE.add(Interest.WRITABLE)
        check(interest.isReadable())
        check(interest.isWritable())
    }
}
