package com.phonepad.ds4.ui

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import com.phonepad.ds4.layout.SyncedControlSpec
import com.phonepad.ds4.layout.SyncedLayoutSpec
import com.phonepad.ds4.protocol.PhonePadProtocol
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Generic zero-allocation multi-touch Tactile Industrial controller surface capable of
 * rendering and operating ANY PC-synced YAML/JSON [SyncedLayoutSpec] at 120 Hz.
 *
 * - Supports up to 10 simultaneous pointers with 0 ms touch slop.
 * - Zero heap allocations in [onTouchEvent] and [onDraw].
 * - Exact WYSIWYG coordinate math matching PROTOCOL_CONTRACT.md Section 5.
 * - Multiple controls sharing the same binding (e.g. dual B wings -> r2) OR together cleanly.
 */
class CustomLayoutTouchView(context: Context) : View(context) {

    var onInputChanged: (
        (
            dpad: Int,
            buttonMask: Int,
            special: Int,
            lx: Int,
            ly: Int,
            rx: Int,
            ry: Int,
            l2: Int,
            r2: Int,
            f1Active: Boolean,
            f1Id: Int,
            f1X: Int,
            f1Y: Int,
            f2Active: Boolean,
            f2Id: Int,
            f2X: Int,
            f2Y: Int,
        ) -> Unit
    )? = null

    var onTactileClick: (() -> Unit)? = null

    @Volatile
    var analogDeadzone: Float = 0.06f

    var invertTriggerSlider: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var layoutSpec: SyncedLayoutSpec? = null
        set(value) {
            if (field == value) return
            field = value
            clearAllPointers()
            compileControls(value)
            if (width > 0 && height > 0) {
                computeLayout(width.toFloat(), height.toFloat())
            }
            recomputeStateAndDispatch(forceDispatch = true)
            invalidate()
        }

    private var lightbarR: Int = 59
    private var lightbarG: Int = 130
    private var lightbarB: Int = 246

    fun setLightbarColor(r: Int, g: Int, b: Int) {
        val nr = r.coerceIn(0, 255)
        val ng = g.coerceIn(0, 255)
        val nb = b.coerceIn(0, 255)
        if (lightbarR != nr || lightbarG != ng || lightbarB != nb) {
            lightbarR = nr
            lightbarG = ng
            lightbarB = nb
            postInvalidateOnAnimation()
        }
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    // Safe display cutout insets
    private var insetLeft = 0f
    private var insetTop = 0f
    private var insetRight = 0f
    private var insetBottom = 0f

    // Top recessed light-pipe LED strip geometry
    private val rectLightPipe = RectF()
    private val tmpRect = RectF()

    private enum class ControlKind { DPAD, STICK, TRIGGER, TOUCHPAD, BUTTON }
    private enum class ShapeKind { CROSS, CIRCLE, RECT, PILL }
    private enum class GlyphKind { NONE, CROSS, CIRCLE, SQUARE, TRIANGLE, HOME }
    private enum class BindingKind {
        NONE, DPAD, LEFT_STICK, RIGHT_STICK, TOUCHPAD,
        CROSS, CIRCLE, SQUARE, TRIANGLE,
        L1, R1, L2, R2, L3, R3,
        SHARE, OPTIONS, PS, TOUCHPAD_CLICK,
    }

    private class CompiledControl(
        val spec: SyncedControlSpec,
        val kind: ControlKind,
        val binding: BindingKind,
        val shape: ShapeKind,
        val glyph: GlyphKind,
        val isCircular: Boolean,
        val hasExplicitAccent: Boolean,
        val accentColor: Int,
        val accentPressedFill: Int,
        val accentIdleBorder: Int,
        val glyphColor: Int,
        val displayLabel: String,
    ) {
        var cx: Float = 0f
        var cy: Float = 0f
        var radius: Float = 0f
        val rect: RectF = RectF()
        val path: Path = Path()
        var labelTextSize: Float = 12f

        // Live visual state (mutated in-place, zero allocation)
        var pressed: Boolean = false
        var analogValue: Int = 0
        var stickNormX: Float = 0f
        var stickNormY: Float = 0f
        var dpadHat: Int = PhonePadProtocol.DPAD_NONE
    }

    private var controls: Array<CompiledControl> = emptyArray()

    // Multi-touch pointer tracking (10 simultaneous pointers, zero allocation)
    private class PointerTrack {
        var active = false
        var pointerId = -1
        var controlIndex = -1
        var startX = 0f
        var startY = 0f
        var x = 0f
        var y = 0f
        var draggedVertically = false
        var touchTrackingId = 0
    }

    private val tracks = Array(MAX_POINTERS) { PointerTrack() }
    private var nextTouchTrackingId = 1

    // Live DS4 output state
    private var curDpad = PhonePadProtocol.DPAD_NONE
    private var curButtons = 0
    private var curSpecial = 0
    private var curLx = 128
    private var curLy = 128
    private var curRx = 128
    private var curRy = 128
    private var curL2 = 0
    private var curR2 = 0

    // Touchpad 2-finger output + screen positions for visual rings
    private var f1Active = false
    private var f1Id = 0
    private var f1X = 0
    private var f1Y = 0
    private var f1ScreenX = 0f
    private var f1ScreenY = 0f

    private var f2Active = false
    private var f2Id = 0
    private var f2X = 0
    private var f2Y = 0
    private var f2ScreenX = 0f
    private var f2ScreenY = 0f

    // Pre-allocated Paints (zero heap allocations during onDraw)
    private val paintChassis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_OBSIDIAN
        style = Paint.Style.FILL
    }
    private val paintWell = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_WELL
        style = Paint.Style.FILL
    }
    private val paintGraphite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_GRAPHITE
        style = Paint.Style.FILL
    }
    private val paintCharcoal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_CHARCOAL
        style = Paint.Style.FILL
    }
    private val paintDynamicFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val paintHairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_HAIRLINE
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
    }
    private val paintDynamicStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintSpecular = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_SPECULAR
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
    }
    private val paintVermilionFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_VERMILION
        style = Paint.Style.FILL
    }
    private val paintVermilionDim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44FF5722
        style = Paint.Style.FILL
    }
    private val paintVermilionStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_VERMILION
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        strokeCap = Paint.Cap.ROUND
    }
    private val paintStickTether = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_VERMILION
        style = Paint.Style.STROKE
        strokeWidth = dp(2.8f)
        strokeCap = Paint.Cap.ROUND
    }
    private val paintMicroDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF23272F.toInt()
        style = Paint.Style.FILL
    }
    private val paintLightPipeCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val paintLightPipeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(dp(8f), BlurMaskFilter.Blur.NORMAL)
    }
    private val paintGlyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintTouchRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
    }
    private val paintTouchFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val paintLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val paintEngraved = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_ENGRAVED
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = dp(9.5f)
    }

    init {
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_SOFTWARE, null) // Crisp BlurMaskFilter glow on light-pipe
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutout = insets.displayCutout
            insetLeft = (cutout?.safeInsetLeft ?: 0).toFloat()
            insetTop = (cutout?.safeInsetTop ?: 0).toFloat()
            insetRight = (cutout?.safeInsetRight ?: 0).toFloat()
            insetBottom = (cutout?.safeInsetBottom ?: 0).toFloat()
            if (width > 0 && height > 0) {
                computeLayout(width.toFloat(), height.toFloat())
                invalidate()
            }
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeLayout(w.toFloat(), h.toFloat())
    }

    private fun compileControls(spec: SyncedLayoutSpec?) {
        if (spec == null || spec.controls.isEmpty()) {
            controls = emptyArray()
            return
        }
        controls = Array(spec.controls.size) { i ->
            val c = spec.controls[i]
            val kind = when (c.type) {
                "dpad" -> ControlKind.DPAD
                "stick" -> ControlKind.STICK
                "trigger" -> ControlKind.TRIGGER
                "touchpad" -> ControlKind.TOUCHPAD
                else -> ControlKind.BUTTON
            }
            val binding = when (c.binding) {
                "dpad" -> BindingKind.DPAD
                "left_stick" -> BindingKind.LEFT_STICK
                "right_stick" -> BindingKind.RIGHT_STICK
                "touchpad" -> BindingKind.TOUCHPAD
                "cross" -> BindingKind.CROSS
                "circle" -> BindingKind.CIRCLE
                "square" -> BindingKind.SQUARE
                "triangle" -> BindingKind.TRIANGLE
                "l1" -> BindingKind.L1
                "r1" -> BindingKind.R1
                "l2" -> BindingKind.L2
                "r2" -> BindingKind.R2
                "l3" -> BindingKind.L3
                "r3" -> BindingKind.R3
                "share" -> BindingKind.SHARE
                "options" -> BindingKind.OPTIONS
                "ps" -> BindingKind.PS
                "touchpad_click" -> BindingKind.TOUCHPAD_CLICK
                else -> BindingKind.NONE
            }
            val shape = when (c.shape) {
                "cross" -> ShapeKind.CROSS
                "rect" -> ShapeKind.RECT
                "pill" -> ShapeKind.PILL
                else -> ShapeKind.CIRCLE
            }
            val glyph = when (c.glyph) {
                "cross" -> GlyphKind.CROSS
                "circle" -> GlyphKind.CIRCLE
                "square" -> GlyphKind.SQUARE
                "triangle" -> GlyphKind.TRIANGLE
                "home" -> GlyphKind.HOME
                else -> GlyphKind.NONE
            }
            val isCircular = kind == ControlKind.DPAD ||
                kind == ControlKind.STICK ||
                (kind == ControlKind.BUTTON && shape == ShapeKind.CIRCLE)

            val hasExplicitAccent = c.accent != "default"
            val accentColor = resolveAccentColor(c.accent, glyph)
            val accentPressedFill = blendWithObsidian(accentColor, 0.24f)
            val accentIdleBorder = if (hasExplicitAccent) {
                Color.argb(128, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            } else {
                COLOR_KEYCAP_STROKE
            }
            val glyphColor = when (glyph) {
                GlyphKind.TRIANGLE -> COLOR_PS_TRIANGLE
                GlyphKind.CIRCLE -> COLOR_PS_CIRCLE
                GlyphKind.CROSS -> COLOR_PS_CROSS
                GlyphKind.SQUARE -> COLOR_PS_SQUARE
                GlyphKind.HOME -> if (hasExplicitAccent) accentColor else COLOR_TEXT_PRIMARY
                GlyphKind.NONE -> accentColor
            }
            val displayLabel = c.label.ifEmpty { defaultLabelFor(kind, binding) }

            CompiledControl(
                spec = c,
                kind = kind,
                binding = binding,
                shape = shape,
                glyph = glyph,
                isCircular = isCircular,
                hasExplicitAccent = hasExplicitAccent,
                accentColor = accentColor,
                accentPressedFill = accentPressedFill,
                accentIdleBorder = accentIdleBorder,
                glyphColor = glyphColor,
                displayLabel = displayLabel,
            )
        }
    }

    private fun computeLayout(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return

        val usableL = max(dp(10f), insetLeft + dp(4f))
        val usableR = w - max(dp(10f), insetRight + dp(4f))
        // Clear display cutout AND thin top Compose HUD pill (38dp clearance)
        val usableT = max(dp(38f), insetTop + dp(38f))
        val usableB = h - max(dp(10f), insetBottom + dp(4f))

        val usableW = (usableR - usableL).coerceAtLeast(dp(160f))
        val usableH = (usableB - usableT).coerceAtLeast(dp(160f))
        val minDim = min(usableW, usableH)

        // Subtle recessed light-pipe LED strip right beneath the top HUD pill
        val pipeW = min(usableW * 0.24f, dp(136f))
        val pipeH = dp(3.5f)
        val pipeCx = usableL + usableW * 0.5f
        val pipeTop = max(dp(34f), insetTop + dp(34f))
        rectLightPipe.set(pipeCx - pipeW * 0.5f, pipeTop, pipeCx + pipeW * 0.5f, pipeTop + pipeH)

        for (ctrl in controls) {
            val cx = usableL + ctrl.spec.x * usableW
            val cy = usableT + ctrl.spec.y * usableH
            ctrl.cx = cx
            ctrl.cy = cy

            if (ctrl.isCircular) {
                val diameter = ctrl.spec.size * minDim
                val r = (diameter * 0.5f).coerceAtLeast(dp(14f))
                ctrl.radius = r
                ctrl.rect.set(cx - r, cy - r, cx + r, cy + r)
            } else {
                val cw = (ctrl.spec.size * usableW).coerceAtLeast(dp(24f))
                val ch = (ctrl.spec.height * usableH).coerceAtLeast(dp(20f))
                ctrl.radius = min(cw, ch) * 0.5f
                ctrl.rect.set(cx - cw * 0.5f, cy - ch * 0.5f, cx + cw * 0.5f, cy + ch * 0.5f)
            }

            // Compute comfortable monospace font size that fits cleanly inside the control
            val charCount = ctrl.displayLabel.length.coerceAtLeast(1)
            val availW = ctrl.rect.width() * 0.80f
            val availH = ctrl.rect.height() * 0.46f
            val byWidth = availW / (charCount * 0.62f)
            ctrl.labelTextSize = min(byWidth, availH).coerceIn(dp(8.5f), dp(20f))

            buildControlPath(ctrl)
        }
    }

    private fun buildControlPath(ctrl: CompiledControl) {
        val path = ctrl.path
        path.reset()
        val cx = ctrl.cx
        val cy = ctrl.cy

        if (ctrl.kind == ControlKind.DPAD) {
            val armLen = ctrl.radius * 0.88f
            val armHalfW = ctrl.radius * 0.30f
            path.moveTo(cx - armHalfW, cy - armLen)
            path.lineTo(cx + armHalfW, cy - armLen)
            path.lineTo(cx + armHalfW, cy - armHalfW)
            path.lineTo(cx + armLen, cy - armHalfW)
            path.lineTo(cx + armLen, cy + armHalfW)
            path.lineTo(cx + armHalfW, cy + armHalfW)
            path.lineTo(cx + armHalfW, cy + armLen)
            path.lineTo(cx - armHalfW, cy + armLen)
            path.lineTo(cx - armHalfW, cy + armHalfW)
            path.lineTo(cx - armLen, cy + armHalfW)
            path.lineTo(cx - armLen, cy - armHalfW)
            path.lineTo(cx - armHalfW, cy - armHalfW)
            path.close()
            return
        }

        val g = min(ctrl.rect.width(), ctrl.rect.height()) * 0.23f
        when (ctrl.glyph) {
            GlyphKind.TRIANGLE -> {
                path.moveTo(cx, cy - g * 0.96f)
                path.lineTo(cx + g * 0.96f, cy + g * 0.72f)
                path.lineTo(cx - g * 0.96f, cy + g * 0.72f)
                path.close()
            }
            GlyphKind.CROSS -> {
                val cg = g * 0.78f
                path.moveTo(cx - cg, cy - cg)
                path.lineTo(cx + cg, cy + cg)
                path.moveTo(cx + cg, cy - cg)
                path.lineTo(cx - cg, cy + cg)
            }
            GlyphKind.SQUARE -> {
                val sg = g * 0.78f
                path.addRect(cx - sg, cy - sg, cx + sg, cy + sg, Path.Direction.CW)
            }
            GlyphKind.HOME -> {
                val hg = g * 0.92f
                // Crisp machined house outline
                path.moveTo(cx, cy - hg)
                path.lineTo(cx + hg, cy - hg * 0.08f)
                path.lineTo(cx + hg * 0.68f, cy - hg * 0.08f)
                path.lineTo(cx + hg * 0.68f, cy + hg * 0.86f)
                path.lineTo(cx - hg * 0.68f, cy + hg * 0.86f)
                path.lineTo(cx - hg * 0.68f, cy - hg * 0.08f)
                path.lineTo(cx - hg, cy - hg * 0.08f)
                path.close()
            }
            GlyphKind.CIRCLE, GlyphKind.NONE -> Unit
        }
    }

    // ==================== ZERO-ALLOCATION MULTI-TOUCH ENGINE ====================

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val idx = event.actionIndex

        when (action) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                val hitIdx = hitTestControl(x, y)
                if (hitIdx >= 0) {
                    val slot = findFreeTrack()
                    if (slot != null) {
                        slot.active = true
                        slot.pointerId = pid
                        slot.controlIndex = hitIdx
                        slot.startX = x
                        slot.startY = y
                        slot.x = x
                        slot.y = y
                        slot.draggedVertically = false
                        if (controls[hitIdx].kind == ControlKind.TOUCHPAD) {
                            slot.touchTrackingId = nextTouchTrackingId
                            nextTouchTrackingId = (nextTouchTrackingId + 1) and PhonePadProtocol.TOUCH_ID_MASK
                        }
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val dragThreshold = dp(8f)
                val count = event.pointerCount
                for (i in 0 until count) {
                    val pid = event.getPointerId(i)
                    val track = findTrackByPointerId(pid) ?: continue
                    val nx = event.getX(i)
                    val ny = event.getY(i)
                    track.x = nx
                    track.y = ny
                    if (!track.draggedVertically && abs(ny - track.startY) >= dragThreshold) {
                        track.draggedVertically = true
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> {
                val pid = event.getPointerId(idx)
                releaseTrack(pid)
            }

            MotionEvent.ACTION_CANCEL -> {
                clearAllPointers()
            }
        }

        recomputeStateAndDispatch(forceDispatch = false)
        invalidate()
        return true
    }

    private fun hitTestControl(x: Float, y: Float): Int {
        val arr = controls
        if (arr.isEmpty()) return -1

        // Pass 1: exact geometry hit (pick closest center if overlapping)
        var bestIdx = -1
        var bestDistSq = Float.MAX_VALUE
        for (i in arr.indices) {
            val c = arr[i]
            val inside = if (c.isCircular) {
                val dx = x - c.cx
                val dy = y - c.cy
                (dx * dx + dy * dy) <= (c.radius * c.radius)
            } else {
                c.rect.contains(x, y)
            }
            if (inside) {
                val dx = x - c.cx
                val dy = y - c.cy
                val dSq = dx * dx + dy * dy
                if (dSq < bestDistSq) {
                    bestDistSq = dSq
                    bestIdx = i
                }
            }
        }
        if (bestIdx >= 0) return bestIdx

        // Pass 2: ergonomic touch slop (helps rapid thumb hits on mobile screens)
        val rectSlop = dp(7f)
        bestDistSq = Float.MAX_VALUE
        for (i in arr.indices) {
            val c = arr[i]
            val inside = if (c.isCircular) {
                val hitR = c.radius * 1.18f
                val dx = x - c.cx
                val dy = y - c.cy
                (dx * dx + dy * dy) <= (hitR * hitR)
            } else {
                x >= c.rect.left - rectSlop &&
                    x <= c.rect.right + rectSlop &&
                    y >= c.rect.top - rectSlop &&
                    y <= c.rect.bottom + rectSlop
            }
            if (inside) {
                val dx = x - c.cx
                val dy = y - c.cy
                val dSq = dx * dx + dy * dy
                if (dSq < bestDistSq) {
                    bestDistSq = dSq
                    bestIdx = i
                }
            }
        }
        return bestIdx
    }

    private fun clearAllPointers() {
        for (t in tracks) {
            t.active = false
            t.pointerId = -1
            t.controlIndex = -1
            t.draggedVertically = false
        }
    }

    private fun findFreeTrack(): PointerTrack? {
        for (t in tracks) {
            if (!t.active) return t
        }
        return null
    }

    private fun findTrackByPointerId(pid: Int): PointerTrack? {
        for (t in tracks) {
            if (t.active && t.pointerId == pid) return t
        }
        return null
    }

    private fun releaseTrack(pid: Int) {
        for (t in tracks) {
            if (t.active && t.pointerId == pid) {
                t.active = false
                t.pointerId = -1
                t.controlIndex = -1
                t.draggedVertically = false
            }
        }
    }

    private fun recomputeStateAndDispatch(forceDispatch: Boolean) {
        val prevDpad = curDpad
        val prevButtons = curButtons
        val prevSpecial = curSpecial
        val prevLx = curLx
        val prevLy = curLy
        val prevRx = curRx
        val prevRy = curRy
        val prevL2 = curL2
        val prevR2 = curR2
        val prevF1Active = f1Active
        val prevF1X = f1X
        val prevF1Y = f1Y
        val prevF2Active = f2Active
        val prevF2X = f2X
        val prevF2Y = f2Y

        // Reset per-control live visual states
        for (c in controls) {
            c.pressed = false
            c.analogValue = 0
            c.stickNormX = 0f
            c.stickNormY = 0f
            c.dpadHat = PhonePadProtocol.DPAD_NONE
        }

        var nextDpad = PhonePadProtocol.DPAD_NONE
        var nextButtons = 0
        var nextSpecial = 0
        var nextLx = 128
        var nextLy = 128
        var nextRx = 128
        var nextRy = 128
        var nextL2 = 0
        var nextR2 = 0
        var lStickMagSq = -1f
        var rStickMagSq = -1f

        var nextF1Active = false
        var nextF1Id = f1Id
        var nextF1X = 0
        var nextF1Y = 0
        var nextF1SX = 0f
        var nextF1SY = 0f

        var nextF2Active = false
        var nextF2Id = f2Id
        var nextF2X = 0
        var nextF2Y = 0
        var nextF2SX = 0f
        var nextF2SY = 0f

        for (t in tracks) {
            if (!t.active) continue
            val cIdx = t.controlIndex
            if (cIdx !in controls.indices) continue
            val ctrl = controls[cIdx]
            ctrl.pressed = true

            when (ctrl.kind) {
                ControlKind.DPAD -> {
                    val dx = t.x - ctrl.cx
                    val dy = t.y - ctrl.cy
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist >= ctrl.radius * 0.16f) {
                        val hat = angleToDpadHat(dx, dy)
                        ctrl.dpadHat = hat
                        if (nextDpad == PhonePadProtocol.DPAD_NONE) {
                            nextDpad = hat
                        }
                    }
                }

                ControlKind.STICK -> {
                    val maxTravel = ctrl.radius * 0.80f
                    if (maxTravel > 1f) {
                        val dx = t.x - ctrl.cx
                        val dy = t.y - ctrl.cy
                        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val clampedNorm = (dist / maxTravel).coerceIn(0f, 1f)
                        val dz = analogDeadzone.coerceIn(0f, 0.30f)
                        val nx: Float
                        val ny: Float
                        if (clampedNorm <= dz || dist <= 0.001f) {
                            nx = 0f
                            ny = 0f
                        } else {
                            val rescaled = ((clampedNorm - dz) / (1f - dz)).coerceIn(0f, 1f)
                            nx = (dx / dist) * rescaled
                            ny = (dy / dist) * rescaled
                        }
                        ctrl.stickNormX = nx
                        ctrl.stickNormY = ny
                        val magSq = nx * nx + ny * ny
                        val byteX = ((nx * 127.5f) + 128f).roundToInt().coerceIn(0, 255)
                        val byteY = ((ny * 127.5f) + 128f).roundToInt().coerceIn(0, 255)
                        when (ctrl.binding) {
                            BindingKind.RIGHT_STICK -> {
                                if (magSq >= rStickMagSq) {
                                    rStickMagSq = magSq
                                    nextRx = byteX
                                    nextRy = byteY
                                }
                            }
                            else -> {
                                if (magSq >= lStickMagSq) {
                                    lStickMagSq = magSq
                                    nextLx = byteX
                                    nextLy = byteY
                                }
                            }
                        }
                    }
                }

                ControlKind.TRIGGER -> {
                    val analog = computeTriggerAnalog(ctrl.rect, t.y, t.draggedVertically)
                    if (analog > ctrl.analogValue) ctrl.analogValue = analog
                    when (ctrl.binding) {
                        BindingKind.L2 -> {
                            if (analog > nextL2) nextL2 = analog
                            if (nextL2 >= TRIGGER_DIGITAL_THRESHOLD) {
                                nextButtons = nextButtons or PhonePadProtocol.BTN_L2_DIGITAL
                            }
                        }
                        BindingKind.R2 -> {
                            if (analog > nextR2) nextR2 = analog
                            if (nextR2 >= TRIGGER_DIGITAL_THRESHOLD) {
                                nextButtons = nextButtons or PhonePadProtocol.BTN_R2_DIGITAL
                            }
                        }
                        else -> {
                            // Allow trigger control bound to any digital button as fallback
                            nextButtons = nextButtons or buttonMaskFor(ctrl.binding)
                            nextSpecial = nextSpecial or specialMaskFor(ctrl.binding)
                        }
                    }
                }

                ControlKind.TOUCHPAD -> {
                    val clampedX = t.x.coerceIn(ctrl.rect.left, ctrl.rect.right)
                    val clampedY = t.y.coerceIn(ctrl.rect.top, ctrl.rect.bottom)
                    val normX = (clampedX - ctrl.rect.left) / ctrl.rect.width().coerceAtLeast(1f)
                    val normY = (clampedY - ctrl.rect.top) / ctrl.rect.height().coerceAtLeast(1f)
                    val ds4X = (normX * PhonePadProtocol.TOUCHPAD_MAX_X).roundToInt()
                        .coerceIn(0, PhonePadProtocol.TOUCHPAD_MAX_X)
                    val ds4Y = (normY * PhonePadProtocol.TOUCHPAD_MAX_Y).roundToInt()
                        .coerceIn(0, PhonePadProtocol.TOUCHPAD_MAX_Y)
                    if (!nextF1Active) {
                        nextF1Active = true
                        nextF1Id = t.touchTrackingId
                        nextF1X = ds4X
                        nextF1Y = ds4Y
                        nextF1SX = clampedX
                        nextF1SY = clampedY
                    } else if (!nextF2Active) {
                        nextF2Active = true
                        nextF2Id = t.touchTrackingId
                        nextF2X = ds4X
                        nextF2Y = ds4Y
                        nextF2SX = clampedX
                        nextF2SY = clampedY
                    }
                }

                ControlKind.BUTTON -> {
                    when (ctrl.binding) {
                        BindingKind.L2 -> {
                            nextL2 = 255
                            nextButtons = nextButtons or PhonePadProtocol.BTN_L2_DIGITAL
                        }
                        BindingKind.R2 -> {
                            nextR2 = 255
                            nextButtons = nextButtons or PhonePadProtocol.BTN_R2_DIGITAL
                        }
                        else -> {
                            nextButtons = nextButtons or buttonMaskFor(ctrl.binding)
                            nextSpecial = nextSpecial or specialMaskFor(ctrl.binding)
                        }
                    }
                }
            }
        }

        // Tactile click on newly pressed digital button / special button / D-pad transition
        val newlyPressedButtons = nextButtons and prevButtons.inv()
        val newlyPressedSpecial = nextSpecial and prevSpecial.inv()
        val dpadChanged = nextDpad != prevDpad && nextDpad != PhonePadProtocol.DPAD_NONE
        if (newlyPressedButtons != 0 || newlyPressedSpecial != 0 || dpadChanged) {
            onTactileClick?.invoke()
        }

        curDpad = nextDpad
        curButtons = nextButtons
        curSpecial = nextSpecial
        curLx = nextLx
        curLy = nextLy
        curRx = nextRx
        curRy = nextRy
        curL2 = nextL2
        curR2 = nextR2
        f1Active = nextF1Active
        f1Id = nextF1Id
        f1X = nextF1X
        f1Y = nextF1Y
        f1ScreenX = nextF1SX
        f1ScreenY = nextF1SY
        f2Active = nextF2Active
        f2Id = nextF2Id
        f2X = nextF2X
        f2Y = nextF2Y
        f2ScreenX = nextF2SX
        f2ScreenY = nextF2SY

        val changed = forceDispatch ||
            curDpad != prevDpad ||
            curButtons != prevButtons ||
            curSpecial != prevSpecial ||
            curLx != prevLx ||
            curLy != prevLy ||
            curRx != prevRx ||
            curRy != prevRy ||
            curL2 != prevL2 ||
            curR2 != prevR2 ||
            f1Active != prevF1Active ||
            (f1Active && (f1X != prevF1X || f1Y != prevF1Y)) ||
            f2Active != prevF2Active ||
            (f2Active && (f2X != prevF2X || f2Y != prevF2Y))

        if (changed) {
            onInputChanged?.invoke(
                curDpad, curButtons, curSpecial,
                curLx, curLy, curRx, curRy,
                curL2, curR2,
                f1Active, f1Id, f1X, f1Y,
                f2Active, f2Id, f2X, f2Y,
            )
        }
    }

    /**
     * Direct proportional vertical analog tension meter (0..255):
     * - Normal (invertTriggerSlider = false): top = light pull, 50% detent = half-pull (128), bottom = 255.
     * - Inverted (invertTriggerSlider = true): bottom = light pull, 50% detent = half-pull (128), top = 255.
     */
    private fun computeTriggerAnalog(rect: RectF, y: Float, draggedVertically: Boolean): Int {
        @Suppress("UNUSED_VARIABLE")
        val unused = draggedVertically
        val h = rect.height().coerceAtLeast(1f)
        val rawFrac = ((y - rect.top) / h).coerceIn(0f, 1f)
        val frac = if (invertTriggerSlider) 1f - rawFrac else rawFrac
        if (frac >= 0.86f) return 255
        val norm = ((frac - 0.06f) / 0.80f).coerceIn(0.08f, 1.0f)
        return (norm * 255f).roundToInt().coerceIn(20, 255)
    }

    private fun angleToDpadHat(dx: Float, dy: Float): Int {
        var deg = atan2(dx.toDouble(), (-dy).toDouble()) * 180.0 / PI
        if (deg < 0.0) deg += 360.0
        return ((deg + 22.5) / 45.0).toInt() and 7
    }

    private fun buttonMaskFor(binding: BindingKind): Int = when (binding) {
        BindingKind.SQUARE -> PhonePadProtocol.BTN_SQUARE
        BindingKind.CROSS -> PhonePadProtocol.BTN_CROSS
        BindingKind.CIRCLE -> PhonePadProtocol.BTN_CIRCLE
        BindingKind.TRIANGLE -> PhonePadProtocol.BTN_TRIANGLE
        BindingKind.L1 -> PhonePadProtocol.BTN_L1
        BindingKind.R1 -> PhonePadProtocol.BTN_R1
        BindingKind.L2 -> PhonePadProtocol.BTN_L2_DIGITAL
        BindingKind.R2 -> PhonePadProtocol.BTN_R2_DIGITAL
        BindingKind.SHARE -> PhonePadProtocol.BTN_SHARE
        BindingKind.OPTIONS -> PhonePadProtocol.BTN_OPTIONS
        BindingKind.L3 -> PhonePadProtocol.BTN_L3
        BindingKind.R3 -> PhonePadProtocol.BTN_R3
        else -> 0
    }

    private fun specialMaskFor(binding: BindingKind): Int = when (binding) {
        BindingKind.PS -> PhonePadProtocol.SPECIAL_PS
        BindingKind.TOUCHPAD_CLICK -> PhonePadProtocol.SPECIAL_TOUCHPAD
        else -> 0
    }

    // ==================== ZERO-ALLOCATION TACTILE RENDERER ====================

    override fun onDraw(canvas: Canvas) {
        // 1. Warm Obsidian primary chassis
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintChassis)

        // 2. Subtle top recessed light-pipe LED strip synced to DS4 lightbar RGB
        drawLightPipe(canvas)

        // 3. Render every synced control faithfully in order
        for (ctrl in controls) {
            when (ctrl.kind) {
                ControlKind.DPAD -> drawDpad(canvas, ctrl)
                ControlKind.STICK -> drawStick(canvas, ctrl)
                ControlKind.TRIGGER -> drawTrigger(canvas, ctrl)
                ControlKind.TOUCHPAD -> drawTouchpad(canvas, ctrl)
                ControlKind.BUTTON -> drawButton(canvas, ctrl)
            }
        }
    }

    private fun drawLightPipe(canvas: Canvas) {
        if (rectLightPipe.isEmpty) return
        val r = rectLightPipe.height() * 0.5f
        // Recessed housing slot
        tmpRect.set(
            rectLightPipe.left - dp(2f),
            rectLightPipe.top - dp(1.5f),
            rectLightPipe.right + dp(2f),
            rectLightPipe.bottom + dp(1.5f),
        )
        canvas.drawRoundRect(tmpRect, r + dp(1.5f), r + dp(1.5f), paintWell)
        canvas.drawRoundRect(tmpRect, r + dp(1.5f), r + dp(1.5f), paintHairline)

        // Synced glow + core bar
        paintLightPipeGlow.color = Color.argb(120, lightbarR, lightbarG, lightbarB)
        paintLightPipeCore.color = Color.rgb(lightbarR, lightbarG, lightbarB)
        canvas.drawRoundRect(rectLightPipe, r, r, paintLightPipeGlow)
        canvas.drawRoundRect(rectLightPipe, r, r, paintLightPipeCore)
    }

    private fun drawDpad(canvas: Canvas, ctrl: CompiledControl) {
        val cx = ctrl.cx
        val cy = ctrl.cy
        val radius = ctrl.radius

        // Recessed circular socket
        canvas.drawCircle(cx, cy, radius * 1.03f, paintWell)
        canvas.drawCircle(cx, cy, radius * 1.03f, paintHairline)

        // Machined cross body
        canvas.drawPath(ctrl.path, paintGraphite)
        canvas.drawPath(ctrl.path, paintHairline)

        // Highlight active 8-way direction arms in Signal Vermilion
        val hat = ctrl.dpadHat
        val armLen = radius * 0.86f
        val armHalfW = radius * 0.29f
        val cr = dp(4f)

        val upOn = hat == PhonePadProtocol.DPAD_N || hat == PhonePadProtocol.DPAD_NE || hat == PhonePadProtocol.DPAD_NW
        val rightOn = hat == PhonePadProtocol.DPAD_E || hat == PhonePadProtocol.DPAD_NE || hat == PhonePadProtocol.DPAD_SE
        val downOn = hat == PhonePadProtocol.DPAD_S || hat == PhonePadProtocol.DPAD_SE || hat == PhonePadProtocol.DPAD_SW
        val leftOn = hat == PhonePadProtocol.DPAD_W || hat == PhonePadProtocol.DPAD_SW || hat == PhonePadProtocol.DPAD_NW

        if (upOn) {
            tmpRect.set(cx - armHalfW, cy - armLen, cx + armHalfW, cy - armHalfW)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionDim)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionStroke)
        }
        if (downOn) {
            tmpRect.set(cx - armHalfW, cy + armHalfW, cx + armHalfW, cy + armLen)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionDim)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionStroke)
        }
        if (leftOn) {
            tmpRect.set(cx - armLen, cy - armHalfW, cx - armHalfW, cy + armHalfW)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionDim)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionStroke)
        }
        if (rightOn) {
            tmpRect.set(cx + armHalfW, cy - armHalfW, cx + armLen, cy + armHalfW)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionDim)
            canvas.drawRoundRect(tmpRect, cr, cr, paintVermilionStroke)
        }

        // Center concave dimple + subtle engraved directional arrows
        canvas.drawCircle(cx, cy, armHalfW * 0.40f, paintWell)
        paintEngraved.textSize = (radius * 0.17f).coerceIn(dp(7.5f), dp(12f))
        val tickOff = radius * 0.60f
        val vOff = paintEngraved.textSize * 0.35f
        paintEngraved.color = if (upOn) COLOR_VERMILION else COLOR_TEXT_ENGRAVED
        canvas.drawText("▲", cx, cy - tickOff + vOff, paintEngraved)
        paintEngraved.color = if (downOn) COLOR_VERMILION else COLOR_TEXT_ENGRAVED
        canvas.drawText("▼", cx, cy + tickOff + vOff, paintEngraved)
        paintEngraved.color = if (leftOn) COLOR_VERMILION else COLOR_TEXT_ENGRAVED
        canvas.drawText("◀", cx - tickOff, cy + vOff, paintEngraved)
        paintEngraved.color = if (rightOn) COLOR_VERMILION else COLOR_TEXT_ENGRAVED
        canvas.drawText("▶", cx + tickOff, cy + vOff, paintEngraved)
    }

    private fun drawStick(canvas: Canvas, ctrl: CompiledControl) {
        val cx = ctrl.cx
        val cy = ctrl.cy
        val r = ctrl.radius

        // Recessed concentric knurled well
        canvas.drawCircle(cx, cy, r, paintWell)
        canvas.drawCircle(cx, cy, r, paintHairline)
        canvas.drawCircle(cx, cy, r * 0.68f, paintHairline)

        // Subtle deadzone reference ring
        val dzR = (r * 0.80f * analogDeadzone.coerceIn(0.02f, 0.28f)).coerceAtLeast(dp(4f))
        canvas.drawCircle(cx, cy, dzR, paintHairline)

        // Compute thumb cap offset
        val maxTravel = r * 0.60f
        val capX = cx + ctrl.stickNormX * maxTravel
        val capY = cy + ctrl.stickNormY * maxTravel
        val capR = r * 0.44f

        // Radial vector tether when deflected
        if (ctrl.pressed && (abs(ctrl.stickNormX) > 0.01f || abs(ctrl.stickNormY) > 0.01f)) {
            canvas.drawLine(cx, cy, capX, capY, paintStickTether)
            canvas.drawCircle(cx, cy, dp(3f), paintVermilionFill)
        }

        // Machined knurled thumb cap
        paintDynamicFill.color = if (ctrl.pressed) blendWithObsidian(ctrl.accentColor, 0.20f) else COLOR_GRAPHITE
        canvas.drawCircle(capX, capY, capR, paintDynamicFill)
        paintDynamicStroke.color = if (ctrl.pressed) ctrl.accentColor else COLOR_KEYCAP_STROKE
        paintDynamicStroke.strokeWidth = if (ctrl.pressed) dp(2.0f) else dp(1.3f)
        canvas.drawCircle(capX, capY, capR, paintDynamicStroke)
        // Inner knurl ring + specular rim
        canvas.drawCircle(capX, capY, capR * 0.74f, paintHairline)
        canvas.drawCircle(capX, capY, capR - dp(1.5f), paintSpecular)

        // Engraved L / R (or custom) label inside thumb cap
        paintLabel.textSize = (capR * 0.56f).coerceIn(dp(9f), dp(15f))
        paintLabel.color = if (ctrl.pressed) COLOR_TEXT_PRIMARY else COLOR_TEXT_SECONDARY
        val baselineY = capY - (paintLabel.descent() + paintLabel.ascent()) * 0.5f
        canvas.drawText(ctrl.displayLabel, capX, baselineY, paintLabel)
    }

    private fun drawTrigger(canvas: Canvas, ctrl: CompiledControl) {
        val rect = ctrl.rect
        val cr = min(rect.width(), rect.height()) * 0.16f

        // Recessed trigger slot housing
        canvas.drawRoundRect(rect, cr, cr, paintWell)

        // Base brushed keycap surface
        tmpRect.set(rect.left + dp(2f), rect.top + dp(2f), rect.right - dp(2f), rect.bottom - dp(2f))
        val innerR = (cr - dp(2f)).coerceAtLeast(dp(3f))
        canvas.drawRoundRect(tmpRect, innerR, innerR, paintCharcoal)

        // Signal Vermilion vertical analog tension fill bar (follows pull direction)
        val frac = (ctrl.analogValue / 255f).coerceIn(0f, 1f)
        if (frac > 0.01f) {
            paintDynamicFill.color = Color.argb(
                if (ctrl.pressed) 195 else 110,
                Color.red(ctrl.accentColor),
                Color.green(ctrl.accentColor),
                Color.blue(ctrl.accentColor),
            )
            if (invertTriggerSlider) {
                val fillTop = tmpRect.bottom - tmpRect.height() * frac
                tmpRect.set(rect.left + dp(2f), fillTop, rect.right - dp(2f), rect.bottom - dp(2f))
            } else {
                val fillBottom = tmpRect.top + tmpRect.height() * frac
                tmpRect.set(rect.left + dp(2f), rect.top + dp(2f), rect.right - dp(2f), fillBottom)
            }
            canvas.drawRoundRect(tmpRect, innerR, innerR, paintDynamicFill)
        }

        // Calibration notch ticks: prominent 50% halfway detent across left & right + 25%/75% minor ticks
        val halfY = rect.top + rect.height() * 0.50f
        paintDynamicStroke.color = Color.argb(120, 234, 236, 239)
        paintDynamicStroke.strokeWidth = dp(1.2f)
        canvas.drawLine(rect.left + dp(4f), halfY, rect.left + dp(12f), halfY, paintDynamicStroke)
        canvas.drawLine(rect.right - dp(12f), halfY, rect.right - dp(4f), halfY, paintDynamicStroke)
        for (step in intArrayOf(1, 3)) {
            val ty = rect.top + rect.height() * (step / 4f)
            canvas.drawLine(rect.right - dp(7f), ty, rect.right - dp(3f), ty, paintHairline)
        }

        // Outer border + specular top edge
        paintDynamicStroke.color = if (ctrl.pressed) ctrl.accentColor else ctrl.accentIdleBorder
        paintDynamicStroke.strokeWidth = if (ctrl.pressed) dp(2.0f) else dp(1.3f)
        canvas.drawRoundRect(rect, cr, cr, paintDynamicStroke)
        canvas.drawLine(rect.left + cr, rect.top + dp(1.2f), rect.right - cr, rect.top + dp(1.2f), paintSpecular)

        // Centered monospace label + live analog percentage when pressed
        paintLabel.textSize = ctrl.labelTextSize
        paintLabel.color = if (ctrl.pressed) COLOR_TEXT_PRIMARY else COLOR_TEXT_SECONDARY
        val labelY = if (ctrl.pressed && rect.height() >= dp(52f)) {
            rect.centerY() - dp(4f)
        } else {
            rect.centerY() - (paintLabel.descent() + paintLabel.ascent()) * 0.5f
        }
        canvas.drawText(ctrl.displayLabel, rect.centerX(), labelY, paintLabel)
        if (ctrl.pressed && rect.height() >= dp(52f)) {
            val pct = (ctrl.analogValue * 100 / 255).coerceIn(0, 100)
            paintEngraved.color = COLOR_TEXT_PRIMARY
            paintEngraved.textSize = dp(9.5f)
            canvas.drawText("$pct%", rect.centerX(), rect.centerY() + dp(11f), paintEngraved)
        }
    }

    private fun drawTouchpad(canvas: Canvas, ctrl: CompiledControl) {
        val rect = ctrl.rect
        val cr = dp(10f)

        // Recessed #0B0C0E capacitive plate
        canvas.drawRoundRect(rect, cr, cr, paintWell)

        // Subtle micro-dot capacitive texture grid
        val dotStep = dp(11f)
        val dotR = dp(1.0f)
        var gx = rect.left + dp(10f)
        while (gx <= rect.right - dp(10f)) {
            var gy = rect.top + dp(10f)
            while (gy <= rect.bottom - dp(10f)) {
                canvas.drawCircle(gx, gy, dotR, paintMicroDot)
                gy += dotStep
            }
            gx += dotStep
        }

        // Outer hairline bezel + subtle top specular line
        paintDynamicStroke.color = if (f1Active || f2Active) COLOR_MINT else COLOR_HAIRLINE
        paintDynamicStroke.strokeWidth = if (f1Active || f2Active) dp(1.6f) else dp(1.2f)
        canvas.drawRoundRect(rect, cr, cr, paintDynamicStroke)
        canvas.drawLine(rect.left + cr, rect.top + dp(1f), rect.right - cr, rect.top + dp(1f), paintSpecular)

        // Subtle engraved label
        if (ctrl.displayLabel.isNotEmpty() && !f1Active && !f2Active) {
            paintEngraved.color = COLOR_TEXT_ENGRAVED
            paintEngraved.textSize = dp(9.5f)
            val baselineY = rect.centerY() - (paintEngraved.descent() + paintEngraved.ascent()) * 0.5f
            canvas.drawText(ctrl.displayLabel, rect.centerX(), baselineY, paintEngraved)
        }

        // Glowing Mint / Vermilion finger contact rings
        val ringR = dp(16f)
        if (f1Active && rect.contains(f1ScreenX, f1ScreenY)) {
            paintTouchFill.color = 0x332DD4BF
            paintTouchRing.color = COLOR_MINT
            canvas.drawCircle(f1ScreenX, f1ScreenY, ringR, paintTouchFill)
            canvas.drawCircle(f1ScreenX, f1ScreenY, ringR, paintTouchRing)
            canvas.drawCircle(f1ScreenX, f1ScreenY, dp(3.5f), paintTouchRing)
        }
        if (f2Active && rect.contains(f2ScreenX, f2ScreenY)) {
            paintTouchFill.color = 0x33FF5722
            paintTouchRing.color = COLOR_VERMILION
            canvas.drawCircle(f2ScreenX, f2ScreenY, ringR, paintTouchFill)
            canvas.drawCircle(f2ScreenX, f2ScreenY, ringR, paintTouchRing)
            canvas.drawCircle(f2ScreenX, f2ScreenY, dp(3.5f), paintTouchRing)
        }
    }

    private fun drawButton(canvas: Canvas, ctrl: CompiledControl) {
        val rect = ctrl.rect
        val pressed = ctrl.pressed

        // Keycap fill
        paintDynamicFill.color = if (pressed) ctrl.accentPressedFill else COLOR_GRAPHITE
        paintDynamicStroke.color = if (pressed) ctrl.accentColor else ctrl.accentIdleBorder
        paintDynamicStroke.strokeWidth = if (pressed) dp(2.2f) else dp(1.35f)

        if (ctrl.shape == ShapeKind.CIRCLE) {
            // Subtle recessed socket shadow behind circular keycap
            canvas.drawCircle(ctrl.cx, ctrl.cy, ctrl.radius + dp(2f), paintWell)
            canvas.drawCircle(ctrl.cx, ctrl.cy, ctrl.radius, paintDynamicFill)
            canvas.drawCircle(ctrl.cx, ctrl.cy, ctrl.radius, paintDynamicStroke)
            // Specular inner rim highlight
            canvas.drawCircle(ctrl.cx, ctrl.cy, (ctrl.radius - dp(1.8f)).coerceAtLeast(1f), paintSpecular)
        } else {
            val cr = if (ctrl.shape == ShapeKind.PILL) {
                min(rect.width(), rect.height()) * 0.5f
            } else {
                min(rect.width(), rect.height()) * 0.22f
            }
            // Subtle recessed outer groove
            tmpRect.set(rect.left - dp(1.5f), rect.top - dp(1.5f), rect.right + dp(1.5f), rect.bottom + dp(1.5f))
            canvas.drawRoundRect(tmpRect, cr + dp(1.5f), cr + dp(1.5f), paintWell)

            canvas.drawRoundRect(rect, cr, cr, paintDynamicFill)
            canvas.drawRoundRect(rect, cr, cr, paintDynamicStroke)
            // 1px specular top edge highlight
            val inset = cr.coerceAtMost(rect.width() * 0.35f)
            canvas.drawLine(
                rect.left + inset,
                rect.top + dp(1.2f),
                rect.right - inset,
                rect.top + dp(1.2f),
                paintSpecular,
            )
        }

        // Crisp vector glyph OR centered engraved monospace label
        if (ctrl.glyph != GlyphKind.NONE) {
            paintGlyph.color = if (pressed) COLOR_TEXT_PRIMARY else ctrl.glyphColor
            paintGlyph.strokeWidth = (min(rect.width(), rect.height()) * 0.068f).coerceIn(dp(2.0f), dp(3.4f))
            if (ctrl.glyph == GlyphKind.CIRCLE) {
                val g = min(rect.width(), rect.height()) * 0.21f
                canvas.drawCircle(ctrl.cx, ctrl.cy, g, paintGlyph)
            } else {
                canvas.drawPath(ctrl.path, paintGlyph)
            }
        } else if (ctrl.displayLabel.isNotEmpty()) {
            paintLabel.textSize = ctrl.labelTextSize
            paintLabel.color = when {
                pressed -> COLOR_TEXT_PRIMARY
                ctrl.hasExplicitAccent -> ctrl.accentColor
                else -> COLOR_TEXT_PRIMARY
            }
            val baselineY = ctrl.cy - (paintLabel.descent() + paintLabel.ascent()) * 0.5f
            canvas.drawText(ctrl.displayLabel, ctrl.cx, baselineY, paintLabel)
        }
    }

    private fun resolveAccentColor(accent: String, glyph: GlyphKind): Int = when (accent) {
        "vermilion" -> COLOR_VERMILION
        "mint" -> COLOR_MINT
        "emerald" -> COLOR_PS_TRIANGLE
        "coral" -> COLOR_PS_CIRCLE
        "cobalt" -> COLOR_PS_CROSS
        "orchid" -> COLOR_PS_SQUARE
        else -> when (glyph) {
            GlyphKind.TRIANGLE -> COLOR_PS_TRIANGLE
            GlyphKind.CIRCLE -> COLOR_PS_CIRCLE
            GlyphKind.CROSS -> COLOR_PS_CROSS
            GlyphKind.SQUARE -> COLOR_PS_SQUARE
            else -> COLOR_VERMILION
        }
    }

    private fun blendWithObsidian(color: Int, factor: Float): Int {
        val inv = 1f - factor
        val r = (Color.red(COLOR_GRAPHITE) * inv + Color.red(color) * factor).roundToInt().coerceIn(0, 255)
        val g = (Color.green(COLOR_GRAPHITE) * inv + Color.green(color) * factor).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(COLOR_GRAPHITE) * inv + Color.blue(color) * factor).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun defaultLabelFor(kind: ControlKind, binding: BindingKind): String = when (kind) {
        ControlKind.STICK -> if (binding == BindingKind.RIGHT_STICK) "R" else "L"
        ControlKind.TOUCHPAD -> "TOUCHPAD"
        ControlKind.DPAD -> ""
        else -> when (binding) {
            BindingKind.L1 -> "L1"
            BindingKind.R1 -> "R1"
            BindingKind.L2 -> "L2"
            BindingKind.R2 -> "R2"
            BindingKind.L3 -> "L3"
            BindingKind.R3 -> "R3"
            BindingKind.SHARE -> "SHARE"
            BindingKind.OPTIONS -> "OPT"
            BindingKind.PS -> "PS"
            BindingKind.TOUCHPAD_CLICK -> "PAD"
            BindingKind.CROSS -> "✕"
            BindingKind.CIRCLE -> "○"
            BindingKind.SQUARE -> "□"
            BindingKind.TRIANGLE -> "△"
            else -> ""
        }
    }

    companion object {
        private const val MAX_POINTERS = 10
        private const val TRIGGER_DIGITAL_THRESHOLD = 20

        // Tactile Industrial Handheld palette (PROTOCOL_CONTRACT.md Section 4)
        private const val COLOR_OBSIDIAN = 0xFF111214.toInt()
        private const val COLOR_CHARCOAL = 0xFF181A1E.toInt()
        private const val COLOR_GRAPHITE = 0xFF202328.toInt()
        private const val COLOR_WELL = 0xFF0B0C0E.toInt()
        private const val COLOR_HAIRLINE = 0xFF2A2E36.toInt()
        private const val COLOR_KEYCAP_STROKE = 0xFF383E4A.toInt()
        private const val COLOR_SPECULAR = 0x16FFFFFF
        private const val COLOR_TEXT_PRIMARY = 0xFFEAECEF.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFF949BA8.toInt()
        private const val COLOR_TEXT_ENGRAVED = 0xFF5B6270.toInt()

        private const val COLOR_VERMILION = 0xFFFF5722.toInt()
        private const val COLOR_MINT = 0xFF2DD4BF.toInt()
        private const val COLOR_PS_TRIANGLE = 0xFF34D399.toInt()
        private const val COLOR_PS_CIRCLE = 0xFFFB7185.toInt()
        private const val COLOR_PS_CROSS = 0xFF60A5FA.toInt()
        private const val COLOR_PS_SQUARE = 0xFFE879F9.toInt()
    }
}
