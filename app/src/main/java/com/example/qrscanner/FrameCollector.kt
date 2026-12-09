package com.example.qrscanner

/**
 * Turns a stream of camera frames into one set of results.
 *
 * - After the first hit it keeps looking briefly, so several codes in view are found together.
 * - A product barcode must be read the same way in two frames in a row, because misreads are common.
 * - Codes that were just dismissed are ignored until they leave the view.
 *
 * Only used from the camera analysis thread.
 */
class FrameCollector {

    private val found = LinkedHashSet<DetectedCode>()
    private var firstHitAt: Long? = null
    private var previousProducts: Set<DetectedCode> = emptySet()
    private val ignoredLastSeen = mutableMapOf<DetectedCode, Long>()

    val isIgnoringCodes: Boolean get() = ignoredLastSeen.isNotEmpty()

    /** Returns the results once a scan is complete, and null until then. */
    fun onFrame(codes: List<DetectedCode>, now: Long): List<DetectedCode>? {
        for (code in codes) {
            if (code in ignoredLastSeen) {
                ignoredLastSeen[code] = now
            } else if (code.kind == CodeKind.QR || code in previousProducts) {
                found.add(code)
                if (firstHitAt == null) firstHitAt = now
            }
        }
        previousProducts = codes.filter { it.kind == CodeKind.PRODUCT }.toSet()
        ignoredLastSeen.entries.removeAll { now - it.value > FORGET_AFTER_MS }

        val startedAt = firstHitAt ?: return null
        return if (now - startedAt >= COLLECT_FOR_MS) found.toList() else null
    }

    fun restart(ignore: List<DetectedCode>, now: Long) {
        found.clear()
        firstHitAt = null
        previousProducts = emptySet()
        ignoredLastSeen.clear()
        ignore.forEach { ignoredLastSeen[it] = now }
    }

    private companion object {
        const val COLLECT_FOR_MS = 500L
        const val FORGET_AFTER_MS = 1500L
    }
}
