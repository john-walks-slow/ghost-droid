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
 *
 * Behaviors:
 * - Visible whenever `virtualDisplayPipEnabled == true`, a virtual display is active,
 *   and the user is NOT currently viewing it fullscreen in DisplayScreen (re-appears
 *   automatically when returning to Home / another app).
 * - Tapping the "接管" badge opens DisplayScreen WITH Human Takeover enabled;
 *   tapping the title or preview surface opens DisplayScreen WITHOUT taking over.
 * - Dragging near the left/right edge (or tapping the minimize button) docks a compact
 *   edge pill that expands back on tap.
 * - Dragging onto the bottom trash zone closes the PiP AND turns off the setting toggle.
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
    private var trashView: TextView? = null
    private var trashParams: WindowManager.LayoutParams? = null
    private var trashAttached = false

    private var currentInfo: VirtualDisplayInfo? = null
    private var attached = false
    private var minimized = false
    private var dockedOnLeft = false
    private var lastExpandedY: Int = -1
    private var lastExpandedX: Int = -1

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(appContext)

    fun setFullscreenPreviewDisplayId(displayId: Int?) {
        val prevFullscreen = fullscreenPreviewDisplayId
        fullscreenPreviewDisplayId = displayId
        if (displayId != null) {
            lastActiveDisplayId = displayId
            mainHandler.post {
                if (attached && currentInfo?.displayId == displayId) {
                    removePipViewOnly()
                    removeTrashView()
                } else if (attached) {
                    dismiss(detachSurface = true)
                }
            }
        } else if (prevFullscreen != null) {
            // Leaving DisplayScreen (e.g. pressing Home or switching tabs) -> re-show PiP if still active!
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
            removeTrashView()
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
        val view = pipContainer
        if (attached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        attached = false
        pipContainer = null
        pipParams = null
        currentInfo = null
    }

    private fun ensureTrashView(): TextView? {
        val wm = windowManager ?: return null
        if (trashAttached && trashView != null) return trashView

        val tv = TextView(appContext).apply {
            text = "×  拖到此处关闭浮窗"
            setTextColor(Color.parseColor("#FEE2E2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(18f).roundToInt(), dp(10f).roundToInt(), dp(18f).roundToInt(), dp(10f).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#CC991B1B"))
                setStroke(dp(1.2f).roundToInt().coerceAtLeast(1), Color.parseColor("#FFFCA5A5"))
            }
            elevation = dp(12f)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(48f).roundToInt()
        }
        runCatching {
            wm.addView(tv, lp)
            trashView = tv
            trashParams = lp
            trashAttached = true
        }
        return trashView
    }

    private fun highlightTrashView(active: Boolean) {
        val tv = trashView ?: return
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999f)
            if (active) {
                setColor(Color.parseColor("#E6DC2626"))
                setStroke(dp(2f).roundToInt().coerceAtLeast(2), Color.WHITE)
            } else {
                setColor(Color.parseColor("#CC991B1B"))
                setStroke(dp(1.2f).roundToInt().coerceAtLeast(1), Color.parseColor("#FFFCA5A5"))
            }
        }
        tv.text = if (active) "松手关闭浮窗并关开关" else "×  拖到此处关闭浮窗"
        tv.animate().scaleX(if (active) 1.08f else 1f).scaleY(if (active) 1.08f else 1f).setDuration(120).start()
    }

    private fun removeTrashView() {
        val tv = trashView
        if (trashAttached && tv != null) {
            runCatching { windowManager?.removeViewImmediate(tv) }
        }
        trashAttached = false
        trashView = null
        trashParams = null
    }

    private fun isOverTrashZone(rawY: Float): Boolean {
        val dm = appContext.resources.displayMetrics
        return rawY >= dm.heightPixels - dp(128f)
    }

    private fun showForDisplay(info: VirtualDisplayInfo) {
        val wm = windowManager ?: return
        if (!hasOverlayPermission()) return
        if (!configStore.config.value.virtualDisplayPipEnabled) return
        if (fullscreenPreviewDisplayId == info.displayId) return

        // Switch cleanly if display changed or already attached
        if (attached && currentInfo?.displayId != info.displayId) {
            val prevId = currentInfo?.displayId
            removePipViewOnly()
            if (prevId != null && fullscreenPreviewDisplayId != prevId) {
                shizukuManager.detachPreviewSurface(prevId)
            }
        }
        if (attached && currentInfo?.displayId == info.displayId) return

        if (minimized) {
            showMinimizedTab(wm, info)
        } else {
            showExpandedCard(wm, info)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showMinimizedTab(wm: WindowManager, info: VirtualDisplayInfo) {
        val dm = appContext.resources.displayMetrics
        val tabW = dp(38f).roundToInt()
        val tabH = dp(64f).roundToInt()

        val tab = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = dp(14f)
                cornerRadii = if (dockedOnLeft) {
                    floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                } else {
                    floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                }
                setColor(Color.parseColor("#E6141923"))
                setStroke(dp(1.2f).roundToInt().coerceAtLeast(1), Color.parseColor("#9938BDF8"))
            }
            elevation = dp(10f)
        }

        val dot = View(appContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#38BDF8"))
            }
        }
        tab.addView(dot, LinearLayout.LayoutParams(dp(8f).roundToInt(), dp(8f).roundToInt()).apply {
            bottomMargin = dp(4f).roundToInt()
        })

        val label = TextView(appContext).apply {
            text = "#${info.displayId}"
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            gravity = Gravity.CENTER
        }
        tab.addView(label)

        val defaultY = resolveStatusBarHeightPx() + dp(120f).roundToInt()
        val lp = WindowManager.LayoutParams(
            tabW,
            tabH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (dockedOnLeft) 0 else (dm.widthPixels - tabW).coerceAtLeast(0)
            y = (if (lastExpandedY > 0) lastExpandedY else defaultY)
                .coerceIn(resolveStatusBarHeightPx(), (dm.heightPixels - tabH - dp(40f).roundToInt()).coerceAtLeast(0))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var dragging = false
        var overTrash = false

        tab.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startY = lp.y
                    dragging = false
                    overTrash = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        ensureTrashView()
                    }
                    if (dragging) {
                        lp.y = (startY + dy).coerceIn(
                            resolveStatusBarHeightPx(),
                            (dm.heightPixels - tabH - dp(40f).roundToInt()).coerceAtLeast(0)
                        )
                        lastExpandedY = lp.y
                        dockedOnLeft = event.rawX < dm.widthPixels / 2f
                        lp.x = if (dockedOnLeft) 0 else (dm.widthPixels - tabW).coerceAtLeast(0)
                        runCatching { wm.updateViewLayout(tab, lp) }
                        val nowOver = isOverTrashZone(event.rawY)
                        if (nowOver != overTrash) {
                            overTrash = nowOver
                            highlightTrashView(nowOver)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    removeTrashView()
                    if (overTrash) {
                        closeAndDisableSetting()
                    } else if (!dragging) {
                        // Tap edge pill -> expand back to live PiP preview
                        minimized = false
                        removePipViewOnly()
                        showExpandedCard(wm, info)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    removeTrashView()
                    true
                }

                else -> false
            }
        }

        runCatching {
            wm.addView(tab, lp)
            pipContainer = tab
            pipParams = lp
            currentInfo = info
            attached = true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showExpandedCard(wm: WindowManager, info: VirtualDisplayInfo) {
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

        val borderPad = dp(4f).roundToInt()
        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16f)
                setColor(Color.parseColor("#EC141923"))
                setStroke(dp(1.2f).roundToInt().coerceAtLeast(1), Color.parseColor("#887DD3FC"))
            }
            elevation = dp(10f)
            setPadding(borderPad, dp(4f).roundToInt(), borderPad, borderPad)
        }

        // Compact header bar: cyan live dot + display title (opens without takeover) + minimize button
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

        val minimizeBtn = TextView(appContext).apply {
            text = "—"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setOnClickListener {
                dockToEdge(wm, info, toLeft = dockedOnLeft)
            }
        }
        header.addView(
            minimizeBtn,
            LinearLayout.LayoutParams(dp(26f).roundToInt(), dp(22f).roundToInt())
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

        // Dedicated "接管" pill at bottom of preview -> ONLY this opens WITH takeover!
        val takeoverBadge = TextView(appContext).apply {
            text = "接管"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(12f).roundToInt(), dp(3.5f).roundToInt(), dp(12f).roundToInt(), dp(3.5f).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#E6BAE6FD"))
            }
            setOnClickListener {
                openFullscreen(info.displayId, autoTakeover = true)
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
        val defaultX = (dm.widthPixels - cardOuterW - dp(14f).roundToInt()).coerceAtLeast(0)
        val defaultY = resolveStatusBarHeightPx() + dp(72f).roundToInt()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (if (lastExpandedX >= 0) lastExpandedX else defaultX)
                .coerceIn(0, (dm.widthPixels - cardOuterW).coerceAtLeast(0))
            y = (if (lastExpandedY >= 0) lastExpandedY else defaultY)
                .coerceIn(resolveStatusBarHeightPx(), (dm.heightPixels - previewH - dp(40f).roundToInt()).coerceAtLeast(0))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Drag + edge-minimize + trash-to-close + tap-to-view (NO takeover)
        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        val edgeSnapThresholdPx = dp(22f)
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var overTrash = false

        val dragAndViewListener = View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    overTrash = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        ensureTrashView()
                    }
                    if (dragging && attached && pipContainer != null) {
                        lp.x = (startX + dx).coerceIn(
                            -(cardOuterW / 3),
                            (dm.widthPixels - cardOuterW + cardOuterW / 3).coerceAtLeast(0)
                        )
                        lp.y = (startY + dy).coerceIn(
                            resolveStatusBarHeightPx(),
                            (dm.heightPixels - previewH - dp(40f).roundToInt()).coerceAtLeast(0)
                        )
                        lastExpandedY = lp.y
                        runCatching { wm.updateViewLayout(card, lp) }
                        val nowOver = isOverTrashZone(event.rawY)
                        if (nowOver != overTrash) {
                            overTrash = nowOver
                            highlightTrashView(nowOver)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    removeTrashView()
                    if (overTrash) {
                        closeAndDisableSetting()
                    } else if (!dragging) {
                        // Tapping preview or title opens DisplayScreen WITHOUT taking over
                        openFullscreen(info.displayId, autoTakeover = false)
                    } else {
                        val nearLeft = lp.x < -edgeSnapThresholdPx || event.rawX < edgeSnapThresholdPx
                        val nearRight = lp.x > dm.widthPixels - cardOuterW + edgeSnapThresholdPx ||
                            event.rawX > dm.widthPixels - edgeSnapThresholdPx
                        if (nearLeft) {
                            dockToEdge(wm, info, toLeft = true)
                        } else if (nearRight) {
                            dockToEdge(wm, info, toLeft = false)
                        } else {
                            // Snap safely inside screen bounds
                            lp.x = lp.x.coerceIn(0, (dm.widthPixels - cardOuterW).coerceAtLeast(0))
                            lastExpandedX = lp.x
                            dockedOnLeft = (lp.x + cardOuterW / 2) < dm.widthPixels / 2
                            runCatching { wm.updateViewLayout(card, lp) }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    removeTrashView()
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
        }
    }

    private fun dockToEdge(wm: WindowManager, info: VirtualDisplayInfo, toLeft: Boolean) {
        dockedOnLeft = toLeft
        minimized = true
        val prevId = currentInfo?.displayId
        removePipViewOnly()
        if (prevId != null && fullscreenPreviewDisplayId != prevId) {
            shizukuManager.detachPreviewSurface(prevId)
        }
        showMinimizedTab(wm, info)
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
        return if (resId > 0) {
            appContext.resources.getDimensionPixelSize(resId)
        } else {
            dp(28f).roundToInt()
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, appContext.resources.displayMetrics)
}
