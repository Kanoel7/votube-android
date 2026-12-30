package com.votube.app.ui

/** Plain float rectangle, so the geometry can be unit-tested without Android classes. */
data class Box(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
    val isEmpty get() = width <= 0f || height <= 0f
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}

/**
 * Transform of the player card. The page inside is never re-laid out: the card is only scaled, moved
 * and clipped, so YouTube keeps believing it runs at full size and does not pause itself.
 */
data class CardTransform(
    val scale: Float,
    val translationX: Float,
    val translationY: Float,
    /** Visible part of the card, in the card's own coordinates. */
    val clip: Box
)

object MiniPlayerGeometry {

    const val MIN_WIDTH_FRACTION = 0.38f
    const val MAX_WIDTH_FRACTION = 0.96f
    const val DEFAULT_WIDTH_FRACTION = 0.56f

    fun lerp(from: Float, to: Float, t: Float) = from + (to - from) * t

    /**
     * @param card full-size card in layout coordinates
     * @param video video box in card coordinates
     * @param mini where the video ends up when minimized, in layout coordinates
     * @param t 0 = expanded, 1 = minimized
     */
    fun transition(card: Box, video: Box, mini: Box, t: Float): CardTransform {
        val scale = lerp(1f, mini.width / video.width, t)
        val clip = Box(
            left = video.left * t,
            top = video.top * t,
            width = lerp(card.width, video.width, t),
            height = lerp(card.height, video.height, t)
        )
        val videoX = lerp(card.left + video.left, mini.left, t)
        val videoY = lerp(card.top + video.top, mini.top, t)
        return CardTransform(
            scale = scale,
            translationX = videoX - card.left - video.left * scale,
            translationY = videoY - card.top - video.top * scale,
            clip = clip
        )
    }

    /** Fills a [windowWidth] x [windowHeight] window with [content] of an unscaled view, cropping overflow. */
    fun fill(view: Box, content: Box, windowWidth: Float, windowHeight: Float): CardTransform {
        val scale = maxOf(windowWidth / content.width, windowHeight / content.height)
        return CardTransform(
            scale = scale,
            translationX = (windowWidth - content.width * scale) / 2f - view.left - content.left * scale,
            translationY = (windowHeight - content.height * scale) / 2f - view.top - content.top * scale,
            clip = content
        )
    }

    /** Keeps the mini window inside [bounds] and within its size limits, preserving the video's proportions. */
    fun constrain(mini: Box, bounds: Box, heightPerWidth: Float): Box {
        val maxByHeight = bounds.height * 0.6f / heightPerWidth
        val maxWidth = minOf(bounds.width * MAX_WIDTH_FRACTION, maxByHeight)
        val minWidth = minOf(bounds.width * MIN_WIDTH_FRACTION, maxWidth)
        val width = mini.width.coerceIn(minWidth, maxWidth)
        val height = width * heightPerWidth
        return Box(
            left = mini.left.coerceIn(bounds.left, maxOf(bounds.left, bounds.right - width)),
            top = mini.top.coerceIn(bounds.top, maxOf(bounds.top, bounds.bottom - height)),
            width = width,
            height = height
        )
    }

    /** Resizes around a focus point, as a pinch does. */
    fun scaleAround(mini: Box, factor: Float, focusX: Float, focusY: Float): Box = Box(
        left = focusX - (focusX - mini.left) * factor,
        top = focusY - (focusY - mini.top) * factor,
        width = mini.width * factor,
        height = mini.height * factor
    )

    /** True when a layout pass shrank the window both ways: that is picture-in-picture, not rotation or split screen. */
    fun looksLikePip(oldWidth: Int, oldHeight: Int, newWidth: Int, newHeight: Int): Boolean =
        oldWidth > 0 && oldHeight > 0 && newWidth < oldWidth * 0.8f && newHeight < oldHeight * 0.6f
}
