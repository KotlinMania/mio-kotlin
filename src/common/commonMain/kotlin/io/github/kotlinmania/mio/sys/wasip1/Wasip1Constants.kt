package io.github.kotlinmania.mio.sys.wasip1

import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.wasi.Userdata

/**
 * Unique id for use as `SelectorId`.
 */
public val NEXT_ID: AtomicUsize = AtomicUsize.new(1)

/**
 * Token used to a add a timeout subscription, also used in removing it again.
 */
public val TIMEOUT_TOKEN: Userdata = Userdata.MAX
