package com.votube.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import com.votube.app.R
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Hosts the player page. Expanded, the page covers the screen. Swiping the video down turns it into a
 * rounded floating window that can be dragged anywhere, pinched to resize and tapped to expand, while
 * the feed underneath stays fully usable.
 */
class MiniPlayerLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    enum class State { HIDDEN, EXPANDED, MINI }

    interface Listener {
        fun onPlayerStateChanged(state: State)
        fun onMiniPlayPause()
        fun onMiniClosed()
        /** The mini window settled; fractions are stored so it reopens in the same place. */
        fun onMiniPlaced(xFraction: Float, yFraction: Float, widthFraction: Float)
    }

    var listener: Listener? = null
    var state = State.HIDDEN
        private set

    /** Set while a page sheet covers the video, so a swipe there does not minimize the player. */
    var swipeBlocked = false

    var pip = false
        set(value) {
            if (field == value) return
            field = value
            if (value) finishAnimation()
            requestLayout()
        }

    private lateinit var backdrop: View
    private lateinit var card: FrameLayout
    private lateinit var controls: View
    private lateinit var playPause: ImageView
    private lateinit var close: View
    private lateinit var progressLine: ProgressBar

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val margin = 10 * density
    private val radius = 14 * density
    private val easing = PathInterpolator(0.2f, 0f, 0f, 1f)

    private val insets = Rect()
    private val layoutInsets = Rect()
    private var fullWidth = 0
    private var fullHeight = 0
    private var frozen = false

    // Video box as fractions of the page width. 16:9 at the top until the page reports its own.
    private var videoFraction = Box(0f, 0f, 1f, 9f / 16f)
    private var mini = Box(0f, 0f, 0f, 0f)
    private var placement: FloatArray? = null

    /** 0 = expanded, 1 = mini. */
    private var t = 0f
    /** 0 = in place, 1 = moved out below the screen (expanded) or faded out (mini). */
    private var away = 1f
    private var animator: ValueAnimator? = null
    private var clip = Box(0f, 0f, 0f, 0f)
    private var clipRadius = 0f

    private val outline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(
                clip.left.toInt(), clip.top.toInt(), clip.right.toInt(), clip.bottom.toInt(), clipRadius
            )
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        backdrop = findViewById(R.id.playerBackdrop)
        card = findViewById(R.id.playerCard)
        controls = findViewById(R.id.miniControls)
        playPause = findViewById(R.id.miniPlayPause)
        close = findViewById(R.id.miniClose)
        progressLine = findViewById(R.id.miniProgress)
        card.pivotX = 0f
        card.pivotY = 0f
        card.outlineProvider = outline
        card.clipToOutline = true
        controls.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
                outline.alpha = 0f // The card below already casts the shadow.
            }
        }
        controls.clipToOutline = true
        apply()
    }

    // ---------------------------------------------------------------- state

    fun setContentInsets(left: Int, top: Int, right: Int, bottom: Int) {
        if (insets.left == left && insets.top == top && insets.right == right && insets.bottom == bottom) return
        insets.set(left, top, right, bottom)
        requestLayout()
    }

    fun setVideoRect(left: Float, top: Float, width: Float, height: Float) {
        if (width <= 0f || height <= 0f || left < 0f || top < 0f) return
        val next = Box(left, top, width.coerceAtMost(1f), height)
        if (next == videoFraction) return
        videoFraction = next
        placeMini(mini)
        apply()
        controls.requestLayout()
    }

    fun setPlacement(xFraction: Float, yFraction: Float, widthFraction: Float) {
        placement = floatArrayOf(xFraction, yFraction, widthFraction)
    }

    fun setPlaying(playing: Boolean) {
        playPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        playPause.contentDescription = context.getString(if (playing) R.string.mini_pause else R.string.mini_play)
    }

    fun setProgress(fraction: Float) {
        progressLine.progress = (fraction.coerceIn(0f, 1f) * progressLine.max).toInt()
    }

    fun expand(animate: Boolean = true) {
        if (state == State.HIDDEN) {
            t = 0f
            away = 1f
        }
        change(State.EXPANDED)
        animateTo(0f, 0f, animate, 320)
    }

    fun minimize(animate: Boolean = true) {
        if (state == State.HIDDEN) t = 1f
        change(State.MINI)
        animateTo(1f, 0f, animate, 300)
    }

    fun hide(animate: Boolean = true) {
        if (state == State.HIDDEN) return
        val wasVisible = state
        change(State.HIDDEN)
        animateTo(if (wasVisible == State.MINI) 1f else 0f, 1f, animate, 180)
    }

    /** Video position in this view, used as the starting point of the system PiP animation. */
    fun videoBounds(): Rect {
        val v = video()
        val x = card.left + card.translationX + v.left * card.scaleX
        val y = card.top + card.translationY + v.top * card.scaleY
        return Rect(x.toInt(), y.toInt(), (x + v.width * card.scaleX).toInt(), (y + v.height * card.scaleY).toInt())
    }

    val videoAspect get() = videoFraction.width / videoFraction.height

    private fun change(next: State) {
        if (state == next) return
        state = next
        listener?.onPlayerStateChanged(next)
    }

    private fun animateTo(targetT: Float, targetAway: Float, animate: Boolean, duration: Long) {
        animator?.cancel()
        animator = null
        if (!animate || !isLaidOut || pip) {
            t = targetT
            away = targetAway
            apply()
            return
        }
        val fromT = t
        val fromAway = away
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = easing
            addUpdateListener {
                val f = it.animatedValue as Float
                t = MiniPlayerGeometry.lerp(fromT, targetT, f)
                away = MiniPlayerGeometry.lerp(fromAway, targetAway, f)
                apply()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) {
                        animator = null
                        apply()
                    }
                }
            })
            start()
        }
        apply()
    }

    private fun finishAnimation() {
        animator?.end()
        animator = null
    }

    // ---------------------------------------------------------------- layout

    private fun video(): Box {
        val w = card.width.toFloat()
        return Box(videoFraction.left * w, videoFraction.top * w, videoFraction.width * w, videoFraction.height * w)
    }

    private fun bounds() = Box(
        layoutInsets.left + margin,
        layoutInsets.top + margin,
        fullWidth - layoutInsets.left - layoutInsets.right - 2 * margin,
        fullHeight - layoutInsets.top - layoutInsets.bottom - 2 * margin
    )

    private fun placeMini(wanted: Box) {
        if (fullWidth == 0) return
        mini = MiniPlayerGeometry.constrain(wanted, bounds(), videoFraction.height / videoFraction.width)
    }

    private fun restorePlacement() {
        val b = bounds()
        val saved = placement
        val width = b.width * (saved?.get(2) ?: MiniPlayerGeometry.DEFAULT_WIDTH_FRACTION)
        val height = width / videoAspect
        placeMini(
            if (saved != null) {
                Box(b.left + (b.width - width) * saved[0], b.top + (b.height - height) * saved[1], width, height)
            } else {
                // Bottom right, just above YouTube's tab bar.
                Box(b.right - width, b.bottom - height - 58 * density, width, height)
            }
        )
    }

    private fun savePlacement() {
        val b = bounds()
        val freeX = b.width - mini.width
        val freeY = b.height - mini.height
        val x = if (freeX > 1f) (mini.left - b.left) / freeX else 0.5f
        val y = if (freeY > 1f) (mini.top - b.top) / freeY else 0.5f
        placement = floatArrayOf(x, y, mini.width / b.width)
        listener?.onMiniPlaced(x, y, mini.width / b.width)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        frozen = fullWidth > 0 && (pip || MiniPlayerGeometry.looksLikePip(fullWidth, fullHeight, w, h))
        if (!frozen && (w != fullWidth || h != fullHeight || layoutInsets != insets)) {
            fullWidth = w
            fullHeight = h
            layoutInsets.set(insets)
            restorePlacement()
        }
        card.measure(
            exactly(fullWidth - layoutInsets.left - layoutInsets.right),
            exactly(fullHeight - layoutInsets.top - layoutInsets.bottom)
        )
        backdrop.measure(exactly(w), exactly(h))
        controls.measure(exactly(mini.width.toInt()), exactly(mini.height.toInt()))
        setMeasuredDimension(w, h)
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        backdrop.layout(0, 0, r - l, b - t)
        card.layout(
            layoutInsets.left, layoutInsets.top,
            layoutInsets.left + card.measuredWidth, layoutInsets.top + card.measuredHeight
        )
        controls.layout(0, 0, controls.measuredWidth, controls.measuredHeight)
        apply()
    }

    private fun apply() {
        val visible = state != State.HIDDEN || animator != null
        val visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (card.visibility != visibility) card.visibility = visibility
        if (card.width == 0) return

        val cardBox = Box(card.left.toFloat(), card.top.toFloat(), card.width.toFloat(), card.height.toFloat())
        val small = frozen
        val transform = if (small) {
            MiniPlayerGeometry.fill(cardBox, video(), width.toFloat(), height.toFloat())
        } else {
            MiniPlayerGeometry.transition(cardBox, video(), mini, t)
        }
        card.scaleX = transform.scale
        card.scaleY = transform.scale
        card.translationX = transform.translationX
        card.translationY = transform.translationY + if (small) 0f else away * (1f - t) * fullHeight
        clip = transform.clip
        clipRadius = if (small) 0f else radius * t / transform.scale
        card.invalidateOutline()
        card.elevation = if (small) 0f else 10 * density * t
        card.alpha = if (small) 1f else 1f - away * t

        backdrop.visibility = visibility
        backdrop.alpha = if (small) 1f else (1f - t) * (1f - away)

        // Buttons appear over the last third of the shrinking motion.
        val controlsAlpha = if (small) 0f else ((t - 0.66f) * 3f).coerceIn(0f, 1f) * (1f - away)
        controls.visibility = if (visible && controlsAlpha > 0f) View.VISIBLE else View.INVISIBLE
        controls.alpha = controlsAlpha
        controls.elevation = 11 * density
        val v = videoBounds()
        controls.translationX = v.left.toFloat()
        controls.translationY = v.top.toFloat()
    }

    // ---------------------------------------------------------------- touch

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            moved = true
            placeMini(MiniPlayerGeometry.scaleAround(mini, detector.scaleFactor, detector.focusX, detector.focusY))
            controls.requestLayout()
            apply()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private var velocity: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var candidate = false
    private var swiping = false
    private var swipeStartY = 0f

    // Chromium asks parents not to intercept as soon as a page handles touches. The swipe must still work.
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (pip) return false
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (state == State.HIDDEN) return false
            if (state == State.MINI && !mini.contains(ev.x, ev.y)) return false
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                lastY = ev.y
                moved = false
                swiping = false
                if (state == State.MINI) return true
                val v = videoBounds()
                candidate = !swipeBlocked && animator == null && v.contains(ev.x.toInt(), ev.y.toInt())
                resetVelocity(ev)
            }
            MotionEvent.ACTION_POINTER_DOWN -> candidate = false
            MotionEvent.ACTION_MOVE -> if (candidate) {
                velocity?.addMovement(ev)
                val dx = abs(ev.x - downX)
                val dy = ev.y - downY
                if (dx > slop && dx > abs(dy) || dy < -slop) candidate = false
                else if (dy > slop * 1.5f && dy > dx * 1.3f) {
                    swiping = true
                    swipeStartY = ev.y
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (swiping) return onSwipe(ev)
        if (state == State.MINI) return onMiniTouch(ev)
        return state == State.EXPANDED
    }

    private fun resetVelocity(ev: MotionEvent) {
        velocity?.recycle()
        velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
    }

    private fun onSwipe(ev: MotionEvent): Boolean {
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                // The video follows the finger one to one until it reaches the mini window.
                val travel = (mini.top - card.top - video().top).coerceAtLeast(fullHeight * 0.3f)
                t = ((ev.y - swipeStartY) / travel).coerceIn(0f, 1f)
                apply()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swiping = false
                val vy = velocity?.run { computeCurrentVelocity(1000); yVelocity } ?: 0f
                val down = if (abs(vy) > 700 * density) vy > 0 else t > 0.3f
                if (down && ev.actionMasked == MotionEvent.ACTION_UP) minimize() else expand()
            }
        }
        return true
    }

    private fun onMiniTouch(ev: MotionEvent): Boolean {
        pinch.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Catch a gliding window where it is; let an unfinished open/close complete.
                if (t == 1f) animator?.cancel() else finishAnimation()
                resetVelocity(ev)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                // Continue from the finger that stays, otherwise the window jumps.
                moved = true
                val stay = if (ev.actionMasked == MotionEvent.ACTION_POINTER_UP && ev.actionIndex == 0) 1 else 0
                lastX = ev.getX(stay)
                lastY = ev.getY(stay)
                resetVelocity(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(ev)
                if (!moved && hypot(ev.x - downX, ev.y - downY) > slop) moved = true
                if (moved && ev.pointerCount == 1) {
                    placeMini(mini.copy(left = mini.left + ev.x - lastX, top = mini.top + ev.y - lastY))
                    apply()
                }
                if (moved || ev.pointerCount > 1) {
                    lastX = ev.x
                    lastY = ev.y
                }
            }
            MotionEvent.ACTION_UP -> if (moved) glide() else tap(ev.x - mini.left, ev.y - mini.top)
            MotionEvent.ACTION_CANCEL -> savePlacement()
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        when {
            hit(playPause, x, y) -> {
                pulse(playPause)
                listener?.onMiniPlayPause()
            }
            hit(close, x, y) -> {
                hide()
                listener?.onMiniClosed()
            }
            else -> expand()
        }
    }

    private fun hit(v: View, x: Float, y: Float) = x >= v.left && x <= v.right && y >= v.top && y <= v.bottom

    private fun pulse(v: View) {
        v.animate().cancel()
        v.scaleX = 0.82f
        v.scaleY = 0.82f
        v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(easing).start()
    }

    /** A little inertia after a throw; the window stays wherever it lands. */
    private fun glide() {
        val vx: Float
        val vy: Float
        velocity.let {
            it?.computeCurrentVelocity(1000, 6000 * density)
            vx = it?.xVelocity ?: 0f
            vy = it?.yVelocity ?: 0f
        }
        val from = mini
        if (hypot(vx, vy) < 250 * density) {
            savePlacement()
            return
        }
        placeMini(from.copy(left = from.left + vx * 0.12f, top = from.top + vy * 0.12f))
        val to = mini
        savePlacement()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = PathInterpolator(0f, 0f, 0.2f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                mini = to.copy(
                    left = MiniPlayerGeometry.lerp(from.left, to.left, f),
                    top = MiniPlayerGeometry.lerp(from.top, to.top, f)
                )
                apply()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                }
            })
            start()
        }
    }
}
