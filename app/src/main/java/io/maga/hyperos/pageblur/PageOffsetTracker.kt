package io.maga.hyperos.pageblur

import kotlin.math.abs
import kotlin.math.round

data class OffsetUpdate(val page: Float?, val detectedPages: Int?, val settleCandidateX: Float?)

class PageOffsetTracker {
    var page: Float? = null
        private set
    private var authoritativePages: Int? = null
    private var inferredPages: Int? = null
    val detectedPages: Int? get() = authoritativePages ?: inferredPages
    private val observedRests = mutableListOf<Float>()
    private var lastZeroStepX: Float? = null
    private var sawZeroStepMotion = false

    fun clearPage() {
        page = null
        lastZeroStepX = null
        sawZeroStepMotion = false
    }

    private fun update(candidate: Float? = null) = OffsetUpdate(page, detectedPages, candidate)
    private fun interior(x: Float) = x > .02f && x < .98f

    fun onOffset(x: Float, step: Float): OffsetUpdate {
        if (!x.isFinite() || !step.isFinite()) return update()
        if (step > .0001f && step <= 1.0001f) {
            authoritativePages = (round(1f / step).toInt() + 1).coerceIn(2, 20)
            inferredPages = null
            observedRests.clear()
            clearPage()
            page = x / step
            return update()
        }
        if (step > 0f) return update()

        val clamped = x.coerceIn(0f, 1f)
        if (step == 0f) {
            val previous = lastZeroStepX
            if (previous != null && abs(clamped - previous) > .005f) sawZeroStepMotion = true
            lastZeroStepX = clamped
            if (clamped == 0f) {
                page = 0f
                return update()
            }
            // A single-page wallpaper can send a static centered offset.
            if (!sawZeroStepMotion && detectedPages == null) return update()
        }

        // Use two pages for interpolation only, never as a reported count.
        page = clamped * ((detectedPages ?: 2) - 1)
        return update(clamped.takeIf { authoritativePages == null && interior(it) })
    }

    private fun matches(x: Float, d: Int): Boolean {
        val scaled = x * d
        val k = round(scaled).toInt()
        return k in 1 until d && abs(scaled - k) <= .004f
    }

    fun onSettled(x: Float): Boolean {
        if (authoritativePages != null || !x.isFinite() || !interior(x)) return false
        val denominators = 2 until MAX_CONFIGURED_PAGES
        val newest = denominators.firstOrNull { matches(x, it) } ?: return false
        observedRests.removeAll { abs(it - x) <= .008f }
        observedRests.add(x)
        if (observedRests.size > 4) observedRests.removeAt(0)

        val d = denominators.firstOrNull { divisor -> observedRests.all { matches(it, divisor) } }
            ?: run {
                // Incompatible stops indicate a changed desktop layout.
                observedRests.clear()
                observedRests.add(x)
                newest
            }
        val newPages = d + 1
        val newPage = x * d
        if (inferredPages == newPages && page == newPage) return false
        inferredPages = newPages
        page = newPage
        return true
    }
}
