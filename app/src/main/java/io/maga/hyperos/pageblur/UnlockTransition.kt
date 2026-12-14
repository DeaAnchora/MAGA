package io.maga.hyperos.pageblur

internal const val UNLOCK_FADE_DURATION_MS = 260L
internal const val UNLOCK_GRACE_MS = 1500L
internal const val UNLOCK_MAX_HEADSTART_MS = 35L
internal const val UNLOCK_FIRST_FRAME_TIMEOUT_MS = 1200L
internal const val UNLOCK_POST_FIRST_FRAME_EXPIRY_MS = UNLOCK_FADE_DURATION_MS + 400L

internal fun shouldLockForAmbientMode(
    inAmbientMode: Boolean,
    controllerLocked: Boolean,
    unlockGraceUntilMs: Long,
): Boolean = inAmbientMode && (!controllerLocked || unlockGraceUntilMs != 0L)

internal fun unlockEffectiveStartMs(
    armedAtMs: Long,
    firstFrameAtMs: Long,
    maxHeadStartMs: Long = UNLOCK_MAX_HEADSTART_MS,
): Long {
    val clamped = maxHeadStartMs.coerceAtLeast(0L)
    val earliestStart = (firstFrameAtMs - clamped).coerceAtLeast(0L)
    return maxOf(armedAtMs, earliestStart)
}

internal fun unlockElapsedMs(
    armedAtMs: Long,
    firstFrameAtMs: Long,
    nowMs: Long,
    maxHeadStartMs: Long = UNLOCK_MAX_HEADSTART_MS,
): Long {
    val anchorMs = if (firstFrameAtMs > 0L) firstFrameAtMs else nowMs
    val startMs = unlockEffectiveStartMs(armedAtMs, anchorMs, maxHeadStartMs)
    return (nowMs - startMs).coerceAtLeast(0L)
}

internal fun unlockExpiresAtMs(
    armedAtMs: Long,
    firstFrameAtMs: Long,
    maxHeadStartMs: Long = UNLOCK_MAX_HEADSTART_MS,
): Long = if (firstFrameAtMs > 0L) {
    unlockEffectiveStartMs(armedAtMs, firstFrameAtMs, maxHeadStartMs) + UNLOCK_POST_FIRST_FRAME_EXPIRY_MS
} else {
    armedAtMs + UNLOCK_FIRST_FRAME_TIMEOUT_MS
}

internal fun unlockEaseOut(t: Float): Float {
    val remaining = 1f - t.coerceIn(0f, 1f)
    return 1f - remaining * remaining * remaining
}

internal fun blendUnlockTarget(
    from: RenderTarget,
    to: RenderTarget,
    elapsedMs: Long,
    durationMs: Long = UNLOCK_FADE_DURATION_MS,
): RenderTarget {
    if (to.radius < 1f && from.radius < 1f) return to
    if (elapsedMs >= durationMs) return to
    if (elapsedMs <= 0L) return from
    val eased = unlockEaseOut(elapsedMs.toFloat() / durationMs)
    return RenderTarget(
        from.radius + (to.radius - from.radius) * eased,
        from.shadow + (to.shadow - from.shadow) * eased,
    )
}
