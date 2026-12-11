// port-lint: source macros.rs
package io.github.kotlinmania.mio

// Macros to ease conditional code based on enabled features.

private const val CFG_OS_POLL_TEMPLATE: String = "\$(\$item) *"

private const val CFG_NOT_OS_POLL_TEMPLATE: String = "\$(\$item) *"

private const val CFG_OS_EXT_TEMPLATE: String = "\$(\$item) *"

private const val CFG_NET_TEMPLATE: String = "\$(\$item) *"

private const val CFG_IO_SOURCE_TEMPLATE: String = "\$(\$item) *"

private const val CFG_ANY_OS_EXT_TEMPLATE: String = "\$(\$item) *"

private const val TRACE_TEMPLATE: String = "log(trace, \$(\$t) *)"

private const val WARN_TEMPLATE: String = "log(warn, \$(\$t) *)"

private const val ERROR_TEMPLATE: String = "log(error, \$(\$t) *)"

private const val LOG_TEMPLATE: String = "{ log.\$level !(\$(\$t) *); } { ifBranch falseVal { val unused = (\$(\$t) *); } }"

/**
 * The `os - poll` feature is enabled.
 */

internal fun cfgOsPoll(item: String = ""): String =
    CFG_OS_POLL_TEMPLATE.replace("\$item", item)

/**
 * The `os - poll` feature is disabled.
 */

internal fun cfgNotOsPoll(item: String = ""): String =
    CFG_NOT_OS_POLL_TEMPLATE.replace("\$item", item)

/**
 * The `os - ext` feature is enabled.
 */

internal fun cfgOsExt(item: String = ""): String =
    CFG_OS_EXT_TEMPLATE.replace("\$item", item)

/**
 * The `net` feature is enabled.
 */

internal fun cfgNet(item: String = ""): String =
    CFG_NET_TEMPLATE.replace("\$item", item)

/**
 * One of the features enabled that needs `IoSource`. That is `net` or `os - ext`
 * on Unix (for `pipe`).
 */

internal fun cfgIoSource(item: String = ""): String =
    CFG_IO_SOURCE_TEMPLATE.replace("\$item", item)

/**
 * The `os - ext` feature is enabled, or one of the features that need `os - ext`.
 */

internal fun cfgAnyOsExt(item: String = ""): String =
    CFG_ANY_OS_EXT_TEMPLATE.replace("\$item", item)

internal fun trace(t: String = ""): String =
    TRACE_TEMPLATE.replace("\$t", t)

internal fun warn(t: String = ""): String =
    WARN_TEMPLATE.replace("\$t", t)

internal fun error(t: String = ""): String =
    ERROR_TEMPLATE.replace("\$t", t)

internal fun log(level: String = "", t: String = ""): String =
    arrayOf("\$level" to level, "\$t" to t).fold(LOG_TEMPLATE) { acc0, (k0, v0) -> acc0.replace(k0, v0) }
