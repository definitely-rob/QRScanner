package com.example.qrscanner

/** Removes known tracking tags from a link and leaves every other part untouched. */
object LinkCleaner {

    private val TRACKING_TAGS = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "srsltid", "msclkid", "yclid",
        "twclid", "ttclid", "li_fat_id", "igshid", "igsh", "mc_cid", "_hsenc", "_hsmi",
    )

    fun clean(url: String): String {
        val fragmentStart = url.indexOf('#').let { if (it < 0) url.length else it }
        val fragment = url.substring(fragmentStart)
        val main = url.substring(0, fragmentStart)
        val queryStart = main.indexOf('?')
        if (queryStart < 0) return url

        val parameters = main.substring(queryStart + 1).split('&')
        val kept = parameters.filterNot { isTracking(it.substringBefore('=').lowercase()) }
        if (kept.size == parameters.size) return url

        val query = if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
        return main.substring(0, queryStart) + query + fragment
    }

    private fun isTracking(name: String): Boolean = name.startsWith("utm_") || name in TRACKING_TAGS
}
