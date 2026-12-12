package com.phonepad.ds4.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import com.phonepad.ds4.protocol.PhonePadProtocol
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tactile Industrial Portrait Wii Remote multi-touch canvas.
 *
 * Internally emits standard DualShock 4 controls (DS4_REPORT_EX) for seamless Dolphin Emulator
 * SDL/DS4 mapping:
 *   D-Pad       -> DS4 D-Pad
 *   A           -> DS4 Cross
 *   B (L/R wing)-> DS4 R2 (analog 255 + digital R2)
 *   - (Minus)   -> DS4 Share
 *   + (Plus)    -> DS4 Options
 *   HOME        -> DS4 PS
 *   1 / 2       -> DS4 Square / Circle
 *   RECENTER    -> DS4 R3 (bind Dolphin Point->Recenter to R3)
 *   Nunchuk Stick -> DS4 Left Stick (LX/LY)
 *   Nunchuk C/Z -> DS4 L1 / L2 (analog 255 + digital L2)
 */
class WiiRemoteTouchView(context: Context) : View(context) {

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

    var analogDeadzone: Float = 0.06f

    var nunchukEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                clearAllPointers()
                computeLayout(width, height)
                emitIfChanged()
                invalidate()
            }
        }

    private var playerSlot: Int = 0
    private var lightbarColor: Int = Color.rgb(59, 130, 246)
    private var rumbleLevel: Float = 0f

    fun updateVisualTelemetry(slotIndex: Int, r: Int, g: Int, b: Int, largeMotor: Int, smallMotor: Int) {
        val newColor = Color.rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
        val newRumble = (maxOf(largeMotor, smallMotor).coerceIn(0, 255)) / 255f
        val changed = (playerSlot != slotIndex) || (lightbarColor != newColor) ||
            (kotlin.math.abs(rumbleLevel - newRumble) > 0.04f)
        playerSlot = slotIndex
        lightbarColor = newColor
        rumbleLevel = newRumble
        if (changed) postInvalidateOnAnimation()
    }

    // Safe display cutout / inset margins
    private var insetLeft = 0f
    private var insetTop = 0f
    private var insetRight = 0f
    private var insetBottom = 0f

    // Layout geometry
    private val housingRect = RectF()
    private val ledBarRect = RectF()
    private val bLeftRect = RectF()
    private val bRightRect = RectF()
    private val minusRect = RectF()
    private val homeRect = RectF()
    private val plusRect = RectF()
    private val recenterRect = RectF()
    private val cBtnRect = RectF()
    private val zBtnRect = RectF()

    private var dpadCx = 0f
    private var dpadCy = 0f
    private var dpadRadius = 0f

    private var aBtnCx = 0f
    private var aBtnCy = 0f
    private var aBtnRadius = 0f

    private var oneBtnCx = 0f
    private var oneBtnCy = 0f
    private var twoBtnCx = 0f
    private var twoBtnCy = 0f
    private var numBtnRadius = 0f

    private var stickCx = 0f
    private var stickCy = 0f
    private var stickRadius = 0f

    private var speakerCy = 0f
    private var speakerCx = 0f
    private var speakerWidth = 0f

    // Multi-touch pointer assignments (up to 10 simultaneous pointers, zero allocation)
    private enum class Zone {
        NONE, DPAD, A_BTN, B_LEFT, B_RIGHT, MINUS, HOME, PLUS, ONE, TWO, RECENTER, NUNCHUK_STICK, C_BTN, Z_BTN
    }

    private val pointerIds = IntArray(MAX_POINTERS) { -1 }
    private val pointerZones = Array(MAX_POINTERS) { Zone.NONE }
    private val pointerX = FloatArray(MAX_POINTERS)
    private val pointerY = FloatArray(MAX_POINTERS)
    private var stickPointerSlot = -1

    // Live DS4 output state
    private var outDpad = PhonePadProtocol.DPAD_NONE
    private var outButtons = 0
    private var outSpecial = 0
    private var outLx = 128
    private var outLy = 128
    private var outL2 = 0
    private var outR2 = 0

    // Visual pressed states
    private var pressA = false
    private var pressBLeft = false
    private var pressBRight = false
    private var pressMinus = false
    private var pressHome = false
    private var pressPlus = false
    private var pressOne = false
    private var pressTwo = false
    private var pressRecenter = false
    private var pressC = false
    private var pressZ = false
    private var stickThumbX = 0f
    private var stickThumbY = 0f

    // Last emitted state to avoid redundant dispatch
    private var prevDpad = -1
    private var prevButtons = -1
    private var prevSpecial = -1
    private var prevLx = -1
    private var prevLy = -1
    private var prevL2 = -1
    private var prevR2 = -1

    // Pre-allocated Paints (zero allocation in onDraw)
    private val density = resources.displayMetrics.density
    private val chassisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111214")
        style = Paint.Style.FILL
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#16181C")
        style = Paint.Style.FILL
    }
    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A2E36")
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val bevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(24, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val wellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B0C0E")
        style = Paint.Style.FILL
    }
    private val keycapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#202328")
        style = Paint.Style.FILL
    }
    private val keycapPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E201C")
        style = Paint.Style.FILL
    }
    private val keycapStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#383E4A")
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val accentStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5722")
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
    }
    private val mintStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2DD4BF")
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
    }
    private val accentFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5722")
        style = Paint.Style.FILL
    }
    private val ledOffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1D2129")
        style = Paint.Style.FILL
    }
    private val ledOnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ledGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPrimaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EAECEF")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val textSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8D95A3")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val textEngravedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5B6270")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    private val dpadActiveFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(68, 255, 87, 34)
        style = Paint.Style.FILL
    }
    private val vectorLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5722")
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val homePath = Path()
    private val tmpRect = RectF()

    init {
        isFocusable = true
        isClickable = true
        setWillNotDraw(false)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val cutout = insets.displayCutout
        insetLeft = (cutout?.safeInsetLeft ?: 0).toFloat()
        insetTop = (cutout?.safeInsetTop ?: 0).toFloat()
        insetRight = (cutout?.safeInsetRight ?: 0).toFloat()
        insetBottom = (cutout?.safeInsetBottom ?: 0).toFloat()
        if (width > 0 && height > 0) {
            computeLayout(width, height)
            invalidate()
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeLayout(w, h)
    }

    private fun computeLayout(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val padX = maxOf(10f * density, insetLeft, insetRight)
        val topHudClearance = maxOf(54f * density, insetTop + 46f * density)
        val botPad = maxOf(14f * density, insetBottom + 10f * density)

        val usableL = padX
        val usableR = w - padX
        val usableW = (usableR - usableL).coerceAtLeast(160f)
        val usableT = topHudClearance
        val usableB = h - botPad
        val usableH = (usableB - usableT).coerceAtLeast(300f)
        val cx = (usableL + usableR) * 0.5f

        // Outer machined Wii Remote monolith frame
        val bodyHalfW = min(usableW * 0.48f, 210f * density)
        housingRect.set(cx - bodyHalfW, usableT, cx + bodyHalfW, usableB)

        // Top 4-LED Wii player indicator bar
        val ledBarW = min(bodyHalfW * 0.92f, 148f * density)
        val ledBarH = 16f * density
        val ledTop = usableT + 10f * density
        ledBarRect.set(cx - ledBarW * 0.5f, ledTop, cx + ledBarW * 0.5f, ledTop + ledBarH)

        // D-Pad (upper center)
        dpadRadius = min(bodyHalfW * 0.44f, usableH * 0.115f).coerceIn(48f * density, 78f * density)
        dpadCx = cx
        dpadCy = ledBarRect.bottom + dpadRadius + usableH * 0.032f

        // Large iconic A button (center prime thumb zone)
        aBtnRadius = min(bodyHalfW * 0.36f, usableH * 0.088f).coerceIn(38f * density, 62f * density)
        aBtnCx = cx
        aBtnCy = dpadCy + dpadRadius + aBtnRadius + usableH * 0.036f

        // Dual ergonomic B Trigger wings flanking the A button (left & right edges)
        val wingW = ((bodyHalfW - aBtnRadius - 22f * density).coerceIn(38f * density, 66f * density))
        val wingH = aBtnRadius * 2.15f
        val wingInset = 8f * density
        bLeftRect.set(
            housingRect.left + wingInset,
            aBtnCy - wingH * 0.5f,
            housingRect.left + wingInset + wingW,
            aBtnCy + wingH * 0.5f,
        )
        bRightRect.set(
            housingRect.right - wingInset - wingW,
            aBtnCy - wingH * 0.5f,
            housingRect.right - wingInset,
            aBtnCy + wingH * 0.5f,
        )

        // Mid Trio: Minus (-), HOME, Plus (+)
        val trioCy = aBtnCy + aBtnRadius + usableH * 0.072f
        val pillR = min(bodyHalfW * 0.145f, 24f * density).coerceAtLeast(18f * density)
        val homeR = pillR * 1.12f
        val trioSpread = min(bodyHalfW * 0.56f, 92f * density)
        minusRect.set(cx - trioSpread - pillR, trioCy - pillR, cx - trioSpread + pillR, trioCy + pillR)
        homeRect.set(cx - homeR, trioCy - homeR, cx + homeR, trioCy + homeR)
        plusRect.set(cx + trioSpread - pillR, trioCy - pillR, cx + trioSpread + pillR, trioCy + pillR)

        val lowerTop = trioCy + homeR + usableH * 0.035f
        val lowerH = (usableB - lowerTop).coerceAtLeast(120f * density)

        if (!nunchukEnabled) {
            // Classic Portrait Wii Remote: vertical 1 & 2 buttons + RECENTER pill + speaker grille
            numBtnRadius = min(bodyHalfW * 0.22f, lowerH * 0.165f).coerceIn(26f * density, 40f * density)
            oneBtnCx = cx
            oneBtnCy = lowerTop + numBtnRadius + lowerH * 0.05f
            twoBtnCx = cx
            twoBtnCy = oneBtnCy + numBtnRadius * 2.28f

            // Recenter IR pointer pill cleanly beneath 2
            val recW = min(bodyHalfW * 1.1f, 152f * density)
            val recH = 30f * density
            val recTop = (twoBtnCy + numBtnRadius + lowerH * 0.08f).coerceAtMost(usableB - recH - 28f * density)
            recenterRect.set(cx - recW * 0.5f, recTop, cx + recW * 0.5f, recTop + recH)

            speakerCx = cx
            speakerCy = (recenterRect.bottom + usableB) * 0.5f
            speakerWidth = min(bodyHalfW * 0.8f, 108f * density)

            stickRadius = 0f
            cBtnRect.setEmpty()
            zBtnRect.setEmpty()
        } else {
            // Wii Remote + Nunchuk Mode: compact row [1 | RECENTER | 2] + lower Nunchuk Stick + C/Z triggers
            numBtnRadius = min(bodyHalfW * 0.15f, 23f * density).coerceAtLeast(18f * density)
            val rowCy = lowerTop + numBtnRadius + 4f * density
            val rowSpread = min(bodyHalfW * 0.62f, 104f * density)
            oneBtnCx = cx - rowSpread
            oneBtnCy = rowCy
            twoBtnCx = cx + rowSpread
            twoBtnCy = rowCy

            val recW = (rowSpread * 2f - numBtnRadius * 2f - 20f * density).coerceAtLeast(72f * density)
            val recH = numBtnRadius * 1.5f
            recenterRect.set(cx - recW * 0.5f, rowCy - recH * 0.5f, cx + recW * 0.5f, rowCy + recH * 0.5f)

            val nunchukTop = rowCy + numBtnRadius + 14f * density
            val nunchukH = (usableB - nunchukTop - 10f * density).coerceAtLeast(96f * density)
            stickRadius = min(bodyHalfW * 0.37f, nunchukH * 0.44f).coerceIn(42f * density, 66f * density)
            stickCx = cx - bodyHalfW * 0.24f
            stickCy = nunchukTop + nunchukH * 0.52f

            // C & Z stacked triggers on the right of Nunchuk stick
            val czLeft = (stickCx + stickRadius + 16f * density).coerceAtMost(housingRect.right - 68f * density)
            val czRight = housingRect.right - 12f * density
            val czGap = 10f * density
            val czHeight = ((stickRadius * 1.85f - czGap) * 0.5f).coerceAtLeast(36f * density)
            cBtnRect.set(czLeft, stickCy - czHeight - czGap * 0.5f, czRight, stickCy - czGap * 0.5f)
            zBtnRect.set(czLeft, stickCy + czGap * 0.5f, czRight, stickCy + czHeight + czGap * 0.5f)

            speakerWidth = 0f
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex

        when (actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pid = event.getPointerId(actionIndex)
                val x = event.getX(actionIndex)
                val y = event.getY(actionIndex)
                val zone = hitTest(x, y)
                val slot = allocPointerSlot(pid)
                if (slot >= 0) {
                    pointerIds[slot] = pid
                    pointerZones[slot] = zone
                    pointerX[slot] = x
                    pointerY[slot] = y
                    if (zone == Zone.NUNCHUK_STICK && stickPointerSlot == -1) {
                        stickPointerSlot = slot
                    }
                    if (zone != Zone.NONE && zone != Zone.NUNCHUK_STICK) {
                        onTactileClick?.invoke()
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    val slot = findPointerSlot(pid)
                    if (slot >= 0) {
                        pointerX[slot] = event.getX(i)
                        pointerY[slot] = event.getY(i)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pid = event.getPointerId(actionIndex)
                val slot = findPointerSlot(pid)
                if (slot >= 0) {
                    if (slot == stickPointerSlot) stickPointerSlot = -1
                    pointerIds[slot] = -1
                    pointerZones[slot] = Zone.NONE
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                clearAllPointers()
            }
        }

        recomputeOutputState()
        emitIfChanged()
        invalidate()
        return true
    }

    private fun clearAllPointers() {
        for (i in 0 until MAX_POINTERS) {
            pointerIds[i] = -1
            pointerZones[i] = Zone.NONE
        }
        stickPointerSlot = -1
        recomputeOutputState()
    }

    private fun hitTest(x: Float, y: Float): Zone {
        if (hypot((x - aBtnCx).toDouble(), (y - aBtnCy).toDouble()) <= aBtnRadius * 1.15) {
            return Zone.A_BTN
        }
        if (hypot((x - dpadCx).toDouble(), (y - dpadCy).toDouble()) <= dpadRadius * 1.15) {
            return Zone.DPAD
        }
        if (bLeftRect.contains(x, y)) return Zone.B_LEFT
        if (bRightRect.contains(x, y)) return Zone.B_RIGHT
        if (minusRect.contains(x, y)) return Zone.MINUS
        if (homeRect.contains(x, y)) return Zone.HOME
        if (plusRect.contains(x, y)) return Zone.PLUS
        if (hypot((x - oneBtnCx).toDouble(), (y - oneBtnCy).toDouble()) <= numBtnRadius * 1.2) {
            return Zone.ONE
        }
        if (hypot((x - twoBtnCx).toDouble(), (y - twoBtnCy).toDouble()) <= numBtnRadius * 1.2) {
            return Zone.TWO
        }
        if (recenterRect.contains(x, y)) return Zone.RECENTER
        if (nunchukEnabled) {
            if (cBtnRect.contains(x, y)) return Zone.C_BTN
            if (zBtnRect.contains(x, y)) return Zone.Z_BTN
            if (stickRadius > 0f &&
                hypot((x - stickCx).toDouble(), (y - stickCy).toDouble()) <= stickRadius * 1.28
            ) {
                return Zone.NUNCHUK_STICK
            }
        }
        return Zone.NONE
    }

    private fun recomputeOutputState() {
        var dpad = PhonePadProtocol.DPAD_NONE
        var buttons = 0
        var special = 0
        var lx = 128
        var ly = 128
        var l2 = 0
        var r2 = 0

        pressA = false
        pressBLeft = false
        pressBRight = false
        pressMinus = false
        pressHome = false
        pressPlus = false
        pressOne = false
        pressTwo = false
        pressRecenter = false
        pressC = false
        pressZ = false
        stickThumbX = 0f
        stickThumbY = 0f

        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == -1) continue
            val px = pointerX[i]
            val py = pointerY[i]
            when (pointerZones[i]) {
                Zone.DPAD -> {
                    val dx = px - dpadCx
                    val dy = py - dpadCy
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist >= dpadRadius * 0.18f) {
                        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
                        // 0 deg = East, -90 deg = North
                        val norm = ((deg + 90.0 + 360.0) % 360.0)
                        dpad = (((norm + 22.5) / 45.0).toInt()) % 8
                    }
                }
                Zone.A_BTN -> {
                    pressA = true
                    buttons = buttons or PhonePadProtocol.BTN_CROSS
                }
                Zone.B_LEFT -> {
                    pressBLeft = true
                    r2 = 255
                    buttons = buttons or PhonePadProtocol.BTN_R2_DIGITAL
                }
                Zone.B_RIGHT -> {
                    pressBRight = true
                    r2 = 255
                    buttons = buttons or PhonePadProtocol.BTN_R2_DIGITAL
                }
                Zone.MINUS -> {
                    pressMinus = true
                    buttons = buttons or PhonePadProtocol.BTN_SHARE
                }
                Zone.HOME -> {
                    pressHome = true
                    special = special or PhonePadProtocol.SPECIAL_PS
                }
                Zone.PLUS -> {
                    pressPlus = true
                    buttons = buttons or PhonePadProtocol.BTN_OPTIONS
                }
                Zone.ONE -> {
                    pressOne = true
                    buttons = buttons or PhonePadProtocol.BTN_SQUARE
                }
                Zone.TWO -> {
                    pressTwo = true
                    buttons = buttons or PhonePadProtocol.BTN_CIRCLE
                }
                Zone.RECENTER -> {
                    pressRecenter = true
                    buttons = buttons or PhonePadProtocol.BTN_R3
                }
                Zone.C_BTN -> {
                    pressC = true
                    buttons = buttons or PhonePadProtocol.BTN_L1
                }
                Zone.Z_BTN -> {
                    pressZ = true
                    l2 = 255
                    buttons = buttons or PhonePadProtocol.BTN_L2_DIGITAL
                }
                Zone.NUNCHUK_STICK -> {
                    if (i == stickPointerSlot && stickRadius > 0f) {
                        val dx = px - stickCx
                        val dy = py - stickCy
                        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val maxTravel = stickRadius * 0.78f
                        val clampedDist = min(dist, maxTravel)
                        val nx = if (dist > 0.001f) (dx / dist) * (clampedDist / maxTravel) else 0f
                        val ny = if (dist > 0.001f) (dy / dist) * (clampedDist / maxTravel) else 0f
                        stickThumbX = nx * maxTravel
                        stickThumbY = ny * maxTravel
                        val mag = hypot(nx.toDouble(), ny.toDouble()).toFloat()
                        if (mag > analogDeadzone) {
                            val rescaled = ((mag - analogDeadzone) / (1f - analogDeadzone)).coerceIn(0f, 1f)
                            val sx = (nx / mag) * rescaled
                            val sy = (ny / mag) * rescaled
                            lx = (128f + sx * 127f).roundToInt().coerceIn(0, 255)
                            ly = (128f + sy * 127f).roundToInt().coerceIn(0, 255)
                        }
                    }
                }
                Zone.NONE -> Unit
            }
        }

        outDpad = dpad
        outButtons = buttons
        outSpecial = special
        outLx = lx
        outLy = ly
        outL2 = l2
        outR2 = r2
    }

    private fun emitIfChanged() {
        if (outDpad == prevDpad &&
            outButtons == prevButtons &&
            outSpecial == prevSpecial &&
            outLx == prevLx &&
            outLy == prevLy &&
            outL2 == prevL2 &&
            outR2 == prevR2
        ) {
            return
        }
        prevDpad = outDpad
        prevButtons = outButtons
        prevSpecial = outSpecial
        prevLx = outLx
        prevLy = outLy
        prevL2 = outL2
        prevR2 = outR2

        onInputChanged?.invoke(
            outDpad,
            outButtons,
            outSpecial,
            outLx,
            outLy,
            128,
            128,
            outL2,
            outR2,
            false, 0, 0, 0,
            false, 0, 0, 0,
        )
    }

    private fun findPointerSlot(pid: Int): Int {
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == pid) return i
        }
        return -1
    }

    private fun allocPointerSlot(pid: Int): Int {
        val existing = findPointerSlot(pid)
        if (existing >= 0) return existing
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == -1) return i
        }
        return -1
    }

    override fun onDraw(canvas: Canvas) {
        // 1. Matte Warm Obsidian canvas
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), chassisPaint)

        // 2. Sculpted Wii Remote industrial monolith housing
        val cornerR = 24f * density
        canvas.drawRoundRect(housingRect, cornerR, cornerR, bodyPaint)
        canvas.drawRoundRect(housingRect, cornerR, cornerR, hairlinePaint)

        // Specular top bevel edge
        canvas.drawLine(
            housingRect.left + cornerR,
            housingRect.top + 1f * density,
            housingRect.right - cornerR,
            housingRect.top + 1f * density,
            bevelPaint,
        )

        // 3. Top 4-LED Wii Player Indicator Bar
        drawWiiLedBar(canvas)

        // 4. 8-way Cross D-Pad
        drawDpad(canvas)

        // 5. Dual Ergonomic B-Trigger Wings
        drawBTriggerWing(canvas, bLeftRect, pressBLeft, isLeft = true)
        drawBTriggerWing(canvas, bRightRect, pressBRight, isLeft = false)

        // 6. Iconic Center A Button
        drawAButton(canvas)

        // 7. Minus (-), HOME, Plus (+) Row
        drawSmallCircleButton(canvas, minusRect, "−", pressMinus, isHome = false)
        drawSmallCircleButton(canvas, homeRect, "", pressHome, isHome = true)
        drawSmallCircleButton(canvas, plusRect, "+", pressPlus, isHome = false)

        // 8. 1 & 2 Buttons + Recenter Pill
        drawNumberButton(canvas, oneBtnCx, oneBtnCy, "1", pressOne)
        drawNumberButton(canvas, twoBtnCx, twoBtnCy, "2", pressTwo)
        drawRecenterPill(canvas)

        // 9. Either Classic Speaker Grille OR Nunchuk Stick + C/Z
        if (!nunchukEnabled) {
            drawSpeakerGrille(canvas)
        } else {
            drawNunchukStick(canvas)
            drawNunchukTrigger(canvas, cBtnRect, "C", "L1", pressC)
            drawNunchukTrigger(canvas, zBtnRect, "Z", "L2", pressZ)
        }
    }

    private fun drawWiiLedBar(canvas: Canvas) {
        canvas.drawRoundRect(ledBarRect, 5f * density, 5f * density, wellPaint)
        canvas.drawRoundRect(ledBarRect, 5f * density, 5f * density, hairlinePaint)

        val pipSize = 6.5f * density
        val spacing = ledBarRect.width() / 5f
        val activeIdx = playerSlot.coerceIn(0, 3)

        ledOnPaint.color = lightbarColor
        ledGlowPaint.color = Color.argb(
            85,
            Color.red(lightbarColor),
            Color.green(lightbarColor),
            Color.blue(lightbarColor),
        )

        for (i in 0..3) {
            val px = ledBarRect.left + spacing * (i + 1)
            val py = ledBarRect.centerY()
            tmpRect.set(px - pipSize * 0.5f, py - pipSize * 0.5f, px + pipSize * 0.5f, py + pipSize * 0.5f)
            if (i == activeIdx) {
                canvas.drawCircle(px, py, pipSize * 1.15f, ledGlowPaint)
                canvas.drawRoundRect(tmpRect, 1.8f * density, 1.8f * density, ledOnPaint)
            } else {
                canvas.drawRoundRect(tmpRect, 1.8f * density, 1.8f * density, ledOffPaint)
            }
        }
    }

    private fun drawDpad(canvas: Canvas) {
        // Recessed circular D-pad well
        canvas.drawCircle(dpadCx, dpadCy, dpadRadius * 1.04f, wellPaint)
        canvas.drawCircle(dpadCx, dpadCy, dpadRadius * 1.04f, hairlinePaint)

        val armLen = dpadRadius * 0.88f
        val armHalfW = dpadRadius * 0.30f
        val r = 5f * density

        // Cross base
        tmpRect.set(dpadCx - armHalfW, dpadCy - armLen, dpadCx + armHalfW, dpadCy + armLen)
        canvas.drawRoundRect(tmpRect, r, r, keycapPaint)
        tmpRect.set(dpadCx - armLen, dpadCy - armHalfW, dpadCx + armLen, dpadCy + armHalfW)
        canvas.drawRoundRect(tmpRect, r, r, keycapPaint)

        val upOn = outDpad == PhonePadProtocol.DPAD_N || outDpad == PhonePadProtocol.DPAD_NE || outDpad == PhonePadProtocol.DPAD_NW
        val rightOn = outDpad == PhonePadProtocol.DPAD_E || outDpad == PhonePadProtocol.DPAD_NE || outDpad == PhonePadProtocol.DPAD_SE
        val downOn = outDpad == PhonePadProtocol.DPAD_S || outDpad == PhonePadProtocol.DPAD_SE || outDpad == PhonePadProtocol.DPAD_SW
        val leftOn = outDpad == PhonePadProtocol.DPAD_W || outDpad == PhonePadProtocol.DPAD_SW || outDpad == PhonePadProtocol.DPAD_NW

        if (upOn) {
            tmpRect.set(dpadCx - armHalfW, dpadCy - armLen, dpadCx + armHalfW, dpadCy - armHalfW)
            canvas.drawRoundRect(tmpRect, r, r, dpadActiveFillPaint)
            canvas.drawRoundRect(tmpRect, r, r, accentStrokePaint)
        }
        if (downOn) {
            tmpRect.set(dpadCx - armHalfW, dpadCy + armHalfW, dpadCx + armHalfW, dpadCy + armLen)
            canvas.drawRoundRect(tmpRect, r, r, dpadActiveFillPaint)
            canvas.drawRoundRect(tmpRect, r, r, accentStrokePaint)
        }
        if (leftOn) {
            tmpRect.set(dpadCx - armLen, dpadCy - armHalfW, dpadCx - armHalfW, dpadCy + armHalfW)
            canvas.drawRoundRect(tmpRect, r, r, dpadActiveFillPaint)
            canvas.drawRoundRect(tmpRect, r, r, accentStrokePaint)
        }
        if (rightOn) {
            tmpRect.set(dpadCx + armHalfW, dpadCy - armHalfW, dpadCx + armLen, dpadCy + armHalfW)
            canvas.drawRoundRect(tmpRect, r, r, dpadActiveFillPaint)
            canvas.drawRoundRect(tmpRect, r, r, accentStrokePaint)
        }

        // Center concave dimple + engraved directional ticks
        canvas.drawCircle(dpadCx, dpadCy, armHalfW * 0.42f, wellPaint)
        val tickPaint = textEngravedPaint
        tickPaint.textSize = 11f * density
        val tickOff = dpadRadius * 0.60f
        canvas.drawText("▲", dpadCx, dpadCy - tickOff + 4f * density, tickPaint)
        canvas.drawText("▼", dpadCx, dpadCy + tickOff + 4f * density, tickPaint)
        canvas.drawText("◀", dpadCx - tickOff, dpadCy + 4f * density, tickPaint)
        canvas.drawText("▶", dpadCx + tickOff, dpadCy + 4f * density, tickPaint)
    }

    private fun drawAButton(canvas: Canvas) {
        // Deep recessed socket ring
        canvas.drawCircle(aBtnCx, aBtnCy, aBtnRadius * 1.10f, wellPaint)
        canvas.drawCircle(aBtnCx, aBtnCy, aBtnRadius * 1.10f, hairlinePaint)

        // Tactile circular A keycap
        canvas.drawCircle(aBtnCx, aBtnCy, aBtnRadius, if (pressA) keycapPressedPaint else keycapPaint)
        canvas.drawCircle(
            aBtnCx,
            aBtnCy,
            aBtnRadius,
            if (pressA) mintStrokePaint else keycapStrokePaint,
        )
        // Subtle inner ring engraving
        canvas.drawCircle(aBtnCx, aBtnCy, aBtnRadius * 0.78f, hairlinePaint)

        textPrimaryPaint.textSize = aBtnRadius * 0.68f
        textPrimaryPaint.color = if (pressA) Color.parseColor("#2DD4BF") else Color.parseColor("#EAECEF")
        val baseline = aBtnCy - (textPrimaryPaint.descent() + textPrimaryPaint.ascent()) * 0.5f
        canvas.drawText("A", aBtnCx, baseline, textPrimaryPaint)
    }

    private fun drawBTriggerWing(canvas: Canvas, rect: RectF, pressed: Boolean, isLeft: Boolean) {
        val r = 12f * density
        canvas.drawRoundRect(rect, r, r, if (pressed) keycapPressedPaint else keycapPaint)
        canvas.drawRoundRect(rect, r, r, if (pressed) accentStrokePaint else keycapStrokePaint)

        // Signal Vermilion grip stripe along outer edge
        val stripeW = 3.5f * density
        val stripeX = if (isLeft) rect.left + 4f * density else rect.right - 4f * density - stripeW
        tmpRect.set(stripeX, rect.top + 14f * density, stripeX + stripeW, rect.bottom - 14f * density)
        accentFillPaint.alpha = if (pressed) 255 else 140
        canvas.drawRoundRect(tmpRect, 2f * density, 2f * density, accentFillPaint)
        accentFillPaint.alpha = 255

        textPrimaryPaint.textSize = 18f * density
        textPrimaryPaint.color = if (pressed) Color.parseColor("#FF5722") else Color.parseColor("#EAECEF")
        canvas.drawText("B", rect.centerX(), rect.centerY() + 2f * density, textPrimaryPaint)

        textEngravedPaint.textSize = 9f * density
        canvas.drawText("TRIG", rect.centerX(), rect.centerY() + 17f * density, textEngravedPaint)
    }

    private fun drawSmallCircleButton(
        canvas: Canvas,
        rect: RectF,
        label: String,
        pressed: Boolean,
        isHome: Boolean,
    ) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = rect.width() * 0.5f
        canvas.drawCircle(cx, cy, r + 2.5f * density, wellPaint)
        canvas.drawCircle(cx, cy, r, if (pressed) keycapPressedPaint else keycapPaint)
        canvas.drawCircle(cx, cy, r, if (pressed) accentStrokePaint else keycapStrokePaint)

        if (isHome) {
            // Crisp minimal house vector glyph
            val s = r * 0.44f
            homePath.reset()
            homePath.moveTo(cx, cy - s * 0.95f)
            homePath.lineTo(cx + s, cy - s * 0.05f)
            homePath.lineTo(cx + s * 0.68f, cy - s * 0.05f)
            homePath.lineTo(cx + s * 0.68f, cy + s * 0.85f)
            homePath.lineTo(cx - s * 0.68f, cy + s * 0.85f)
            homePath.lineTo(cx - s * 0.68f, cy - s * 0.05f)
            homePath.lineTo(cx - s, cy - s * 0.05f)
            homePath.close()
            val p = if (pressed) accentStrokePaint else keycapStrokePaint
            val prevColor = p.color
            if (!pressed) p.color = Color.parseColor("#60A5FA")
            canvas.drawPath(homePath, p)
            p.color = prevColor
        } else {
            textPrimaryPaint.textSize = r * 0.95f
            textPrimaryPaint.color = if (pressed) Color.parseColor("#FF5722") else Color.parseColor("#EAECEF")
            val baseline = cy - (textPrimaryPaint.descent() + textPrimaryPaint.ascent()) * 0.5f
            canvas.drawText(label, cx, baseline, textPrimaryPaint)
        }
    }

    private fun drawNumberButton(canvas: Canvas, cx: Float, cy: Float, label: String, pressed: Boolean) {
        canvas.drawCircle(cx, cy, numBtnRadius * 1.08f, wellPaint)
        canvas.drawCircle(cx, cy, numBtnRadius, if (pressed) keycapPressedPaint else keycapPaint)
        canvas.drawCircle(cx, cy, numBtnRadius, if (pressed) accentStrokePaint else keycapStrokePaint)

        textPrimaryPaint.textSize = numBtnRadius * 0.78f
        textPrimaryPaint.color = if (pressed) Color.parseColor("#FF5722") else Color.parseColor("#EAECEF")
        val baseline = cy - (textPrimaryPaint.descent() + textPrimaryPaint.ascent()) * 0.5f
        canvas.drawText(label, cx, baseline, textPrimaryPaint)
    }

    private fun drawRecenterPill(canvas: Canvas) {
        val r = 8f * density
        canvas.drawRoundRect(recenterRect, r, r, if (pressRecenter) keycapPressedPaint else wellPaint)
        canvas.drawRoundRect(recenterRect, r, r, if (pressRecenter) mintStrokePaint else hairlinePaint)

        textSubPaint.textSize = 10.5f * density
        textSubPaint.color = if (pressRecenter) Color.parseColor("#2DD4BF") else Color.parseColor("#949BA8")
        val baseline = recenterRect.centerY() - (textSubPaint.descent() + textSubPaint.ascent()) * 0.5f
        canvas.drawText("RECENTER · R3", recenterRect.centerX(), baseline, textSubPaint)
    }

    private fun drawSpeakerGrille(canvas: Canvas) {
        if (speakerWidth <= 0f) return
        val cols = 6
        val rows = 2
        val stepX = speakerWidth / (cols - 1)
        val stepY = 7.5f * density
        val startX = speakerCx - speakerWidth * 0.5f
        val startY = speakerCy - stepY * 0.5f
        val dotR = 2.0f * density
        val rumbleAlpha = (rumbleLevel * 220f).roundToInt().coerceIn(0, 220)

        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val dx = startX + col * stepX
                val dy = startY + row * stepY
                canvas.drawCircle(dx, dy, dotR, wellPaint)
                if (rumbleAlpha > 10) {
                    accentFillPaint.alpha = rumbleAlpha
                    canvas.drawCircle(dx, dy, dotR * 0.85f, accentFillPaint)
                }
            }
        }
        accentFillPaint.alpha = 255
    }

    private fun drawNunchukStick(canvas: Canvas) {
        if (stickRadius <= 0f) return
        canvas.drawCircle(stickCx, stickCy, stickRadius, wellPaint)
        canvas.drawCircle(stickCx, stickCy, stickRadius, hairlinePaint)
        canvas.drawCircle(stickCx, stickCy, stickRadius * 0.55f, hairlinePaint)

        val puckX = stickCx + stickThumbX
        val puckY = stickCy + stickThumbY
        if (stickPointerSlot != -1) {
            canvas.drawLine(stickCx, stickCy, puckX, puckY, vectorLinePaint)
        }
        val capR = stickRadius * 0.42f
        canvas.drawCircle(puckX, puckY, capR, if (stickPointerSlot != -1) keycapPressedPaint else keycapPaint)
        canvas.drawCircle(puckX, puckY, capR, if (stickPointerSlot != -1) accentStrokePaint else keycapStrokePaint)

        textEngravedPaint.textSize = 9f * density
        canvas.drawText("NUNCHUK", stickCx, stickCy + stickRadius + 11f * density, textEngravedPaint)
    }

    private fun drawNunchukTrigger(
        canvas: Canvas,
        rect: RectF,
        title: String,
        sub: String,
        pressed: Boolean,
    ) {
        val r = 10f * density
        canvas.drawRoundRect(rect, r, r, if (pressed) keycapPressedPaint else keycapPaint)
        canvas.drawRoundRect(rect, r, r, if (pressed) accentStrokePaint else keycapStrokePaint)

        textPrimaryPaint.textSize = 15f * density
        textPrimaryPaint.color = if (pressed) Color.parseColor("#FF5722") else Color.parseColor("#EAECEF")
        canvas.drawText(title, rect.centerX(), rect.centerY() + 1f * density, textPrimaryPaint)

        textEngravedPaint.textSize = 9f * density
        canvas.drawText(sub, rect.centerX(), rect.centerY() + 14f * density, textEngravedPaint)
    }

    companion object {
        private const val MAX_POINTERS = 10
    }
}
