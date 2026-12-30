package dev.adbgateway.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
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
import kotlin.math.roundToInt

/**
 * Draggable floating Picture-in-Picture preview overlay for active Virtual Displays.
 * Auto-appears when AI operates on a virtual display (if enabled in settings and the
 * fullscreen DisplayScreen is not already showing that display). Tapping the preview
 * jumps straight into DisplayScreen with Human Takeover enabled.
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

    private var pipContainer: View? = null
    private var pipParams: WindowManager.LayoutParams? = null
    private var currentInfo: VirtualDisplayInfo? = null
    private var attached = false

    private val idleHideRunnable = Runnable {
        dismiss(detachSurface = true)
    }

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(appContext)

    fun setFullscreenPreviewDisplayId(displayId: Int?) {
        fullscreenPreviewDisplayId = displayId
        if (displayId != null) {
            // Release PiP immediately without detaching the display if fullscreen is taking over
            mainHandler.post {
                if (attached && currentInfo?.displayId == displayId) {
                    removeViewOnly()
                } else if (attached) {
                    dismiss(detachSurface = true)
                }
            }
        }
    }

    fun notifyVirtualDisplayActivity(displayId: Int) {
        if (displayId <= 0) return
        val cfg = configStore.config.value
        if (!cfg.virtualDisplayPipEnabled) return
        if (!hasOverlayPermission()) return
        if (fullscreenPreviewDisplayId == displayId) return

        // Fast path: already showing this display — just reset idle hide timer
        val shown = currentInfo
        if (attached && shown != null && shown.displayId == displayId) {
            mainHandler.post {
                mainHandler.removeCallbacks(idleHideRunnable)
                mainHandler.postDelayed(idleHideRunnable, PIP_IDLE_HIDE_MS)
            }
            return
        }

        scope.launch {
            val info = runCatching {
                shizukuManager.listVirtualDisplaysParsed().firstOrNull { it.displayId == displayId }
            }.getOrNull() ?: return@launch
            if (fullscreenPreviewDisplayId == displayId) return@launch
            mainHandler.post {
                showForDisplay(info)
            }
        }
    }

    fun dismissIfShowing(displayId: Int) {
        mainHandler.post {
            if (currentInfo?.displayId == displayId) {
                dismiss(detachSurface = true)
            }
        }
    }

    fun dismiss(detachSurface: Boolean = true) {
        mainHandler.post {
            mainHandler.removeCallbacks(idleHideRunnable)
            val prevId = currentInfo?.displayId
            removeViewOnly()
            if (detachSurface && prevId != null && fullscreenPreviewDisplayId != prevId) {
                shizukuManager.detachPreviewSurface(prevId)
            }
        }
    }

    private fun removeViewOnly() {
        val view = pipContainer
        if (attached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        attached = false
        pipContainer = null
        pipParams = null
        currentInfo = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showForDisplay(info: VirtualDisplayInfo) {
        val wm = windowManager ?: return
        if (!hasOverlayPermission()) return
        if (fullscreenPreviewDisplayId == info.displayId) return

        mainHandler.removeCallbacks(idleHideRunnable)

        // If switching from another display, tear down the old overlay cleanly first
        if (attached && currentInfo?.displayId != info.displayId) {
            val prevId = currentInfo?.displayId
            removeViewOnly()
            if (prevId != null && fullscreenPreviewDisplayId != prevId) {
                shizukuManager.detachPreviewSurface(prevId)
            }
        }
        if (attached && currentInfo?.displayId == info.displayId) {
            mainHandler.postDelayed(idleHideRunnable, PIP_IDLE_HIDE_MS)
            return
        }

        val ratio = (info.width.toFloat() / info.height.coerceAtLeast(1).toFloat()).coerceIn(0.42f, 2.2f)
        val isLandscape = ratio > 1.05f
        val previewW: Int
        val previewH: Int
        if (isLandscape) {
            previewW = dp(196f).roundToInt()
            previewH = (previewW / ratio).roundToInt().coerceIn(dp(96f).roundToInt(), dp(156f).roundToInt())
        } else {
            val maxH = dp(224f).roundToInt()
            val targetW = dp(120f).roundToInt()
            val derivedH = (targetW / ratio).roundToInt()
            if (derivedH > maxH) {
                previewH = maxH
                previewW = (maxH * ratio).roundToInt().coerceAtLeast(dp(88f).roundToInt())
            } else {
                previewW = targetW
                previewH = derivedH.coerceAtLeast(dp(120f).roundToInt())
            }
        }

        val cornerRadiusPx = dp(16f)
        val borderPad = dp(4f).roundToInt()

        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(Color.parseColor("#EC141923"))
                setStroke(dp(1.2f).roundToInt().coerceAtLeast(1), Color.parseColor("#887DD3FC"))
            }
            elevation = dp(10f)
            setPadding(borderPad, dp(4f).roundToInt(), borderPad, borderPad)
        }

        // Compact header bar: cyan live dot + display title + close button
        val header = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f).roundToInt(), dp(2f).roundToInt(), dp(2f).roundToInt(), dp(4f).roundToInt())
        }

        val dot = View(appContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#38BDF8"))
            }
        }
        header.addView(
            dot,
            LinearLayout.LayoutParams(dp(6f).roundToInt(), dp(6f).roundToInt()).apply {
                marginEnd = dp(5f).roundToInt()
            }
        )

        val title = TextView(appContext).apply {
            text = "${info.name.ifBlank { "VD" }} #${info.displayId}"
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(
            title,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val closeBtn = TextView(appContext).apply {
            text = "×"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setOnClickListener { dismiss(detachSurface = true) }
        }
        header.addView(
            closeBtn,
            LinearLayout.LayoutParams(dp(24f).roundToInt(), dp(22f).roundToInt())
        )
        card.addView(
            header,
            LinearLayout.LayoutParams(previewW, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        // Rounded live SurfaceView preview container
        val previewFrame = FrameLayout(appContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f)
                setColor(Color.BLACK)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(12f))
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
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Subtle "点击接管" pill at bottom of preview
        val takeoverBadge = TextView(appContext).apply {
            text = "点击接管"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(dp(8f).roundToInt(), dp(3f).roundToInt(), dp(8f).roundToInt(), dp(3f).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#BF0F172A"))
            }
        }
        previewFrame.addView(
            takeoverBadge,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(6f).roundToInt()
            }
        )

        card.addView(previewFrame, LinearLayout.LayoutParams(previewW, previewH))

        val dm = appContext.resources.displayMetrics
        val cardOuterW = previewW + borderPad * 2
        val initialX = (dm.widthPixels - cardOuterW - dp(14f).roundToInt()).coerceAtLeast(0)
        val initialY = resolveStatusBarHeightPx() + dp(72f).roundToInt()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Drag + tap-to-takeover touch handler
        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        val dragAndTapListener = View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    mainHandler.removeCallbacks(idleHideRunnable)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging && attached && pipContainer != null) {
                        lp.x = (startX + dx).coerceIn(0, (dm.widthPixels - cardOuterW).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(0, (dm.heightPixels - previewH - dp(40f).roundToInt()).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(card, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        openFullscreenAndTakeover(info.displayId)
                    } else {
                        mainHandler.postDelayed(idleHideRunnable, PIP_IDLE_HIDE_MS)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.postDelayed(idleHideRunnable, PIP_IDLE_HIDE_MS)
                    true
                }

                else -> false
            }
        }

        previewFrame.setOnTouchListener(dragAndTapListener)
        title.setOnTouchListener(dragAndTapListener)

        runCatching {
            wm.addView(card, lp)
            pipContainer = card
            pipParams = lp
            currentInfo = info
            attached = true
            mainHandler.postDelayed(idleHideRunnable, PIP_IDLE_HIDE_MS)
        }
    }

    private fun openFullscreenAndTakeover(displayId: Int) {
        dismiss(detachSurface = true)
        shizukuManager.setHumanTakeover(true)
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            putExtra(MainActivity.EXTRA_OPEN_TAB, 1)
            putExtra(MainActivity.EXTRA_VIRTUAL_DISPLAY_ID, displayId)
            putExtra(MainActivity.EXTRA_AUTO_TAKEOVER, true)
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun resolveStatusBarHeightPx(): Int {
        val resId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) {
            appContext.resources.getDimensionPixelSize(resId)
        } else {
            dp(28f).roundToInt()
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, appContext.resources.displayMetrics)

    companion object {
        private const val PIP_IDLE_HIDE_MS = 25_000L
    }
}
