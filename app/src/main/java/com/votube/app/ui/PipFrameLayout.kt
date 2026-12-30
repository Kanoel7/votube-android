package com.votube.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Keeps its first child at full-screen size while the window is in picture-in-picture and scales it
 * to fill the small window. Without this the page is re-laid out for a tiny screen and YouTube pauses.
 */
class PipFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var pip = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** Proportions (width / height) of the part worth showing; 0 shows the whole child. */
    var contentAspect = 0f

    /**
     * Full-screen video lives in a view of its own that pauses playback as soon as the window is hidden.
     * Hiding that from it keeps the sound going when the phone is locked, as VotWebView does for the page.
     */
    var keepAudioAliveInBackground = false

    override fun dispatchWindowVisibilityChanged(visibility: Int) =
        super.dispatchWindowVisibilityChanged(if (keepAudioAliveInBackground) View.VISIBLE else visibility)

    private var fullWidth = 0
    private var fullHeight = 0
    private var frozen = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        frozen = fullWidth > 0 && (pip || MiniPlayerGeometry.looksLikePip(fullWidth, fullHeight, w, h))
        if (!frozen) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            fullWidth = w
            fullHeight = h
            return
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(fullWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(fullHeight, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = getChildAt(0)
        if (!frozen || child == null) {
            super.onLayout(changed, l, t, r, b)
            child?.reset()
            return
        }
        child.layout(paddingLeft, paddingTop, paddingLeft + child.measuredWidth, paddingTop + child.measuredHeight)
        val view = Box(child.left.toFloat(), child.top.toFloat(), child.width.toFloat(), child.height.toFloat())
        val aspect = contentAspect.takeIf { it > 0f } ?: (view.width / view.height)
        val cw = minOf(view.width, view.height * aspect)
        val ch = cw / aspect
        val content = Box((view.width - cw) / 2f, (view.height - ch) / 2f, cw, ch)
        val fit = MiniPlayerGeometry.fill(view, content, (r - l).toFloat(), (b - t).toFloat())
        child.pivotX = 0f
        child.pivotY = 0f
        child.scaleX = fit.scale
        child.scaleY = fit.scale
        child.translationX = fit.translationX
        child.translationY = fit.translationY
    }

    private fun View.reset() {
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
    }
}
