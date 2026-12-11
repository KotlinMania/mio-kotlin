package io.github.kotlinmania.mio.util

import io.github.kotlinmania.mio.event.event.Event
import io.github.kotlinmania.mio.interest.Interest
import io.github.kotlinmania.mio.token.Token
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.ops.bit.BitOr

/**
 * An event that is expected to show up when `Poll` is polled, see
 * `expectEvents`.
 */
public open class ExpectEvent(
    public var token: Token,
    public var readiness: Readiness,
) {
    override fun toString(): String = "ExpectEvent(token=$token, readiness=$readiness)"

    public open fun matches(event: Event): Boolean = event.token() == this.token && this.readiness.matches(event)

    public companion object {
        public fun new(token: Token, readiness: Readiness): ExpectEvent = ExpectEvent(token = token, readiness = readiness)
    }
}

public open class Readiness(
    public var value: Int,
) : BitOr<Readiness, Readiness> {
    public var field0: Int
        get() = value
        set(v) {
            value = v
        }

    override fun toString(): String = "Readiness(value=$value)"

    public open fun matches(event: Event): Boolean {
        // If we expect a readiness then also match on the event.
        // In maths terms that is p -> q, which is the same  as !p || q.
        return (!this.isMatch(READABLE) || event.isReadable()) && (!this.isMatch(WRITABLE) || event.isWritable()) && (!this.isMatch(AIO) || event.isAio()) && (!this.isMatch(LIO) || event.isLio()) && (!this.isMatch(ERROR) || event.isError()) && (!this.isMatch(READ_CLOSED) || event.isReadClosed()) && (!this.isMatch(WRITE_CLOSED) || event.isWriteClosed()) && (!this.isMatch(PRIORITY) || event.isPriority())
    }

    /**
     * Usage: `self.is(READABLE)`.
     */
    public open fun isMatch(value: Int): Boolean = this.value and value != 0

    public override fun bitor(rhs: Readiness): Readiness = Readiness(this.value or rhs.value)

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Readiness> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Readiness",
                    fields = listOf(
                        FieldSpec("value", 4L, 4L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Readiness(
                        (PrimitiveLayouts.USIZE32).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.USIZE32).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<Readiness> = TYPE_LAYOUT

        public val READABLE: Readiness
            get() = Readiness(READABLE)

        public val WRITABLE: Readiness
            get() = Readiness(WRITABLE)

        public val AIO: Readiness
            get() = Readiness(AIO)

        public val LIO: Readiness
            get() = Readiness(LIO)

        public val ERROR: Readiness
            get() = Readiness(ERROR)

        public val READ_CLOSED: Readiness
            get() = Readiness(READ_CLOSED)

        public val WRITE_CLOSED: Readiness
            get() = Readiness(WRITE_CLOSED)

        public val PRIORITY: Readiness
            get() = Readiness(PRIORITY)

        public fun from(interests: Interest): Readiness {
            val readiness = Readiness(0)
            if (interests.isReadable()) {
                readiness.value = readiness.value or READABLE
            }
            if (interests.isWritable()) {
                readiness.value = readiness.value or WRITABLE
            }
            if (interests.isAio()) {
                readiness.value = readiness.value or AIO
            }
            if (interests.isLio()) {
                readiness.value = readiness.value or LIO
            }
            return readiness
        }
    }
}
