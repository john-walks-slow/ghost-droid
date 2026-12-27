package dev.adbgateway.overlay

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
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import dev.adbgateway.config.GatewayConfigStore

/**
 * Non-blocking, touch-passthrough main-display AI control halo border and optional action feedback pill.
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
        haloView?.stopAnimation()
        haloView?.visibility = View.GONE
        detachIfIdle()
    }

    private val hideFeedbackRunnable = Runnable {
        feedbackPill?.animate()?.alpha(0f)?.setDuration(220L)?.withEndAction {
            feedbackPill?.visibility = View.GONE
            detachIfIdle()
        }?.start()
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
                    haloView?.visibility = View.VISIBLE
                    haloView?.startAnimation()
                    mainHandler.postDelayed(hideHaloRunnable, HALO_IDLE_HIDE_MS)
                }
                if (wantFeedback) {
                    if (canDraw) {
                        mainHandler.removeCallbacks(hideFeedbackRunnable)
                        feedbackPill?.let { pill ->
                            pill.animate().cancel()
                            pill.text = caption
                            pill.alpha = 1f
                            pill.visibility = View.VISIBLE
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
                haloView?.stopAnimation()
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
            setTextColor(Color.parseColor("#F5F7FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            val padH = dp(14f).toInt()
            val padV = dp(7f).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#CC111827"))
                setStroke(dp(1f).toInt().coerceAtLeast(1), Color.parseColor("#5538BDF8"))
            }
            elevation = dp(6f)
        }
        val pillLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(46f).toInt()
        }
        container.addView(pill, pillLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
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
        private val strokeWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            5f,
            context.resources.displayMetrics
        )
        private val innerGlowWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            13f,
            context.resources.displayMetrics
        )
        private val cornerRadiusPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            28f,
            context.resources.displayMetrics
        )

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = innerGlowWidthPx
            alpha = 88
        }
        private val shaderMatrix = Matrix()
        private var sweepShader: SweepGradient? = null
        private var angleDeg = 0f
        private val borderRect = RectF()
        private val glowRect = RectF()

        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 3200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                angleDeg = va.animatedValue as Float
                invalidate()
            }
        }

        private val hueColors = intArrayOf(
            Color.parseColor("#38BDF8"), // sky cyan
            Color.parseColor("#818CF8"), // indigo
            Color.parseColor("#C084FC"), // violet
            Color.parseColor("#F472B6"), // pink
            Color.parseColor("#34D399"), // emerald
            Color.parseColor("#38BDF8")  // loop closure
        )

        fun startAnimation() {
            if (!animator.isStarted) {
                animator.start()
            } else if (animator.isPaused) {
                animator.resume()
            }
        }

        fun stopAnimation() {
            if (animator.isRunning || animator.isStarted) {
                animator.cancel()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val cx = w / 2f
            val cy = h / 2f
            sweepShader = SweepGradient(cx, cy, hueColors, null)
            val halfStroke = strokeWidthPx / 2f
            borderRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
            val halfGlow = innerGlowWidthPx / 2f
            glowRect.set(halfGlow, halfGlow, w - halfGlow, h - halfGlow)
        }

        override fun onDraw(canvas: Canvas) {
            val shader = sweepShader ?: return
            val cx = width / 2f
            val cy = height / 2f
            shaderMatrix.setRotate(angleDeg, cx, cy)
            shader.setLocalMatrix(shaderMatrix)
            glowPaint.shader = shader
            ringPaint.shader = shader
            canvas.drawRoundRect(glowRect, cornerRadiusPx, cornerRadiusPx, glowPaint)
            canvas.drawRoundRect(borderRect, cornerRadiusPx, cornerRadiusPx, ringPaint)
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }
    }

    companion object {
        private const val HALO_IDLE_HIDE_MS = 3_500L
        private const val FEEDBACK_HIDE_MS = 2_200L
    }
}
