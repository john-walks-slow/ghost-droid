package dev.adbgateway.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import dev.adbgateway.config.GatewayConfigStore
import kotlin.math.roundToInt

/**
 * Non-blocking, touch-passthrough true full-screen AI control soft feathered halo border
 * and optional action feedback pill. Covers status bar and bottom gesture bar without insets.
 * Gracefully degrades to a concise Toast when overlay permission is missing.
 */
class AiControlOverlayManager(
    private val context: Context,
    private val configStore: GatewayConfigStore
) {
    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var rootContainer: FrameLayout? = null
    private var haloView: HaloBorderView? = null
    private var feedbackPill: TextView? = null
    private var fallbackToast: Toast? = null
    private var attached = false

    private val hideHaloRunnable = Runnable {
        val view = haloView ?: run {
            detachIfIdle()
            return@Runnable
        }
        view.fadeOutAndStop(HALO_FADE_OUT_MS) {
            view.visibility = View.GONE
            detachIfIdle()
        }
    }

    private val hideFeedbackRunnable = Runnable {
        feedbackPill?.let { pill ->
            pill.animate().cancel()
            pill.animate()
                .alpha(0f)
                .setDuration(PILL_FADE_OUT_MS)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .withEndAction {
                    pill.visibility = View.GONE
                    detachIfIdle()
                }
                .start()
        } ?: detachIfIdle()
    }

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(appContext)

    fun notifyAiAction(displayId: Int, summary: String, showFeedback: Boolean = true) {
        val cfg = configStore.config.value
        val canDraw = hasOverlayPermission()
        val wantHalo = cfg.overlayHaloEnabled && displayId == 0 && canDraw
        val wantFeedback = cfg.actionFeedbackEnabled && showFeedback

        if (!wantHalo && !wantFeedback) return

        val cleanSummary = summary.trim().take(64).ifBlank { "执行操作" }
        val caption = "GhostDroid · $cleanSummary"

        mainHandler.post {
            runCatching {
                if (wantHalo || (wantFeedback && canDraw)) {
                    ensureAttached()
                }
                if (wantHalo) {
                    mainHandler.removeCallbacks(hideHaloRunnable)
                    haloView?.let { halo ->
                        halo.visibility = View.VISIBLE
                        halo.fadeInAndStart(HALO_FADE_IN_MS)
                    }
                    mainHandler.postDelayed(hideHaloRunnable, HALO_IDLE_HIDE_MS)
                }
                if (wantFeedback) {
                    if (canDraw) {
                        mainHandler.removeCallbacks(hideFeedbackRunnable)
                        feedbackPill?.let { pill ->
                            pill.animate().cancel()
                            pill.text = caption
                            if (pill.visibility != View.VISIBLE) {
                                pill.alpha = 0f
                                pill.visibility = View.VISIBLE
                            }
                            pill.animate()
                                .alpha(1f)
                                .setDuration(PILL_FADE_IN_MS)
                                .setInterpolator(DecelerateInterpolator())
                                .start()
                        }
                        mainHandler.postDelayed(hideFeedbackRunnable, FEEDBACK_HIDE_MS)
                    } else {
                        fallbackToast?.cancel()
                        fallbackToast = Toast.makeText(appContext, caption, Toast.LENGTH_SHORT).also {
                            it.show()
                        }
                    }
                }
            }
        }
    }

    fun hideAll() {
        mainHandler.post {
            mainHandler.removeCallbacks(hideHaloRunnable)
            mainHandler.removeCallbacks(hideFeedbackRunnable)
            runCatching {
                haloView?.stopImmediately()
                haloView?.visibility = View.GONE
                feedbackPill?.animate()?.cancel()
                feedbackPill?.visibility = View.GONE
                fallbackToast?.cancel()
                fallbackToast = null
                if (attached && rootContainer != null) {
                    windowManager?.removeViewImmediate(rootContainer)
                }
            }
            attached = false
            rootContainer = null
            haloView = null
            feedbackPill = null
        }
    }

    private fun resolveStatusBarHeightPx(): Int {
        val resId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) {
            appContext.resources.getDimensionPixelSize(resId)
        } else {
            dp(28f).roundToInt()
        }
    }

    private fun ensureAttached() {
        val wm = windowManager ?: return
        if (attached && rootContainer != null) return

        val container = FrameLayout(appContext).apply {
            isClickable = false
            isFocusable = false
        }

        val halo = HaloBorderView(appContext).apply {
            visibility = View.GONE
        }
        container.addView(
            halo,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val pill = TextView(appContext).apply {
            visibility = View.GONE
            alpha = 0f
            setTextColor(Color.parseColor("#F5F7FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            val padH = dp(14f).toInt()
            val padV = dp(7f).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#CC111827"))
                setStroke(dp(1f).toInt().coerceAtLeast(1), Color.parseColor("#557DD3FC"))
            }
            elevation = dp(6f)
        }
        val pillLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = resolveStatusBarHeightPx() + dp(12f).roundToInt()
        }
        container.addView(pill, pillLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        wm.addView(container, params)
        rootContainer = container
        haloView = halo
        feedbackPill = pill
        attached = true
    }

    private fun detachIfIdle() {
        val haloHidden = haloView == null || haloView?.visibility != View.VISIBLE
        val pillHidden = feedbackPill == null || feedbackPill?.visibility != View.VISIBLE
        if (haloHidden && pillHidden && attached && rootContainer != null) {
            runCatching {
                windowManager?.removeViewImmediate(rootContainer)
            }
            attached = false
            rootContainer = null
            haloView = null
            feedbackPill = null
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            appContext.resources.displayMetrics
        )

    private class HaloBorderView(context: Context) : View(context) {
        private val dm = context.resources.displayMetrics
        private val outerBloomWidthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16f, dm)
        private val midGlowWidthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 9f, dm)
        private val innerRimWidthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3.5f, dm)
        private val cornerRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 34f, dm)

        private val outerBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = outerBloomWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val midGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = midGlowWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = innerRimWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val shaderMatrix = Matrix()
        private var sweepShader: SweepGradient? = null
        private var angleDeg = 0f
        private var haloAlpha = 0f

        private val outerRect = RectF()
        private val midRect = RectF()
        private val innerRect = RectF()

        private var fadeAnimator: ValueAnimator? = null

        private val rotateAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                angleDeg = va.animatedValue as Float
                invalidate()
            }
        }

        // Gentle, translucent pastel-luminous palette (max 0xAA alpha)
        private val hueColors = intArrayOf(
            Color.parseColor("#AA7DD3FC"), // soft sky blue
            Color.parseColor("#AAA5B4FC"), // periwinkle indigo
            Color.parseColor("#AAC4B5FD"), // soft lavender
            Color.parseColor("#AA6EE7B7"), // mint aqua
            Color.parseColor("#AA93C5FD"), // soft blue
            Color.parseColor("#AA7DD3FC")  // loop closure
        )

        fun fadeInAndStart(durationMs: Long) {
            if (!rotateAnimator.isStarted) {
                rotateAnimator.start()
            } else if (rotateAnimator.isPaused) {
                rotateAnimator.resume()
            }
            fadeAnimator?.cancel()
            val startAlpha = haloAlpha
            if (startAlpha >= 0.99f) {
                haloAlpha = 1f
                invalidate()
                return
            }
            fadeAnimator = ValueAnimator.ofFloat(startAlpha, 1f).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator()
                addUpdateListener { va ->
                    haloAlpha = va.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun fadeOutAndStop(durationMs: Long, onEnd: () -> Unit) {
            fadeAnimator?.cancel()
            val startAlpha = haloAlpha
            if (startAlpha <= 0.01f) {
                haloAlpha = 0f
                stopRotation()
                onEnd()
                return
            }
            fadeAnimator = ValueAnimator.ofFloat(startAlpha, 0f).apply {
                duration = durationMs
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { va ->
                    haloAlpha = va.animatedValue as Float
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false

                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled) {
                            haloAlpha = 0f
                            stopRotation()
                            onEnd()
                        }
                    }
                })
                start()
            }
        }

        fun stopImmediately() {
            fadeAnimator?.cancel()
            fadeAnimator = null
            haloAlpha = 0f
            stopRotation()
            invalidate()
        }

        private fun stopRotation() {
            if (rotateAnimator.isRunning || rotateAnimator.isStarted) {
                rotateAnimator.cancel()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val cx = w / 2f
            val cy = h / 2f
            sweepShader = SweepGradient(cx, cy, hueColors, null)

            val halfOuter = outerBloomWidthPx / 2f
            outerRect.set(halfOuter, halfOuter, w - halfOuter, h - halfOuter)

            val halfMid = midGlowWidthPx / 2f
            midRect.set(halfMid, halfMid, w - halfMid, h - halfMid)

            val halfInner = innerRimWidthPx / 2f
            innerRect.set(halfInner, halfInner, w - halfInner, h - halfInner)
        }

        override fun onDraw(canvas: Canvas) {
            val shader = sweepShader ?: return
            if (haloAlpha <= 0.001f) return

            val cx = width / 2f
            val cy = height / 2f
            shaderMatrix.setRotate(angleDeg, cx, cy)
            shader.setLocalMatrix(shaderMatrix)

            outerBloomPaint.shader = shader
            outerBloomPaint.alpha = (OUTER_BLOOM_MAX_ALPHA * haloAlpha).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(outerRect, cornerRadiusPx, cornerRadiusPx, outerBloomPaint)

            midGlowPaint.shader = shader
            midGlowPaint.alpha = (MID_GLOW_MAX_ALPHA * haloAlpha).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(midRect, cornerRadiusPx, cornerRadiusPx, midGlowPaint)

            innerRimPaint.shader = shader
            innerRimPaint.alpha = (INNER_RIM_MAX_ALPHA * haloAlpha).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(innerRect, cornerRadiusPx, cornerRadiusPx, innerRimPaint)
        }

        override fun onDetachedFromWindow() {
            stopImmediately()
            super.onDetachedFromWindow()
        }

        companion object {
            private const val OUTER_BLOOM_MAX_ALPHA = 0.14f * 255f
            private const val MID_GLOW_MAX_ALPHA = 0.28f * 255f
            private const val INNER_RIM_MAX_ALPHA = 0.60f * 255f
        }
    }

    companion object {
        private const val HALO_IDLE_HIDE_MS = 3_500L
        private const val HALO_FADE_IN_MS = 350L
        private const val HALO_FADE_OUT_MS = 650L
        private const val FEEDBACK_HIDE_MS = 2_200L
        private const val PILL_FADE_IN_MS = 220L
        private const val PILL_FADE_OUT_MS = 450L
    }
}
