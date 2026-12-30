package dev.adbgateway.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.adbgateway.config.CapabilityId
import dev.adbgateway.config.GatewayConfigStore
import kotlin.math.roundToInt

/**
 * Non-blocking, touch-passthrough true full-screen AI control single-ring halo border
 * and optional tool-call feedback pill displaying the matching [CapabilityId] stroke icon.
 */
class AiControlOverlayManager(
    private val context: Context,
    private val configStore: GatewayConfigStore,
    private val onVirtualDisplayAction: ((Int) -> Unit)? = null
) {
    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var rootContainer: FrameLayout? = null
    private var haloView: HaloBorderView? = null
    private var feedbackPill: LinearLayout? = null
    private var feedbackIcon: CapabilityIconView? = null
    private var feedbackText: TextView? = null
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

    fun notifyAiAction(
        displayId: Int,
        summary: String,
        showFeedback: Boolean = true,
        capability: CapabilityId? = null
    ) {
        if (displayId > 0) {
            onVirtualDisplayAction?.invoke(displayId)
        }
        val cfg = configStore.config.value
        val canDraw = hasOverlayPermission()
        val wantHalo = cfg.overlayHaloEnabled && displayId == 0 && canDraw
        val wantFeedback = showFeedback && cfg.actionFeedbackEnabled && summary.isNotBlank() && canDraw
        if (!wantHalo && !wantFeedback) return

        mainHandler.post {
            runCatching {
                ensureAttached()
                if (wantHalo) {
                    mainHandler.removeCallbacks(hideHaloRunnable)
                    haloView?.let { halo ->
                        halo.visibility = View.VISIBLE
                        halo.fadeInAndStart(HALO_FADE_IN_MS)
                    }
                    mainHandler.postDelayed(hideHaloRunnable, HALO_IDLE_HIDE_MS)
                }
                if (wantFeedback) {
                    mainHandler.removeCallbacks(hideFeedbackRunnable)
                    feedbackIcon?.setCapability(capability ?: CapabilityId.SCREEN_CONTROL)
                    feedbackText?.text = summary
                    feedbackPill?.let { pill ->
                        pill.visibility = View.VISIBLE
                        pill.animate().cancel()
                        pill.animate()
                            .alpha(1f)
                            .setDuration(PILL_FADE_IN_MS)
                            .setInterpolator(AccelerateDecelerateInterpolator())
                            .start()
                    }
                    mainHandler.postDelayed(hideFeedbackRunnable, FEEDBACK_HIDE_MS)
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
                if (attached && rootContainer != null) {
                    windowManager?.removeViewImmediate(rootContainer)
                }
            }
            attached = false
            rootContainer = null
            haloView = null
            feedbackPill = null
            feedbackIcon = null
            feedbackText = null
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

        val pill = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            alpha = 0f
            val padStart = dp(12f).toInt()
            val padEnd = dp(14f).toInt()
            val padV = dp(7f).toInt()
            setPadding(padStart, padV, padEnd, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#CC111827"))
                setStroke(dp(1f).toInt().coerceAtLeast(1), Color.parseColor("#557DD3FC"))
            }
            elevation = dp(6f)
        }

        val iconSize = dp(16f).roundToInt()
        val capIcon = CapabilityIconView(appContext)
        val iconLp = LinearLayout.LayoutParams(iconSize, iconSize).apply {
            marginEnd = dp(6f).roundToInt()
        }
        pill.addView(capIcon, iconLp)

        val textView = TextView(appContext).apply {
            setTextColor(Color.parseColor("#F5F7FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        pill.addView(
            textView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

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
        feedbackIcon = capIcon
        feedbackText = textView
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
            feedbackIcon = null
            feedbackText = null
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            appContext.resources.displayMetrics
        )

    /**
     * Renders the exact same 15 uniform-stroke [CapabilityId] icons as CapabilityIcons.kt
     * directly on Android Canvas for the overlay feedback pill.
     */
    private class CapabilityIconView(context: Context) : View(context) {
        private var capability: CapabilityId = CapabilityId.SCREEN_CONTROL
        private val strokeWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            1.5f,
            context.resources.displayMetrics
        )
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7DD3FC")
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7DD3FC")
            style = Paint.Style.FILL
        }
        private val rect = RectF()
        private val path = Path()

        fun setCapability(cap: CapabilityId) {
            if (capability != cap) {
                capability = cap
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            path.reset()

            when (capability) {
                CapabilityId.SCREEN_CONTROL -> {
                    rect.set(w * 0.23f, h * 0.1f, w * 0.77f, h * 0.9f)
                    canvas.drawRoundRect(rect, w * 0.1f, w * 0.1f, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.43f, w * 0.11f, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.43f, strokeWidthPx * 0.55f, fillPaint)
                    canvas.drawLine(w * 0.4f, h * 0.77f, w * 0.6f, h * 0.77f, strokePaint)
                }
                CapabilityId.SHELL -> {
                    rect.set(w * 0.1f, h * 0.18f, w * 0.9f, h * 0.82f)
                    canvas.drawRoundRect(rect, w * 0.1f, w * 0.1f, strokePaint)
                    path.moveTo(w * 0.28f, h * 0.39f)
                    path.lineTo(w * 0.44f, h * 0.5f)
                    path.lineTo(w * 0.28f, h * 0.61f)
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(w * 0.53f, h * 0.61f, w * 0.72f, h * 0.61f, strokePaint)
                }
                CapabilityId.APP_FUNCTIONS -> {
                    path.moveTo(w * 0.5f, h * 0.14f)
                    path.quadTo(w * 0.54f, h * 0.46f, w * 0.86f, h * 0.5f)
                    path.quadTo(w * 0.54f, h * 0.54f, w * 0.5f, h * 0.86f)
                    path.quadTo(w * 0.46f, h * 0.54f, w * 0.14f, h * 0.5f)
                    path.quadTo(w * 0.46f, h * 0.46f, w * 0.5f, h * 0.14f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(w * 0.82f, h * 0.22f, strokeWidthPx * 0.65f, fillPaint)
                }
                CapabilityId.NOTIFICATIONS -> {
                    path.moveTo(w * 0.2f, h * 0.68f)
                    path.lineTo(w * 0.27f, h * 0.58f)
                    path.lineTo(w * 0.27f, h * 0.42f)
                    path.cubicTo(w * 0.27f, h * 0.25f, w * 0.37f, h * 0.16f, w * 0.5f, h * 0.16f)
                    path.cubicTo(w * 0.63f, h * 0.16f, w * 0.73f, h * 0.25f, w * 0.73f, h * 0.42f)
                    path.lineTo(w * 0.73f, h * 0.58f)
                    path.lineTo(w * 0.8f, h * 0.68f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(w * 0.5f, h * 0.1f, w * 0.5f, h * 0.16f, strokePaint)
                    path.reset()
                    path.moveTo(w * 0.4f, h * 0.79f)
                    path.quadTo(w * 0.5f, h * 0.9f, w * 0.6f, h * 0.79f)
                    canvas.drawPath(path, strokePaint)
                }
                CapabilityId.CLIPBOARD -> {
                    rect.set(w * 0.2f, h * 0.18f, w * 0.8f, h * 0.88f)
                    canvas.drawRoundRect(rect, w * 0.1f, w * 0.1f, strokePaint)
                    rect.set(w * 0.35f, h * 0.1f, w * 0.65f, h * 0.24f)
                    canvas.drawRoundRect(rect, w * 0.05f, w * 0.05f, strokePaint)
                    canvas.drawLine(w * 0.33f, h * 0.48f, w * 0.67f, h * 0.48f, strokePaint)
                    canvas.drawLine(w * 0.33f, h * 0.64f, w * 0.56f, h * 0.64f, strokePaint)
                }
                CapabilityId.FILES -> {
                    path.moveTo(w * 0.14f, h * 0.28f)
                    path.quadTo(w * 0.14f, h * 0.2f, w * 0.22f, h * 0.2f)
                    path.lineTo(w * 0.42f, h * 0.2f)
                    path.lineTo(w * 0.5f, h * 0.3f)
                    path.lineTo(w * 0.78f, h * 0.3f)
                    path.quadTo(w * 0.86f, h * 0.3f, w * 0.86f, h * 0.38f)
                    path.lineTo(w * 0.86f, h * 0.72f)
                    path.quadTo(w * 0.86f, h * 0.8f, w * 0.78f, h * 0.8f)
                    path.lineTo(w * 0.22f, h * 0.8f)
                    path.quadTo(w * 0.14f, h * 0.8f, w * 0.14f, h * 0.72f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                CapabilityId.CALENDAR -> {
                    rect.set(w * 0.15f, h * 0.22f, w * 0.85f, h * 0.86f)
                    canvas.drawRoundRect(rect, w * 0.12f, w * 0.12f, strokePaint)
                    canvas.drawLine(w * 0.32f, h * 0.13f, w * 0.32f, h * 0.28f, strokePaint)
                    canvas.drawLine(w * 0.68f, h * 0.13f, w * 0.68f, h * 0.28f, strokePaint)
                    canvas.drawLine(w * 0.15f, h * 0.42f, w * 0.85f, h * 0.42f, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.64f, w * 0.055f, fillPaint)
                }
                CapabilityId.ALARM -> {
                    canvas.drawCircle(w * 0.5f, h * 0.54f, w * 0.33f, strokePaint)
                    canvas.drawLine(w * 0.5f, h * 0.54f, w * 0.5f, h * 0.37f, strokePaint)
                    canvas.drawLine(w * 0.5f, h * 0.54f, w * 0.63f, h * 0.6f, strokePaint)
                    canvas.drawLine(w * 0.2f, h * 0.22f, w * 0.32f, h * 0.14f, strokePaint)
                    canvas.drawLine(w * 0.8f, h * 0.22f, w * 0.68f, h * 0.14f, strokePaint)
                }
                CapabilityId.LOCATION -> {
                    path.moveTo(w * 0.5f, h * 0.88f)
                    path.cubicTo(w * 0.28f, h * 0.66f, w * 0.2f, h * 0.52f, w * 0.2f, h * 0.4f)
                    path.cubicTo(w * 0.2f, h * 0.22f, w * 0.33f, h * 0.12f, w * 0.5f, h * 0.12f)
                    path.cubicTo(w * 0.67f, h * 0.12f, w * 0.8f, h * 0.22f, w * 0.8f, h * 0.4f)
                    path.cubicTo(w * 0.8f, h * 0.52f, w * 0.72f, h * 0.66f, w * 0.5f, h * 0.88f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.4f, w * 0.11f, strokePaint)
                }
                CapabilityId.SENSORS -> {
                    path.moveTo(w * 0.12f, h * 0.54f)
                    path.lineTo(w * 0.28f, h * 0.54f)
                    path.lineTo(w * 0.38f, h * 0.24f)
                    path.lineTo(w * 0.54f, h * 0.76f)
                    path.lineTo(w * 0.66f, h * 0.42f)
                    path.lineTo(w * 0.74f, h * 0.54f)
                    path.lineTo(w * 0.88f, h * 0.54f)
                    canvas.drawPath(path, strokePaint)
                }
                CapabilityId.CAMERA -> {
                    path.moveTo(w * 0.2f, h * 0.3f)
                    path.lineTo(w * 0.31f, h * 0.3f)
                    path.lineTo(w * 0.37f, h * 0.2f)
                    path.lineTo(w * 0.63f, h * 0.2f)
                    path.lineTo(w * 0.69f, h * 0.3f)
                    path.lineTo(w * 0.8f, h * 0.3f)
                    path.quadTo(w * 0.88f, h * 0.3f, w * 0.88f, h * 0.38f)
                    path.lineTo(w * 0.88f, h * 0.72f)
                    path.quadTo(w * 0.88f, h * 0.8f, w * 0.8f, h * 0.8f)
                    path.lineTo(w * 0.2f, h * 0.8f)
                    path.quadTo(w * 0.12f, h * 0.8f, w * 0.12f, h * 0.72f)
                    path.lineTo(w * 0.12f, h * 0.38f)
                    path.quadTo(w * 0.12f, h * 0.3f, w * 0.2f, h * 0.3f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(w * 0.5f, h * 0.55f, w * 0.15f, strokePaint)
                }
                CapabilityId.AUDIO -> {
                    rect.set(w * 0.36f, h * 0.14f, w * 0.64f, h * 0.58f)
                    canvas.drawRoundRect(rect, w * 0.14f, w * 0.14f, strokePaint)
                    rect.set(w * 0.22f, h * 0.30f, w * 0.78f, h * 0.70f)
                    canvas.drawArc(rect, 0f, 180f, false, strokePaint)
                    canvas.drawLine(w * 0.50f, h * 0.70f, w * 0.50f, h * 0.86f, strokePaint)
                    canvas.drawLine(w * 0.34f, h * 0.86f, w * 0.66f, h * 0.86f, strokePaint)
                }
                CapabilityId.CONTACTS -> {
                    canvas.drawCircle(w * 0.5f, h * 0.33f, w * 0.16f, strokePaint)
                    path.moveTo(w * 0.2f, h * 0.82f)
                    path.cubicTo(w * 0.2f, h * 0.58f, w * 0.8f, h * 0.58f, w * 0.8f, h * 0.82f)
                    canvas.drawPath(path, strokePaint)
                }
                CapabilityId.SMS -> {
                    path.moveTo(w * 0.2f, h * 0.18f)
                    path.lineTo(w * 0.8f, h * 0.18f)
                    path.quadTo(w * 0.88f, h * 0.18f, w * 0.88f, h * 0.26f)
                    path.lineTo(w * 0.88f, h * 0.62f)
                    path.quadTo(w * 0.88f, h * 0.7f, w * 0.8f, h * 0.7f)
                    path.lineTo(w * 0.42f, h * 0.7f)
                    path.lineTo(w * 0.2f, h * 0.84f)
                    path.lineTo(w * 0.2f, h * 0.7f)
                    path.quadTo(w * 0.12f, h * 0.7f, w * 0.12f, h * 0.62f)
                    path.lineTo(w * 0.12f, h * 0.26f)
                    path.quadTo(w * 0.12f, h * 0.18f, w * 0.2f, h * 0.18f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(w * 0.31f, h * 0.38f, w * 0.69f, h * 0.38f, strokePaint)
                    canvas.drawLine(w * 0.31f, h * 0.52f, w * 0.56f, h * 0.52f, strokePaint)
                }
                CapabilityId.CALLS -> {
                    path.moveTo(w * 0.24f, h * 0.2f)
                    path.lineTo(w * 0.37f, h * 0.2f)
                    path.lineTo(w * 0.42f, h * 0.36f)
                    path.lineTo(w * 0.34f, h * 0.44f)
                    path.cubicTo(w * 0.4f, h * 0.56f, w * 0.44f, h * 0.6f, w * 0.56f, h * 0.66f)
                    path.lineTo(w * 0.64f, h * 0.58f)
                    path.lineTo(w * 0.8f, h * 0.63f)
                    path.lineTo(w * 0.8f, h * 0.76f)
                    path.cubicTo(w * 0.8f, h * 0.82f, w * 0.72f, h * 0.84f, w * 0.66f, h * 0.82f)
                    path.cubicTo(w * 0.38f, h * 0.74f, w * 0.26f, h * 0.62f, w * 0.18f, h * 0.34f)
                    path.cubicTo(w * 0.16f, h * 0.28f, w * 0.18f, h * 0.2f, w * 0.24f, h * 0.2f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
            }
        }
    }

    private class HaloBorderView(context: Context) : View(context) {
        private val dm = context.resources.displayMetrics
        private val ringWidthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 5f, dm)
        private val cornerRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 34f, dm)

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ringWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val shaderMatrix = Matrix()
        private var sweepShader: SweepGradient? = null
        private var angleDeg = 0f
        private var haloAlpha = 0f

        private val ringRect = RectF()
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

        // Gentle, luminous single-ring gradient palette
        private val hueColors = intArrayOf(
            Color.parseColor("#CC7DD3FC"), // soft sky blue
            Color.parseColor("#CCA5B4FC"), // periwinkle indigo
            Color.parseColor("#CCC4B5FD"), // soft lavender
            Color.parseColor("#CC6EE7B7"), // mint aqua
            Color.parseColor("#CC93C5FD"), // soft blue
            Color.parseColor("#CC7DD3FC")  // loop closure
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

            val halfStroke = ringWidthPx / 2f
            ringRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
        }

        override fun onDraw(canvas: Canvas) {
            val shader = sweepShader ?: return
            if (haloAlpha <= 0.001f) return

            val cx = width / 2f
            val cy = height / 2f
            shaderMatrix.setRotate(angleDeg, cx, cy)
            shader.setLocalMatrix(shaderMatrix)

            ringPaint.shader = shader
            ringPaint.alpha = (RING_MAX_ALPHA * haloAlpha).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(ringRect, cornerRadiusPx, cornerRadiusPx, ringPaint)
        }

        override fun onDetachedFromWindow() {
            stopImmediately()
            super.onDetachedFromWindow()
        }

        companion object {
            private const val RING_MAX_ALPHA = 0.72f * 255f
        }
    }

    companion object {
        private const val HALO_IDLE_HIDE_MS = 3_500L
        private const val HALO_FADE_IN_MS = 350L
        private const val HALO_FADE_OUT_MS = 650L
        private const val FEEDBACK_HIDE_MS = 2_200L
        private const val PILL_FADE_IN_MS = 180L
        private const val PILL_FADE_OUT_MS = 450L
    }
}
