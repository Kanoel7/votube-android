package com.votube.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.core.graphics.ColorUtils

/** Paint only the status bar. The rest of this view is the plain backdrop during mini-player transitions. */
class PlayerBackdrop(context: Context, attrs: AttributeSet) : View(context, attrs) {
    var barHeight = 0
        set(value) {
            field = value
            invalidate()
        }
    private val paint = Paint()
    private val pixels = Bitmap.createBitmap(12, 4, Bitmap.Config.ARGB_8888)
    private var copying = false
    private var generation = 0
    private var lastSample = 0L
    private var colors = IntArray(3) { Color.rgb(15, 15, 15) }
    private var fade: ValueAnimator? = null

    fun clearTint() {
        generation++
        lastSample = 0L
        fade?.cancel()
        colors.fill(Color.rgb(15, 15, 15))
        invalidate()
    }

    fun sample(window: Window, video: Rect) {
        val now = SystemClock.elapsedRealtime()
        if (copying || !isAttachedToWindow || now - lastSample < 1200 || video.height() < 16) return
        lastSample = now
        val key = generation
        // Avoid sampling the toolbar or seek controls. PixelCopy downsamples directly into a reusable bitmap.
        val strip = Rect(video.left, video.top + video.height() / 4, video.right, video.centerY())
        copying = true
        try {
            PixelCopy.request(window, strip, pixels, { result ->
                copying = false
                if (result == PixelCopy.SUCCESS && key == generation && isAttachedToWindow) {
                    animateTint(IntArray(3) { average(it * 4) })
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            // The surface can disappear between the visibility check and the request.
            copying = false
        }
    }

    private fun average(start: Int): Int {
        var red = 0
        var green = 0
        var blue = 0
        for (x in start until start + 4) for (y in 0 until 4) {
            val pixel = pixels.getPixel(x, y)
            red += Color.red(pixel)
            green += Color.green(pixel)
            blue += Color.blue(pixel)
        }
        // Dim even white frames enough to keep the white system icons legible.
        return Color.rgb(6 + red / 40, 6 + green / 40, 6 + blue / 40)
    }

    private fun animateTint(target: IntArray) {
        if (colors.contentEquals(target)) return
        fade?.cancel()
        val from = colors.copyOf()
        fade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650
            addUpdateListener { frame ->
                for (i in colors.indices) colors[i] = ColorUtils.blendARGB(from[i], target[i], frame.animatedFraction)
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (barHeight <= 0 || width == 0) return
        paint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, colors, null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), barHeight.toFloat(), paint)
    }

    override fun onDetachedFromWindow() {
        clearTint()
        super.onDetachedFromWindow()
    }
}
