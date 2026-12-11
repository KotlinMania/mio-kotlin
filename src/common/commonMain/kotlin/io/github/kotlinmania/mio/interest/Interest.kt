// port-lint: source interest.rs
package io.github.kotlinmania.mio.interest

import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.num.nonzero.NonZeroU8
import io.github.kotlinmania.rustlang.core.ops.bit.BitOr
import io.github.kotlinmania.rustlang.core.ops.bit.BitOrAssign
import io.github.kotlinmania.rustlang.core.result.Result

/**
 * Interest used in registering.
 *
 * Interest are used in [registering] [event.Source]s with [Poll], they
 * indicate what readiness should be monitored for. For example if a socket is
 * registered with [readable] interests and the socket becomes writable, no
 * event will be returned from a call to [poll].
 *
 * [registering]: struct.Registry.html#method.register
 * [event.Source]: ./event/trait.Source.html
 * [Poll]: struct.Poll.html
 * [readable]: struct.Interest.html#associatedconstant.READABLE
 * [poll]: struct.Poll.html#method.poll
 */
public open class Interest(
    public var value: NonZeroU8,
) : BitOr<Interest, Interest>,
    BitOrAssign<Interest> {
    public var field0: NonZeroU8
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Interest = Interest(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Interest) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    /**
     * Add together two `Interest`.
     *
     * This does the same thing as the `BitOr` implementation, but is a
     * constant function.
     *
     * ```kotlin
     * import mio.Interest
     *
     * val INTERESTS: Interest = Interest.READABLE.add(Interest.WRITABLE)
     * ```
     */
    public open fun add(other: Interest): Interest = Interest(NonZeroU8.newUnchecked((this.value.get() or other.value.get()).toUByte()))

    /**
     * Removes `other` `Interest` from `self`.
     *
     * Returns `None` if the set would be empty after removing `other`.
     *
     * ```kotlin
     * import mio.Interest
     *
     * val RW_INTERESTS: Interest = Interest.READABLE.add(Interest.WRITABLE)
     * // As long a one interest remain this will return `Some`.
     * val wInterest = RW_INTERESTS.remove(Interest.READABLE).unwrap()
     * check(!wInterest.isReadable())
     * check(wInterest.isWritable())
     * // Removing all interests from the set will return `None`.
     * check(wInterest.remove(Interest.WRITABLE) == null)
     * // Its also possible to remove multiple interests at once.
     * check(RW_INTERESTS.remove(RW_INTERESTS) == null)
     * ```
     */
    public open fun remove(other: Interest): Interest? = NonZeroU8.new((this.value.get() and other.value.get().inv()).toUByte()).map({ Interest(it) })

    /**
     * Returns true if the value includes readable readiness.
     */
    public open fun isReadable(): Boolean = (this.value.get() and READABLE) != 0u.toUByte()

    /**
     * Returns true if the value includes writable readiness.
     */
    public open fun isWritable(): Boolean = (this.value.get() and WRITABLE) != 0u.toUByte()

    /**
     * Returns true if `Interest` contains AIO readiness.
     */
    public open fun isAio(): Boolean = (this.value.get() and AIO) != 0u.toUByte()

    /**
     * Returns true if `Interest` contains LIO readiness.
     */
    public open fun isLio(): Boolean = (this.value.get() and LIO) != 0u.toUByte()

    /**
     * Returns true if `Interest` contains priority readiness.
     */
    public open fun isPriority(): Boolean = (this.value.get() and PRIORITY) != 0u.toUByte()

    public override fun bitor(rhs: Interest): Interest = this.add(rhs)

    public override fun bitorAssign(rhs: Interest) {
        this.value = (this or rhs).first
    }

    public open fun fmt(fmt: StringBuilder): Result<Unit, Error> {
        var one = false
        if (this.isReadable()) {
            if (one) {
                fmt.append(" | ")
            }
            fmt.append("READABLE")
            one = true
        }
        if (this.isWritable()) {
            if (one) {
                fmt.append(" | ")
            }
            fmt.append("WRITABLE")
            one = true
        }
        if (this.isAio()) {
            if (one) {
                fmt.append(" | ")
            }
            fmt.append("AIO")
            one = true
        }
        if (this.isPriority()) {
            if (one) {
                fmt.append(" | ")
            }
            fmt.append("PRIORITY")
            one = true
        }
        check(one) { "printing empty interests" }
        return Result.Ok<Unit, Error>(Unit)
    }

    public companion object {
        /**
         * Returns a `Interest` set representing readable interests.
         */
        public val READABLE: Interest
            get() = Interest(NonZeroU8.newUnchecked(READABLE))

        /**
         * Returns a `Interest` set representing writable interests.
         */
        public val WRITABLE: Interest
            get() = Interest(NonZeroU8.newUnchecked(WRITABLE))

        /**
         * Returns a `Interest` set representing AIO completion interests.
         */
        public val AIO: Interest
            get() = Interest(NonZeroU8.newUnchecked(AIO))

        /**
         * Returns a `Interest` set representing priority completion interests.
         */
        public val PRIORITY: Interest
            get() = Interest(NonZeroU8.newUnchecked(PRIORITY))
    }
}

// These must be unique.
public val READABLE: UByte = 0x1u.toUByte()

public val WRITABLE: UByte = 0x2u.toUByte()

// The following are not available on all platforms.
public val AIO: UByte = 0x4u.toUByte()

public val LIO: UByte = 0x8u.toUByte()

public val PRIORITY: UByte = 0x10u.toUByte()
