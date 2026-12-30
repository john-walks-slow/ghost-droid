package dev.adbgateway.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.adbgateway.config.GatewayConfigStore
import dev.adbgateway.shizuku.ShizukuManager
import dev.adbgateway.shizuku.VirtualDisplayInfo
import dev.adbgateway.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Material 3 / Android Bubbles-grade floating Picture-in-Picture overlay for Virtual Displays.
 *
 * - Dynamic Light/Dark M3 tonal palette, rounded 24dp card, crisp stroke vector icons.
 * - True circular 56dp collapsed Bubble with magnetic edge-snap spring physics & VelocityTracker fling.
 * - Magnetic circular bottom dismiss target with haptic feedback; dropping there disables the setting.
 * - Dedicated "接管" tonal pill opens DisplayScreen WITH Human Takeover; tapping title/preview is view-only.
 * - Persistent lifecycle: automatically reappears whenever leaving DisplayScreen while enabled & active.
 */
class VirtualDisplayPipManager(
    private val context: Context,
    private val configStore: GatewayConfigStore,
    private val shizukuManager: ShizukuManager
) {
    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    @Volatile
    private var fullscreenPreviewDisplayId: Int? = null

    @Volatile
    private var lastActiveDisplayId: Int? = null

    private var pipContainer: View? = null
    private var pipParams: WindowManager.LayoutParams? = null
    private var activeAnim: ValueAnimator? = null

    private var dismissTarget: DismissCircleView? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var dismissAttached = false

    private var currentInfo: VirtualDisplayInfo? = null
    private var attached = false
    private var minimized = false
    private var dockedOnLeft = false
    private var lastExpandedX: Int = -1
    private var lastExpandedY: Int = -1
    private var lastBubbleY: Int = -1

    private data class Palette(
        val surface: Int,
        val surfaceVariant: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val outline: Int,
        val primary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val error: Int,
        val errorContainer: Int,
        val onErrorContainer: Int
    )

    private fun currentPalette(): Palette {
        val night = (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) {
            Palette(
                surface = Color.parseColor("#F0232731"),
                surfaceVariant = Color.parseColor("#FF2E3340"),
                onSurface = Color.parseColor("#FFE5E8F0"),
                onSurfaceVariant = Color.parseColor("#FFAAB3C5"),
                outline = Color.parseColor("#44AAB3C5"),
                primary = Color.parseColor("#FF60A5FA"),
                primaryContainer = Color.parseColor("#FF1D3B63"),
                onPrimaryContainer = Color.parseColor("#FFD6E6FF"),
                error = Color.parseColor("#FFFFB4AB"),
                errorContainer = Color.parseColor("#FF93000A"),
                onErrorContainer = Color.parseColor("#FFFFDAD6")
            )
        } else {
            Palette(
                surface = Color.parseColor("#F2F4F6FB"),
                surfaceVariant = Color.parseColor("#FFE6EAF2"),
                onSurface = Color.parseColor("#FF1A1D24"),
                onSurfaceVariant = Color.parseColor("#FF586070"),
                outline = Color.parseColor("#331A1D24"),
                primary = Color.parseColor("#FF1D4ED8"),
                primaryContainer = Color.parseColor("#FFD6E6FF"),
                onPrimaryContainer = Color.parseColor("#FF0B2545"),
                error = Color.parseColor("#FFBA1A1A"),
                errorContainer = Color.parseColor("#FFFFDAD6"),
                onErrorContainer = Color.parseColor("#FF410002")
            )
        }
    }

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(appContext)

    fun setFullscreenPreviewDisplayId(displayId: Int?) {
        val prevFullscreen = fullscreenPreviewDisplayId
        fullscreenPreviewDisplayId = displayId
        if (displayId != null) {
            lastActiveDisplayId = displayId
            mainHandler.post {
                if (attached && currentInfo?.displayId == displayId) {
                    removePipViewOnly()
                    removeDismissTarget()
                } else if (attached) {
                    dismiss(detachSurface = true)
                }
            }
        } else if (prevFullscreen != null) {
            lastActiveDisplayId = prevFullscreen
            maybeShowForActiveDisplay(prevFullscreen)
        }
    }

    fun onVirtualDisplayCreated(info: VirtualDisplayInfo) {
        lastActiveDisplayId = info.displayId
        if (configStore.config.value.virtualDisplayPipEnabled && hasOverlayPermission()) {
            if (fullscreenPreviewDisplayId != info.displayId) {
                mainHandler.post { showForDisplay(info) }
            }
        }
    }

    fun notifyVirtualDisplayActivity(displayId: Int) {
        if (displayId <= 0) return
        lastActiveDisplayId = displayId
        maybeShowForActiveDisplay(displayId)
    }

    fun maybeShowForActiveDisplay(preferredDisplayId: Int? = lastActiveDisplayId) {
        val cfg = configStore.config.value
        if (!cfg.virtualDisplayPipEnabled) return
        if (!hasOverlayPermission()) return

        val targetId = preferredDisplayId
        if (targetId != null && fullscreenPreviewDisplayId == targetId) return
        if (attached && currentInfo != null && (targetId == null || currentInfo?.displayId == targetId)) return

        scope.launch {
            val all = runCatching { shizukuManager.listVirtualDisplaysParsed() }.getOrDefault(emptyList())
            val info = if (targetId != null) {
                all.firstOrNull { it.displayId == targetId } ?: all.firstOrNull()
            } else {
                all.firstOrNull()
            } ?: return@launch

            lastActiveDisplayId = info.displayId
            if (fullscreenPreviewDisplayId == info.displayId) return@launch
            if (!configStore.config.value.virtualDisplayPipEnabled) return@launch
            mainHandler.post {
                showForDisplay(info)
            }
        }
    }

    fun dismissIfShowing(displayId: Int) {
        if (lastActiveDisplayId == displayId) lastActiveDisplayId = null
        mainHandler.post {
            if (currentInfo?.displayId == displayId) {
                dismiss(detachSurface = true)
            }
        }
    }

    fun dismiss(detachSurface: Boolean = true) {
        mainHandler.post {
            activeAnim?.cancel()
            activeAnim = null
            removeDismissTarget()
            val prevId = currentInfo?.displayId
            removePipViewOnly()
            if (detachSurface && prevId != null && fullscreenPreviewDisplayId != prevId) {
                shizukuManager.detachPreviewSurface(prevId)
            }
        }
    }

    private fun closeAndDisableSetting() {
        val currentCfg = configStore.config.value
        if (currentCfg.virtualDisplayPipEnabled) {
            configStore.save(currentCfg.copy(virtualDisplayPipEnabled = false))
        }
        dismiss(detachSurface = true)
    }

    private fun removePipViewOnly() {
        activeAnim?.cancel()
        activeAnim = null
        val view = pipContainer
        if (attached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        attached = false
        pipContainer = null
        pipParams = null
        currentInfo = null
    }

    private fun animatePosition(
        view: View,
        lp: WindowManager.LayoutParams,
        targetX: Int,
        targetY: Int,
        overshoot: Boolean = false,
        durationMs: Long = 260L,
        onEnd: (() -> Unit)? = null
    ) {
        val wm = windowManager ?: return
        activeAnim?.cancel()
        val startX = lp.x
        val startY = lp.y
        if (startX == targetX && startY == targetY) {
            onEnd?.invoke()
            return
        }
        activeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = if (overshoot) OvershootInterpolator(1.05f) else DecelerateInterpolator(2.0f)
            addUpdateListener { anim ->
                if (!attached || pipContainer !== view) {
                    anim.cancel()
                    return@addUpdateListener
                }
                val f = anim.animatedValue as Float
                lp.x = startX + ((targetX - startX) * f).roundToInt()
                lp.y = startY + ((targetY - startY) * f).roundToInt()
                runCatching { wm.updateViewLayout(view, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    private fun ensureDismissTarget(): DismissCircleView? {
        val wm = windowManager ?: return null
        if (dismissAttached && dismissTarget != null) return dismissTarget

        val size = dp(64f).roundToInt()
        val pal = currentPalette()
        val view = DismissCircleView(appContext, pal.surface, pal.onSurface, pal.errorContainer, pal.onErrorContainer).apply {
            alpha = 0f
            scaleX = 0.72f
            scaleY = 0.72f
            elevation = dp(10f)
        }
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = resolveNavBarHeightPx() + dp(28f).roundToInt()
        }
        runCatching {
            wm.addView(view, lp)
            dismissTarget = view
            dismissParams = lp
            dismissAttached = true
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .setInterpolator(OvershootInterpolator(1.4f))
                .start()
        }
        return dismissTarget
    }

    private fun removeDismissTarget() {
        val view = dismissTarget ?: return
        dismissAttached = false
        dismissTarget = null
        dismissParams = null
        view.animate()
            .alpha(0f)
            .scaleX(0.65f)
            .scaleY(0.65f)
            .setDuration(150L)
            .withEndAction {
                runCatching { windowManager?.removeViewImmediate(view) }
            }
            .start()
    }

    private fun dismissCenter(): Pair<Float, Float> {
        val dm = appContext.resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val size = dp(64f)
        val bottomMargin = resolveNavBarHeightPx() + dp(28f)
        val cy = dm.heightPixels - bottomMargin - size / 2f
        return cx to cy
    }

    private fun isOverDismissMagnet(rawX: Float, rawY: Float): Boolean {
        val (cx, cy) = dismissCenter()
        return hypot(rawX - cx, rawY - cy) <= dp(78f)
    }

    private fun showForDisplay(info: VirtualDisplayInfo) {
        val wm = windowManager ?: return
        if (!hasOverlayPermission()) return
        if (!configStore.config.value.virtualDisplayPipEnabled) return
        if (fullscreenPreviewDisplayId == info.displayId) return

        if (attached && currentInfo?.displayId != info.displayId) {
            val prevId = currentInfo?.displayId
            removePipViewOnly()
            if (prevId != null && fullscreenPreviewDisplayId != prevId) {
                shizukuManager.detachPreviewSurface(prevId)
            }
        }
        if (attached && currentInfo?.displayId == info.displayId) return

        if (minimized) {
            showCollapsedBubble(wm, info)
        } else {
            showExpandedCard(wm, info)
        }
    }

    /**
     * Native Android Bubbles-style circular 56dp edge-docked bubble.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun showCollapsedBubble(wm: WindowManager, info: VirtualDisplayInfo) {
        val dm = appContext.resources.displayMetrics
        val pal = currentPalette()
        val size = dp(56f).roundToInt()
        val tuckPx = dp(6f).roundToInt()
        val safeTop = resolveStatusBarHeightPx() + dp(10f).roundToInt()
        val safeBottom = (dm.heightPixels - resolveNavBarHeightPx() - size - dp(16f).roundToInt()).coerceAtLeast(safeTop)

        val bubble = FrameLayout(appContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.primaryContainer)
                setStroke(dp(1f).roundToInt().coerceAtLeast(1), pal.outline)
            }
            elevation = dp(10f)
            alpha = 0f
            scaleX = 0.7f
            scaleY = 0.7f
        }

        val iconView = DisplayBubbleIconView(appContext, pal.onPrimaryContainer)
        val iconSize = dp(24f).roundToInt()
        bubble.addView(
            iconView,
            FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
        )

        val defaultY = safeTop + dp(110f).roundToInt()
        val dockedX = if (dockedOnLeft) -tuckPx else (dm.widthPixels - size + tuckPx)
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dockedX
            y = (if (lastBubbleY >= 0) lastBubbleY else defaultY).coerceIn(safeTop, safeBottom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var overMagnet = false
        var velocityTracker: VelocityTracker? = null

        bubble.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeAnim?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    overMagnet = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(100).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        v.animate().scaleX(1.04f).scaleY(1.04f).setDuration(120).start()
                        ensureDismissTarget()
                    }
                    if (dragging) {
                        val nowOver = isOverDismissMagnet(event.rawX, event.rawY)
                        if (nowOver != overMagnet) {
                            overMagnet = nowOver
                            dismissTarget?.setActive(nowOver)
                            if (nowOver) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                        if (nowOver) {
                            val (cx, cy) = dismissCenter()
                            lp.x = (cx - size / 2f).roundToInt()
                            lp.y = (cy - size / 2f).roundToInt()
                        } else {
                            lp.x = (startX + dx).coerceIn(-tuckPx, dm.widthPixels - size + tuckPx)
                            lp.y = (startY + dy).coerceIn(safeTop, safeBottom)
                            lastBubbleY = lp.y
                        }
                        runCatching { wm.updateViewLayout(bubble, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    removeDismissTarget()

                    if (event.actionMasked == MotionEvent.ACTION_UP && overMagnet) {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        closeAndDisableSetting()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !dragging) {
                        minimized = false
                        removePipViewOnly()
                        showExpandedCard(wm, info)
                    } else {
                        val centerX = lp.x + size / 2f
                        dockedOnLeft = when {
                            vx < -700f -> true
                            vx > 700f -> false
                            else -> centerX < dm.widthPixels / 2f
                        }
                        val targetX = if (dockedOnLeft) -tuckPx else (dm.widthPixels - size + tuckPx)
                        val targetY = lp.y.coerceIn(safeTop, safeBottom)
                        lastBubbleY = targetY
                        animatePosition(bubble, lp, targetX, targetY, overshoot = true, durationMs = 280L)
                    }
                    true
                }

                else -> false
            }
        }

        runCatching {
            wm.addView(bubble, lp)
            pipContainer = bubble
            pipParams = lp
            currentInfo = info
            attached = true
            bubble.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(OvershootInterpolator(1.3f))
                .start()
        }
    }

    /**
     * Material 3 tonal floating preview card with live SurfaceView, crisp stroke icons,
     * dedicated "接管" tonal pill, edge-dock minimize, and magnetic trash dismiss.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun showExpandedCard(wm: WindowManager, info: VirtualDisplayInfo) {
        val dm = appContext.resources.displayMetrics
        val pal = currentPalette()
        val ratio = (info.width.toFloat() / info.height.coerceAtLeast(1).toFloat()).coerceIn(0.42f, 2.2f)
        val isLandscape = ratio > 1.05f
        val previewW: Int
        val previewH: Int
        if (isLandscape) {
            previewW = dp(212f).roundToInt()
            previewH = (previewW / ratio).roundToInt().coerceIn(dp(104f).roundToInt(), dp(164f).roundToInt())
        } else {
            val maxH = dp(232f).roundToInt()
            val targetW = dp(128f).roundToInt()
            val derivedH = (targetW / ratio).roundToInt()
            if (derivedH > maxH) {
                previewH = maxH
                previewW = (maxH * ratio).roundToInt().coerceAtLeast(dp(96f).roundToInt())
            } else {
                previewW = targetW
                previewH = derivedH.coerceAtLeast(dp(132f).roundToInt())
            }
        }

        val pad = dp(6f).roundToInt()
        val cardOuterW = previewW + pad * 2
        val cardApproxH = previewH + dp(40f).roundToInt()
        val marginH = dp(12f).roundToInt()
        val safeTop = resolveStatusBarHeightPx() + dp(10f).roundToInt()
        val safeBottom = (dm.heightPixels - resolveNavBarHeightPx() - cardApproxH - dp(12f).roundToInt()).coerceAtLeast(safeTop)

        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22f)
                setColor(pal.surface)
                setStroke(dp(1f).roundToInt().coerceAtLeast(1), pal.outline)
            }
            elevation = dp(12f)
            setPadding(pad, dp(6f).roundToInt(), pad, pad)
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
        }

        // Clean M3 header bar: live dot + display name (tap = view only) + vector minimize icon
        val header = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f).roundToInt(), 0, dp(2f).roundToInt(), dp(6f).roundToInt())
        }



        val title = TextView(appContext).apply {
            text = "${info.name.ifBlank { "VD" }} #${info.displayId}"
            setTextColor(pal.onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val minBtn = MinimizeIconView(appContext, pal.onSurfaceVariant).apply {
            contentDescription = "最小化为气泡"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.surfaceVariant)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                dockToBubble(wm, info, toLeft = dockedOnLeft)
            }
        }
        header.addView(minBtn, LinearLayout.LayoutParams(dp(24f).roundToInt(), dp(24f).roundToInt()))
        card.addView(header, LinearLayout.LayoutParams(previewW, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Rounded M3 inner preview viewport
        val previewFrame = FrameLayout(appContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16f)
                setColor(Color.BLACK)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(16f))
                }
            }
            clipToOutline = true
        }

        val surfaceView = SurfaceView(appContext).apply {
            setZOrderMediaOverlay(true)
            holder.setFixedSize(info.width.coerceAtLeast(1), info.height.coerceAtLeast(1))
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    holder.setFixedSize(info.width.coerceAtLeast(1), info.height.coerceAtLeast(1))
                    if (fullscreenPreviewDisplayId != info.displayId) {
                        shizukuManager.attachPreviewSurface(
                            info.displayId,
                            holder.surface,
                            info.width,
                            info.height
                        )
                    }
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (fullscreenPreviewDisplayId != info.displayId) {
                        shizukuManager.attachPreviewSurface(
                            info.displayId,
                            holder.surface,
                            info.width,
                            info.height
                        )
                    }
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    if (fullscreenPreviewDisplayId != info.displayId) {
                        shizukuManager.detachPreviewSurface(info.displayId)
                    }
                }
            })
        }
        previewFrame.addView(
            surfaceView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        // Dedicated M3 tonal pill "接管" -> ONLY this opens WITH takeover!
        val takeoverPill = TextView(appContext).apply {
            text = "接管"
            setTextColor(pal.onPrimaryContainer)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            paint.isFakeBoldText = true
            setPadding(dp(14f).roundToInt(), dp(5f).roundToInt(), dp(14f).roundToInt(), dp(5f).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(pal.primaryContainer)
            }
            elevation = dp(4f)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                openFullscreen(info.displayId, autoTakeover = true)
            }
        }
        previewFrame.addView(
            takeoverPill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(8f).roundToInt()
            }
        )

        card.addView(previewFrame, LinearLayout.LayoutParams(previewW, previewH))

        val defaultX = (dm.widthPixels - cardOuterW - marginH).coerceAtLeast(marginH)
        val defaultY = safeTop + dp(60f).roundToInt()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (if (lastExpandedX >= 0) lastExpandedX else defaultX)
                .coerceIn(marginH, (dm.widthPixels - cardOuterW - marginH).coerceAtLeast(marginH))
            y = (if (lastExpandedY >= 0) lastExpandedY else defaultY).coerceIn(safeTop, safeBottom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        val dockEdgeMarginPx = dp(24f)
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var overMagnet = false
        var velocityTracker: VelocityTracker? = null

        val dragAndViewListener = View.OnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeAnim?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    overMagnet = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        card.animate().scaleX(0.97f).scaleY(0.97f).setDuration(110).start()
                        ensureDismissTarget()
                    }
                    if (dragging && attached && pipContainer != null) {
                        val nowOver = isOverDismissMagnet(event.rawX, event.rawY)
                        if (nowOver != overMagnet) {
                            overMagnet = nowOver
                            dismissTarget?.setActive(nowOver)
                            if (nowOver) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                        lp.x = (startX + dx).coerceIn(-(cardOuterW / 2), (dm.widthPixels - cardOuterW / 2).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(safeTop, (dm.heightPixels - dp(80f).roundToInt()).coerceAtLeast(safeTop))
                        lastExpandedY = lp.y
                        runCatching { wm.updateViewLayout(card, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    card.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    removeDismissTarget()

                    if (event.actionMasked == MotionEvent.ACTION_UP && overMagnet) {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        closeAndDisableSetting()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !dragging) {
                        // Tapping title or preview opens DisplayScreen view-only (NO takeover)
                        openFullscreen(info.displayId, autoTakeover = false)
                    } else {
                        val flungLeft = vx < -1100f || lp.x < -dockEdgeMarginPx
                        val flungRight = vx > 1100f || lp.x > dm.widthPixels - cardOuterW + dockEdgeMarginPx
                        when {
                            flungLeft -> dockToBubble(wm, info, toLeft = true)
                            flungRight -> dockToBubble(wm, info, toLeft = false)
                            else -> {
                                val minX = marginH
                                val maxX = (dm.widthPixels - cardOuterW - marginH).coerceAtLeast(marginH)
                                val snapX = if ((lp.x + cardOuterW / 2) < dm.widthPixels / 2) minX else maxX
                                val snapY = lp.y.coerceIn(safeTop, safeBottom)
                                lastExpandedX = snapX
                                lastExpandedY = snapY
                                dockedOnLeft = snapX == minX
                                animatePosition(card, lp, snapX, snapY, overshoot = true, durationMs = 260L)
                            }
                        }
                    }
                    true
                }

                else -> false
            }
        }

        previewFrame.setOnTouchListener(dragAndViewListener)
        title.setOnTouchListener(dragAndViewListener)

        runCatching {
            wm.addView(card, lp)
            pipContainer = card
            pipParams = lp
            currentInfo = info
            attached = true
            card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }
    }

    private fun dockToBubble(wm: WindowManager, info: VirtualDisplayInfo, toLeft: Boolean) {
        dockedOnLeft = toLeft
        minimized = true
        lastBubbleY = lastExpandedY
        val prevId = currentInfo?.displayId
        removePipViewOnly()
        if (prevId != null && fullscreenPreviewDisplayId != prevId) {
            shizukuManager.detachPreviewSurface(prevId)
        }
        showCollapsedBubble(wm, info)
    }

    private fun openFullscreen(displayId: Int, autoTakeover: Boolean) {
        dismiss(detachSurface = true)
        if (autoTakeover) {
            shizukuManager.setHumanTakeover(true)
        }
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            putExtra(MainActivity.EXTRA_OPEN_TAB, 1)
            putExtra(MainActivity.EXTRA_VIRTUAL_DISPLAY_ID, displayId)
            putExtra(MainActivity.EXTRA_AUTO_TAKEOVER, autoTakeover)
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun resolveStatusBarHeightPx(): Int {
        val resId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) appContext.resources.getDimensionPixelSize(resId) else dp(28f).roundToInt()
    }

    private fun resolveNavBarHeightPx(): Int {
        val resId = appContext.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) appContext.resources.getDimensionPixelSize(resId) else dp(24f).roundToInt()
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, appContext.resources.displayMetrics)

    /**
     * Clean Material 3 virtual-display monitor stroke icon for the collapsed circular bubble.
     */
    private class DisplayBubbleIconView(context: Context, color: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.9f, resources.displayMetrics)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val padX = w * 0.12f
            val top = h * 0.16f
            val bottom = h * 0.70f
            val r = w * 0.12f
            canvas.drawRoundRect(padX, top, w - padX, bottom, r, r, paint)
            // Monitor stand stem + base
            canvas.drawLine(w * 0.50f, bottom, w * 0.50f, h * 0.84f, paint)
            canvas.drawLine(w * 0.32f, h * 0.84f, w * 0.68f, h * 0.84f, paint)
        }
    }

    /**
     * Crisp vector minimize dash icon inside the header circular button.
     */
    private class MinimizeIconView(context: Context, color: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.8f, resources.displayMetrics)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val half = width * 0.22f
            canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        }
    }

    /**
     * Native Android Bubbles-style circular dismiss target with magnetic active state & crisp drawn X.
     */
    private class DismissCircleView(
        context: Context,
        private val idleBg: Int,
        private val idleFg: Int,
        private val activeBg: Int,
        private val activeFg: Int
    ) : View(context) {
        private var active = false
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = idleBg }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = idleFg
            alpha = 64
            strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.2f, resources.displayMetrics)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = idleFg
            strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2.2f, resources.displayMetrics)
        }

        fun setActive(isActive: Boolean) {
            if (active == isActive) return
            active = isActive
            bgPaint.color = if (active) activeBg else idleBg
            iconPaint.color = if (active) activeFg else idleFg
            strokePaint.color = if (active) activeFg else idleFg
            strokePaint.alpha = if (active) 140 else 64
            animate()
                .scaleX(if (active) 1.18f else 1f)
                .scaleY(if (active) 1.18f else 1f)
                .setDuration(150L)
                .setInterpolator(OvershootInterpolator(1.6f))
                .start()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - strokePaint.strokeWidth
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, strokePaint)
            val d = r * 0.34f
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, iconPaint)
            canvas.drawLine(cx + d, cy - d, cx - d, cy + d, iconPaint)
        }
    }
}
