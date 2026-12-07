package com.artcanvas.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Tool(val label: String, val icon: Int) {
    BRUSH("브러시", R.drawable.ic_brush),
    ERASER("지우개", R.drawable.ic_eraser),
    SMUDGE("손가락", R.drawable.ic_smudge),
    BLUR("흐림", R.drawable.ic_blur),
    FILL("채우기", R.drawable.ic_fill),
    GRADIENT("그라데이션", R.drawable.ic_gradient),
    SHAPE("도형", R.drawable.ic_shape),
    TEXT("텍스트", R.drawable.ic_text),
    SELECT_RECT("사각 선택", R.drawable.ic_rect_sel),
    SELECT_LASSO("올가미 선택", R.drawable.ic_lasso),
    SELECT_WAND("자동 선택", R.drawable.ic_wand),
    TRANSFORM("변형", R.drawable.ic_transform),
    PICKER("스포이트", R.drawable.ic_picker),
    HAND("손(이동)", R.drawable.ic_hand);

    val isPaint get() = this == BRUSH || this == ERASER || this == SMUDGE || this == BLUR
    val cat: ToolCat?
        get() = when (this) {
            BRUSH -> ToolCat.BRUSH; ERASER -> ToolCat.ERASER; SMUDGE -> ToolCat.SMUDGE; BLUR -> ToolCat.BLUR
            else -> null
        }
}

enum class SelMode(val label: String) { NEW("새로"), ADD("추가"), SUB("빼기") }
enum class ShapeKind(val label: String) { LINE("직선"), RECT("사각형"), ELLIPSE("타원") }

class CanvasView(ctx: Context) : View(ctx) {

    interface Listener {
        fun onColorPicked(color: Int)
        fun onHistoryChanged()
        fun onLayersChanged()
        fun onTextRequest(x: Float, y: Float)
        fun onBusy(busy: Boolean)
        fun onMessage(msg: String)
    }

    var listener: Listener? = null
    var doc: Document? = null
        private set
    val history = History { listener?.onHistoryChanged() }
    val engine = StrokeEngine().also { it.history = history }

    var tool = Tool.BRUSH
        set(v) {
            if (field == Tool.TRANSFORM && v != Tool.TRANSFORM) commitTransform()
            field = v
            if (v == Tool.TRANSFORM) beginTransform()
            invalidate()
        }

    // 도구 설정
    var fillTolerance = 10        // %
    var fillRefCanvas = true
    var fillExpand = 1
    var fillGap = 0
    var fillOpacity = 1f
    var wandTolerance = 10
    var wandRefCanvas = true
    var selMode = SelMode.NEW
    var shapeKind = ShapeKind.LINE
    var shapeFill = false
    var gradRadial = false
    var gradOpacity = 1f

    var topInset = 0
    var bottomInset = 0
    var busy = false
        private set
    var filterPreview: Bitmap? = null
        set(v) {
            field = v; invalidate()
        }
    var transform: TransformSession? = null
        private set

    private val dens = resources.displayMetrics.density
    private val viewM = Matrix()
    private val invM = Matrix()
    private var fitted = false
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    // ------------------------------------------------------------------ 문서

    fun setDocument(d: Document) {
        transform?.recycle(); transform = null
        doc = d
        engine.doc = d
        engine.ensureBitmap()
        engine.symCenter.set(d.width / 2f, d.height / 2f)
        engine.rulerA.set(d.width * 0.2f, d.height * 0.5f)
        engine.rulerB.set(d.width * 0.8f, d.height * 0.5f)
        history.clear()
        fitted = false
        if (width > 0) fitToView()
        invalidate()
    }

    fun fitToView() {
        val d = doc ?: return
        if (width == 0 || height == 0) return
        val m = 16 * dens
        val aw = width - 2 * m
        val ah = height - topInset - bottomInset - 2 * m
        val s = min(aw / d.width, ah / d.height)
        viewM.setScale(s, s)
        viewM.postTranslate((width - d.width * s) / 2f, topInset + m + (ah - d.height * s) / 2f)
        updateInv()
        fitted = true
        invalidate()
    }

    fun flipView() {
        viewM.postScale(-1f, 1f, width / 2f, height / 2f)
        updateInv(); invalidate()
    }

    private fun updateInv() {
        viewM.invert(invM)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!fitted) fitToView() else {
            viewM.postTranslate((w - oldw) / 2f, (h - oldh) / 2f); updateInv()
        }
    }

    private val tp = FloatArray(2)
    private fun toDoc(x: Float, y: Float): FloatArray {
        tp[0] = x; tp[1] = y
        invM.mapPoints(tp)
        return tp
    }

    private fun toScreen(x: Float, y: Float): FloatArray {
        val p = floatArrayOf(x, y)
        viewM.mapPoints(p)
        return p
    }

    private val mv = FloatArray(9)
    fun viewScale(): Float {
        viewM.getValues(mv)
        return sqrt(mv[Matrix.MSCALE_X] * mv[Matrix.MSCALE_X] + mv[Matrix.MSKEW_Y] * mv[Matrix.MSKEW_Y])
    }

    // ------------------------------------------------------------------ 그리기

    private val bgPaint = Paint()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val checkerPaint = Paint().apply {
        val b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val p = Paint().apply { color = 0xFFD6D6D6.toInt() }
        c.drawRect(0f, 0f, 8f, 8f, p); c.drawRect(8f, 8f, 16f, 16f, p)
        shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x66000000 }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF29B6F6.toInt() }
    private val guideFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC29B6F6.toInt() }
    private val selLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF2979FF.toInt() }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFF4081.toInt() }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFF4081.toInt() }
    private val loupePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val loupeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }

    private var filterNow = true
    private var previewOpacity = 1f
    private var previewMode: BlendMode = BlendMode.SRC_OVER
    private var shapePreview = false

    private val override: (Canvas, Layer) -> Unit = { c, l ->
        val ts = transform
        val fp = filterPreview
        bmpPaint.isFilterBitmap = filterNow
        when {
            ts != null -> ts.draw(c)
            fp != null -> c.drawBitmap(fp, 0f, 0f, bmpPaint)
            else -> c.drawBitmap(l.bitmap, 0f, 0f, bmpPaint)
        }
        if (engine.active && !engine.isDirect) engine.drawPreview(c, l, filterNow)
        else if (shapePreview) engine.drawPreview(c, l, filterNow, previewOpacity, previewMode)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF3A3B40.toInt())
        val d = doc ?: return
        val s = viewScale()
        filterNow = s < 2f
        val w = d.width.toFloat()
        val h = d.height.toFloat()
        canvas.save()
        canvas.concat(viewM)
        borderPaint.strokeWidth = 2f / s
        canvas.drawRect(-1f / s, -1f / s, w + 1f / s, h + 1f / s, borderPaint)
        canvas.saveLayer(0f, 0f, w, h, null)
        if (d.bgVisible) {
            bgPaint.color = d.bgColor; canvas.drawRect(0f, 0f, w, h, bgPaint)
        } else canvas.drawRect(0f, 0f, w, h, checkerPaint)
        val needOverride = transform != null || filterPreview != null || (engine.active && !engine.isDirect) || shapePreview
        d.drawLayers(canvas, filterNow, if (needOverride) override else null)
        canvas.restore()

        // 선택 영역 표시
        d.selectionOverlay?.let {
            bmpPaint.isFilterBitmap = filterNow
            canvas.drawBitmap(it, 0f, 0f, bmpPaint)
        }
        if (selDragging) {
            selLinePaint.strokeWidth = 1.5f / s
            canvas.drawPath(selPath, selLinePaint)
        }
        drawGuides(canvas, s)
        transform?.let { drawTransformBox(canvas, it, s) }
        if (gradDragging) {
            guidePaint.strokeWidth = 2f / s
            canvas.drawLine(dragX0, dragY0, dragX1, dragY1, guidePaint)
            canvas.drawCircle(dragX0, dragY0, 6f / s, guideFill)
            canvas.drawCircle(dragX1, dragY1, 6f / s, guideFill)
        }
        canvas.restore()

        if (st == St.PICK) {
            val r = 46 * dens
            val cx = pickSX
            val cy = pickSY - 90 * dens
            loupePaint.color = pickColor
            canvas.drawCircle(cx, cy, r, loupePaint)
            loupeRing.strokeWidth = 4 * dens
            canvas.drawCircle(cx, cy, r, loupeRing)
            loupeRing.strokeWidth = 1.5f * dens
            loupeRing.color = Color.BLACK
            canvas.drawCircle(cx, cy, r + 2.5f * dens, loupeRing)
            loupeRing.color = Color.WHITE
        }
    }

    private fun guidesVisible() = tool.isPaint || tool == Tool.SHAPE

    private fun drawGuides(c: Canvas, s: Float) {
        if (!guidesVisible()) return
        val d = doc ?: return
        guidePaint.strokeWidth = 1.5f / s
        val hr = 9f / s
        if (engine.rulerOn) {
            val a = engine.rulerA; val b = engine.rulerB
            val dx = b.x - a.x; val dy = b.y - a.y
            val len = hypot(dx, dy).coerceAtLeast(1f)
            val ext = (d.width + d.height).toFloat()
            c.drawLine(a.x - dx / len * ext, a.y - dy / len * ext, b.x + dx / len * ext, b.y + dy / len * ext, guidePaint)
            c.drawCircle(a.x, a.y, hr, guideFill)
            c.drawCircle(b.x, b.y, hr, guideFill)
        }
        when (engine.symmetry) {
            Symmetry.MIRROR -> {
                val x = engine.symCenter.x
                c.drawLine(x, 0f, x, d.height.toFloat(), guidePaint)
                c.drawCircle(x, engine.symCenter.y, hr, guideFill)
            }
            Symmetry.RADIAL -> {
                val n = engine.symCount
                val cx = engine.symCenter.x; val cy = engine.symCenter.y
                val ext = (d.width + d.height).toFloat()
                for (k in 0 until n) {
                    val a = Math.PI * 2 * k / n - Math.PI / 2
                    c.drawLine(cx, cy, cx + (Math.cos(a) * ext).toFloat(), cy + (Math.sin(a) * ext).toFloat(), guidePaint)
                }
                c.drawCircle(cx, cy, hr, guideFill)
            }
            Symmetry.NONE -> {}
        }
    }

    private fun drawTransformBox(c: Canvas, ts: TransformSession, s: Float) {
        val p = ts.corners()
        boxPaint.strokeWidth = 2f / s
        val path = Path()
        path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[4], p[5]); path.lineTo(p[6], p[7]); path.close()
        c.drawPath(path, boxPaint)
        handleStroke.strokeWidth = 2f / s
        for (i in 0 until 4) {
            c.drawCircle(p[i * 2], p[i * 2 + 1], 10f / s, handlePaint)
            c.drawCircle(p[i * 2], p[i * 2 + 1], 10f / s, handleStroke)
        }
    }

    // ------------------------------------------------------------------ 터치

    private enum class St { NONE, TOOL, GESTURE, HANDLE, PICK, DONE }

    private var st = St.NONE
    private var downTime = 0L
    private var downSX = 0f
    private var downSY = 0f
    private var lastSX = 0f
    private var lastSY = 0f
    private var movedFar = false
    private var maxPointers = 0
    private var gestureMoved = false
    private val g0 = Matrix()
    private var gid0 = -1
    private var gid1 = -1
    private var gMidX = 0f
    private var gMidY = 0f
    private var gDist = 1f
    private var gAng = 0f
    private var handleIdx = -1
    private var pickColor = Color.BLACK
    private var pickSX = 0f
    private var pickSY = 0f

    private val longPress = Runnable {
        if (st == St.TOOL && !movedFar && (tool == Tool.BRUSH || tool == Tool.ERASER || tool == Tool.FILL)) {
            engine.cancel()
            st = St.PICK
            pickAtScreen(lastSX, lastSY)
            invalidate()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (doc == null || busy) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                maxPointers = 1
                downTime = e.eventTime
                downSX = e.x; downSY = e.y; lastSX = e.x; lastSY = e.y
                movedFar = false
                val tt = e.getToolType(0)
                engine.stylus = tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER
                handleIdx = hitHandle(e.x, e.y)
                if (handleIdx >= 0) {
                    st = St.HANDLE
                } else {
                    st = St.TOOL
                    val p = toDoc(e.x, e.y)
                    if (!toolDown(p[0], p[1], pressure(e, -1), e.x, e.y)) st = St.DONE
                    if (st == St.TOOL && (tool == Tool.BRUSH || tool == Tool.ERASER || tool == Tool.FILL)) {
                        postDelayed(longPress, 480)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = max(maxPointers, e.pointerCount)
                removeCallbacks(longPress)
                if (st == St.TOOL) {
                    if (e.eventTime - downTime < 350 || !movedFar) toolCancel() else toolUp()
                }
                if (st == St.PICK) listener?.onColorPicked(pickColor)
                startGesture(e, -1)
                st = St.GESTURE
                gestureMoved = false
            }
            MotionEvent.ACTION_MOVE -> {
                when (st) {
                    St.TOOL -> {
                        if (!movedFar && hypot(e.x - downSX, e.y - downSY) > slop) {
                            movedFar = true; removeCallbacks(longPress)
                        }
                        for (h in 0 until e.historySize) {
                            val p = toDoc(e.getHistoricalX(0, h), e.getHistoricalY(0, h))
                            toolMove(p[0], p[1], pressure(e, h), e.getHistoricalX(0, h), e.getHistoricalY(0, h))
                        }
                        val p = toDoc(e.x, e.y)
                        toolMove(p[0], p[1], pressure(e, -1), e.x, e.y)
                        lastSX = e.x; lastSY = e.y
                    }
                    St.PICK -> pickAtScreen(e.x, e.y)
                    St.HANDLE -> moveHandle(e.x, e.y)
                    St.GESTURE -> moveGesture(e)
                    else -> {}
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (st == St.GESTURE) {
                    if (e.pointerCount - 1 >= 2) startGesture(e, e.actionIndex)
                    else {
                        // 한 손가락 남음: 이동만 이어가지 않고 대기
                        gid0 = -1; gid1 = -1
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when (st) {
                    St.TOOL -> toolUp()
                    St.PICK -> {
                        listener?.onColorPicked(pickColor)
                    }
                    St.GESTURE -> {
                        if (!gestureMoved && e.eventTime - downTime < 400) {
                            if (maxPointers == 2) undo()
                            else if (maxPointers >= 3) redo()
                        }
                    }
                    St.HANDLE -> {}
                    else -> {}
                }
                st = St.NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (st == St.TOOL) toolCancel()
                st = St.NONE
            }
        }
        invalidate()
        return true
    }

    private fun pressure(e: MotionEvent, h: Int): Float {
        if (!engine.stylus) return 1f
        val p = if (h >= 0) e.getHistoricalPressure(0, h) else e.getPressure(0)
        return p.coerceIn(0.02f, 1f)
    }

    private fun startGesture(e: MotionEvent, exclude: Int) {
        var i0 = -1; var i1 = -1
        for (i in 0 until e.pointerCount) {
            if (i == exclude) continue
            if (i0 < 0) i0 = i else if (i1 < 0) i1 = i
        }
        if (i0 < 0 || i1 < 0) {
            gid0 = -1; gid1 = -1; return
        }
        gid0 = e.getPointerId(i0); gid1 = e.getPointerId(i1)
        val x0 = e.getX(i0); val y0 = e.getY(i0); val x1 = e.getX(i1); val y1 = e.getY(i1)
        gMidX = (x0 + x1) / 2; gMidY = (y0 + y1) / 2
        gDist = hypot(x1 - x0, y1 - y0).coerceAtLeast(1f)
        gAng = atan2(y1 - y0, x1 - x0)
        g0.set(viewM)
    }

    private fun moveGesture(e: MotionEvent) {
        if (gid0 < 0) return
        val i0 = e.findPointerIndex(gid0)
        val i1 = e.findPointerIndex(gid1)
        if (i0 < 0 || i1 < 0) return
        val x0 = e.getX(i0); val y0 = e.getY(i0); val x1 = e.getX(i1); val y1 = e.getY(i1)
        val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2
        val dist = hypot(x1 - x0, y1 - y0).coerceAtLeast(1f)
        val ang = atan2(y1 - y0, x1 - x0)
        var sc = dist / gDist
        var rot = Math.toDegrees((ang - gAng).toDouble()).toFloat()
        if (!gestureMoved) {
            if (hypot(mx - gMidX, my - gMidY) > slop * 1.5f || abs(sc - 1f) > 0.06f || abs(rot) > 6f) gestureMoved = true
            else return
        }
        // 확대 한계
        val cur = run { g0.getValues(mv); sqrt(mv[0] * mv[0] + mv[3] * mv[3]) }
        sc = (cur * sc).coerceIn(0.02f, 64f) / cur
        viewM.set(g0)
        viewM.postTranslate(-gMidX, -gMidY)
        viewM.postScale(sc, sc)
        // 회전 스냅 (0°/90° 근처)
        val baseRot = run { g0.getValues(mv); Math.toDegrees(atan2(mv[Matrix.MSKEW_Y].toDouble(), mv[Matrix.MSCALE_X].toDouble())).toFloat() }
        val total = baseRot + rot
        val nearest = Math.round(total / 90f) * 90f
        if (abs(total - nearest) < 4f) rot = nearest - baseRot
        viewM.postRotate(rot)
        viewM.postTranslate(mx, my)
        updateInv()
    }

    // ------------------------------------------------------------------ 자 손잡이

    private fun handlePoints(): List<Pair<Int, FloatArray>> {
        val out = ArrayList<Pair<Int, FloatArray>>()
        if (!guidesVisible()) return out
        if (engine.rulerOn) {
            out.add(0 to toScreen(engine.rulerA.x, engine.rulerA.y))
            out.add(1 to toScreen(engine.rulerB.x, engine.rulerB.y))
        }
        if (engine.symmetry != Symmetry.NONE) out.add(2 to toScreen(engine.symCenter.x, engine.symCenter.y))
        return out
    }

    private fun hitHandle(sx: Float, sy: Float): Int {
        val r = 26 * dens
        for ((i, p) in handlePoints()) if (hypot(p[0] - sx, p[1] - sy) < r) return i
        return -1
    }

    private fun moveHandle(sx: Float, sy: Float) {
        val p = toDoc(sx, sy)
        when (handleIdx) {
            0 -> engine.rulerA.set(p[0], p[1])
            1 -> engine.rulerB.set(p[0], p[1])
            2 -> engine.symCenter.set(p[0], p[1])
        }
    }

    // ------------------------------------------------------------------ 도구 분기

    private var dragX0 = 0f
    private var dragY0 = 0f
    private var dragX1 = 0f
    private var dragY1 = 0f
    private var gradDragging = false
    private var selDragging = false
    private val selPath = Path()

    private fun layerUsable(): Boolean {
        val d = doc ?: return false
        if (d.layers.isEmpty()) return false
        if (!d.activeLayer().visible) {
            listener?.onMessage("숨겨진 레이어에는 그릴 수 없습니다")
            return false
        }
        return true
    }

    /** false 를 반환하면 이번 터치는 더 처리하지 않음 */
    private fun toolDown(x: Float, y: Float, p: Float, sx: Float, sy: Float): Boolean {
        when (tool) {
            Tool.BRUSH, Tool.ERASER, Tool.SMUDGE, Tool.BLUR -> {
                if (!layerUsable()) return false
                engine.begin(x, y, p)
            }
            Tool.FILL -> {
                // 길게 누르면 스포이트가 되도록 손을 뗄 때 채운다
                dragX0 = x; dragY0 = y
            }
            Tool.PICKER -> {
                st = St.PICK; pickAtScreen(sx, sy)
            }
            Tool.HAND -> {}
            Tool.GRADIENT, Tool.SHAPE -> {
                if (!layerUsable()) return false
                dragX0 = x; dragY0 = y; dragX1 = x; dragY1 = y
                gradDragging = tool == Tool.GRADIENT
                previewOpacity = if (tool == Tool.GRADIENT) gradOpacity else engine.preset.opacity
                previewMode = if (doc!!.activeLayer().alphaLock) BlendMode.SRC_ATOP else BlendMode.SRC_OVER
                engine.clearStroke()
                shapePreview = true
            }
            Tool.TEXT -> {
                if (doc!!.layers.isNotEmpty()) listener?.onTextRequest(x, y)
                return false
            }
            Tool.SELECT_RECT, Tool.SELECT_LASSO -> {
                selPath.reset(); selPath.moveTo(x, y)
                dragX0 = x; dragY0 = y
                selDragging = true
            }
            Tool.SELECT_WAND -> {
                doWand(x, y); return false
            }
            Tool.TRANSFORM -> {
                if (transform == null) beginTransform()
                if (transform == null) return false
                transformDown(x, y, sx, sy)
            }
        }
        return true
    }

    private fun toolMove(x: Float, y: Float, p: Float, sx: Float, sy: Float) {
        when (tool) {
            Tool.BRUSH, Tool.ERASER, Tool.SMUDGE, Tool.BLUR -> engine.move(x, y, p)
            Tool.HAND -> {
                viewM.postTranslate(sx - lastSX, sy - lastSY); updateInv()
                lastSX = sx; lastSY = sy
            }
            Tool.GRADIENT -> {
                dragX1 = x; dragY1 = y; renderGradient()
            }
            Tool.SHAPE -> {
                dragX1 = x; dragY1 = y; renderShape()
            }
            Tool.SELECT_RECT -> {
                selPath.reset()
                selPath.addRect(min(dragX0, x), min(dragY0, y), max(dragX0, x), max(dragY0, y), Path.Direction.CW)
                dragX1 = x; dragY1 = y
            }
            Tool.SELECT_LASSO -> {
                selPath.lineTo(x, y); dragX1 = x; dragY1 = y
            }
            Tool.TRANSFORM -> transformMove(x, y)
            else -> {}
        }
    }

    private fun toolUp() {
        when (tool) {
            Tool.BRUSH, Tool.ERASER, Tool.SMUDGE, Tool.BLUR -> {
                engine.end(); listener?.onLayersChanged()
            }
            Tool.FILL -> doFill(dragX0, dragY0)
            Tool.GRADIENT, Tool.SHAPE -> {
                shapePreview = false; gradDragging = false
                if (movedFar) {
                    engine.commitStroke(previewOpacity, previewMode)
                    listener?.onLayersChanged()
                } else engine.clearStroke()
            }
            Tool.SELECT_RECT, Tool.SELECT_LASSO -> {
                selDragging = false
                finishSelectionPath()
            }
            else -> {}
        }
    }

    private fun toolCancel() {
        when (tool) {
            Tool.BRUSH, Tool.ERASER, Tool.SMUDGE, Tool.BLUR -> engine.cancel()
            Tool.GRADIENT, Tool.SHAPE -> {
                shapePreview = false; gradDragging = false; engine.clearStroke()
            }
            Tool.SELECT_RECT, Tool.SELECT_LASSO -> {
                selDragging = false; selPath.reset()
            }
            Tool.TRANSFORM -> transform?.let { it.m.set(tm0) }
            else -> {}
        }
    }

    // ------------------------------------------------------------------ 스포이트

    fun sampleColor(x: Float, y: Float): Int {
        val d = doc ?: return Color.BLACK
        val ix = floor(x).coerceIn(0f, d.width - 1f)
        val iy = floor(y).coerceIn(0f, d.height - 1f)
        val b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.translate(-ix, -iy)
        c.drawColor(if (d.bgVisible) d.bgColor else Color.WHITE)
        d.drawLayers(c, false, null)
        val col = b.getPixel(0, 0)
        b.recycle()
        return col or (0xFF shl 24)
    }

    private fun pickAtScreen(sx: Float, sy: Float) {
        val p = toDoc(sx, sy)
        pickColor = sampleColor(p[0], p[1])
        pickSX = sx; pickSY = sy
    }

    // ------------------------------------------------------------------ 채우기 / 자동선택

    private fun setBusy(b: Boolean) {
        busy = b; listener?.onBusy(b)
    }

    private fun doFill(x: Float, y: Float) {
        val d = doc ?: return
        if (!layerUsable()) return
        val ix = x.toInt(); val iy = y.toInt()
        if (ix < 0 || iy < 0 || ix >= d.width || iy >= d.height) return
        val layer = d.activeLayer()
        val ref = if (fillRefCanvas) d.composite(false) else layer.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val sel = d.selection?.let { Bmp.maskToBytes(it) }
        val color = engine.color
        val tol = fillTolerance * 255 / 100
        val gap = fillGap
        val expand = fillExpand
        val w = d.width; val h = d.height
        setBusy(true)
        Thread {
            val px = FloodFill.pixelsOf(ref)
            ref.recycle()
            var mask = FloodFill.computeMask(px, w, h, ix, iy, tol, gap)
            if (mask != null && expand > 0) mask = FloodFill.dilate(mask, w, h, expand)
            if (mask != null && sel != null) {
                for (i in mask.indices) if ((sel[i].toInt() and 0xFF) < 128) mask[i] = false
            }
            val res = mask?.let { FloodFill.maskToFill(it, w, h, color) }
            post {
                setBusy(false)
                if (res != null && doc === d && d.layers.contains(layer)) {
                    val (bmp, r) = res
                    val before = Bmp.crop(layer.bitmap, r)
                    val p = Paint().apply {
                        alpha = (fillOpacity * 255).toInt()
                        blendMode = if (layer.alphaLock) BlendMode.SRC_ATOP else BlendMode.SRC_OVER
                    }
                    Canvas(layer.bitmap).drawBitmap(bmp, r.left.toFloat(), r.top.toFloat(), p)
                    bmp.recycle()
                    layer.touch()
                    history.push(PixelAction.capture(layer, r, before))
                    listener?.onLayersChanged()
                }
                invalidate()
            }
        }.start()
    }

    private fun doWand(x: Float, y: Float) {
        val d = doc ?: return
        val ix = x.toInt(); val iy = y.toInt()
        if (ix < 0 || iy < 0 || ix >= d.width || iy >= d.height) return
        val ref = if (wandRefCanvas) d.composite(false) else d.activeLayer().bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val tol = wandTolerance * 255 / 100
        val w = d.width; val h = d.height
        setBusy(true)
        Thread {
            val px = FloodFill.pixelsOf(ref)
            ref.recycle()
            val mask = FloodFill.computeMask(px, w, h, ix, iy, tol, 0)
            val bmp = mask?.let { Bmp.boolsToMask(FloodFill.dilate(it, w, h, 1), w, h) }
            post {
                setBusy(false)
                if (bmp != null && doc === d) combineSelection(bmp)
                invalidate()
            }
        }.start()
    }

    // ------------------------------------------------------------------ 선택

    private fun finishSelectionPath() {
        val d = doc ?: return
        val b = RectF()
        if (tool == Tool.SELECT_LASSO) selPath.close()
        selPath.computeBounds(b, true)
        if (b.width() < 3 && b.height() < 3) {
            selPath.reset()
            if (selMode == SelMode.NEW && d.selection != null) deselect()
            return
        }
        val m = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ALPHA_8)
        Canvas(m).drawPath(selPath, Paint(Paint.ANTI_ALIAS_FLAG))
        selPath.reset()
        combineSelection(m)
    }

    private fun combineSelection(newMask: Bitmap) {
        val d = doc ?: return
        val old = d.selection
        val result: Bitmap = when {
            selMode == SelMode.NEW || old == null -> {
                if (selMode == SelMode.SUB) return
                newMask
            }
            selMode == SelMode.ADD -> old.copy(Bitmap.Config.ALPHA_8, true).also {
                Canvas(it).drawBitmap(newMask, 0f, 0f, null)
            }
            else -> old.copy(Bitmap.Config.ALPHA_8, true).also {
                Canvas(it).drawBitmap(newMask, 0f, 0f, Paints.dstOut)
            }
        }
        setSelection(result)
    }

    private fun setSelection(m: Bitmap?) {
        val d = doc ?: return
        val old = d.selection
        d.setSelection(m)
        history.push(SelectionAction(d, old, m))
        invalidate()
    }

    fun selectAll() {
        val d = doc ?: return
        val m = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ALPHA_8)
        m.eraseColor(Color.BLACK)
        setSelection(m)
    }

    fun deselect() {
        if (doc?.selection != null) setSelection(null)
    }

    fun invertSelection() {
        val d = doc ?: return
        val old = d.selection ?: return selectAll()
        val m = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ALPHA_8)
        m.eraseColor(Color.BLACK)
        Canvas(m).drawBitmap(old, 0f, 0f, Paints.dstOut)
        setSelection(m)
    }

    fun selectLayerOpaque() {
        val d = doc ?: return
        setSelection(d.activeLayer().bitmap.extractAlpha())
    }

    /** 선택 영역(없으면 레이어 전체)을 지우기 */
    fun clearSelectionArea() {
        val d = doc ?: return
        val l = d.activeLayer()
        val full = Rect(0, 0, d.width, d.height)
        val before = Bmp.crop(l.bitmap, full)
        val sel = d.selection
        if (sel != null) Canvas(l.bitmap).drawBitmap(sel, 0f, 0f, Paints.dstOut) else l.bitmap.eraseColor(0)
        l.touch()
        history.push(PixelAction.capture(l, full, before))
        changed()
    }

    /** 선택 영역(없으면 레이어 전체)을 현재 색으로 채우기 */
    fun fillSelectionArea() {
        val d = doc ?: return
        val l = d.activeLayer()
        val full = Rect(0, 0, d.width, d.height)
        val before = Bmp.crop(l.bitmap, full)
        val c = Canvas(l.bitmap)
        val sel = d.selection
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            color = engine.color or (0xFF shl 24)
            blendMode = if (l.alphaLock) BlendMode.SRC_ATOP else BlendMode.SRC_OVER
        }
        if (sel != null) c.drawBitmap(sel, 0f, 0f, p) else c.drawRect(0f, 0f, d.width.toFloat(), d.height.toFloat(), p)
        l.touch()
        history.push(PixelAction.capture(l, full, before))
        changed()
    }

    /** 선택 영역 내용을 새 레이어로 복사 */
    fun copySelectionToLayer(cut: Boolean) {
        val d = doc ?: return
        val sel = d.selection ?: run { listener?.onMessage("선택 영역이 없습니다"); return }
        val src = d.activeLayer()
        val actions = ArrayList<Action>()
        val beforeList = ArrayList(d.layers); val ba = d.active
        val nl = Layer(d.newBitmap(), src.name + " 복사")
        val c = Canvas(nl.bitmap)
        c.drawBitmap(src.bitmap, 0f, 0f, null)
        c.drawBitmap(sel, 0f, 0f, Paints.dstIn)
        if (cut) {
            val full = Rect(0, 0, d.width, d.height)
            val before = Bmp.crop(src.bitmap, full)
            Canvas(src.bitmap).drawBitmap(sel, 0f, 0f, Paints.dstOut)
            src.touch()
            actions.add(PixelAction.capture(src, full, before))
        }
        d.layers.add(d.active + 1, nl); d.active += 1
        actions.add(StructAction(d, beforeList, ba, ArrayList(d.layers), d.active))
        history.push(CompoundAction(actions))
        changed()
    }

    // ------------------------------------------------------------------ 그라데이션 / 도형

    private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    private fun renderGradient() {
        val d = doc ?: return
        engine.clearStroke()
        val c0 = engine.color or (0xFF shl 24)
        val c1 = engine.color and 0x00FFFFFF
        val dist = hypot(dragX1 - dragX0, dragY1 - dragY0)
        if (dist < 1f) return
        gradPaint.shader = if (gradRadial) RadialGradient(dragX0, dragY0, dist, c0, c1, Shader.TileMode.CLAMP)
        else LinearGradient(dragX0, dragY0, dragX1, dragY1, c0, c1, Shader.TileMode.CLAMP)
        engine.strokeCanvas().drawRect(0f, 0f, d.width.toFloat(), d.height.toFloat(), gradPaint)
        engine.dirty.set(0f, 0f, d.width.toFloat(), d.height.toFloat())
    }

    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    private fun renderShape() {
        engine.clearStroke()
        val sw = engine.preset.size
        shapePaint.color = engine.color or (0xFF shl 24)
        shapePaint.strokeWidth = sw
        shapePaint.style = if (shapeFill && shapeKind != ShapeKind.LINE) Paint.Style.FILL else Paint.Style.STROKE
        val c = engine.strokeCanvas()
        val r = RectF(min(dragX0, dragX1), min(dragY0, dragY1), max(dragX0, dragX1), max(dragY0, dragY1))
        when (shapeKind) {
            ShapeKind.LINE -> c.drawLine(dragX0, dragY0, dragX1, dragY1, shapePaint)
            ShapeKind.RECT -> c.drawRect(r, shapePaint)
            ShapeKind.ELLIPSE -> c.drawOval(r, shapePaint)
        }
        engine.dirty.set(r.left - sw, r.top - sw, r.right + sw, r.bottom + sw)
    }

    // ------------------------------------------------------------------ 변형

    private val tm0 = Matrix()
    private var tMode = 0
    private var tStartX = 0f
    private var tStartY = 0f
    private var tCx = 0f
    private var tCy = 0f
    private var tV0x = 0f
    private var tV0y = 0f

    fun beginTransform() {
        if (transform != null) return
        val d = doc ?: return
        if (!layerUsable()) return
        transform = TransformSession(d, d.activeLayer())
        invalidate()
    }

    fun commitTransform() {
        val ts = transform ?: return
        val d = doc ?: return
        transform = null
        if (ts.m.isIdentity) {
            ts.recycle(); invalidate(); return
        }
        val a = ts.commit()
        val oldSel = d.selection
        if (oldSel != null) {
            d.setSelection(null)
            history.push(CompoundAction(listOf(a, SelectionAction(d, oldSel, null))))
        } else history.push(a)
        changed()
    }

    fun cancelTransform() {
        transform?.recycle()
        transform = null
        invalidate()
    }

    fun transformFlip(horizontal: Boolean) {
        val ts = transform ?: return
        val c = ts.center()
        if (horizontal) ts.m.postScale(-1f, 1f, c[0], c[1]) else ts.m.postScale(1f, -1f, c[0], c[1])
        invalidate()
    }

    fun transformRotate90() {
        val ts = transform ?: return
        val c = ts.center()
        ts.m.postRotate(90f, c[0], c[1]); invalidate()
    }

    fun transformFitCanvas() {
        val ts = transform ?: return
        val d = doc ?: return
        val b = ts.box
        val s = min(d.width / b.width(), d.height / b.height())
        ts.m.reset()
        ts.m.postTranslate(-b.centerX(), -b.centerY())
        ts.m.postScale(s, s)
        ts.m.postTranslate(d.width / 2f, d.height / 2f)
        invalidate()
    }

    private fun transformDown(x: Float, y: Float, sx: Float, sy: Float) {
        val ts = transform ?: return
        tm0.set(ts.m)
        tStartX = x; tStartY = y
        val c = ts.center()
        tCx = c[0]; tCy = c[1]
        tV0x = x - tCx; tV0y = y - tCy
        val corners = ts.corners()
        val r = 30 * dens
        tMode = 3
        for (i in 0 until 4) {
            val p = toScreen(corners[i * 2], corners[i * 2 + 1])
            if (hypot(p[0] - sx, p[1] - sy) < r) {
                tMode = 2; return
            }
        }
        if (ts.contains(x, y)) tMode = 1
    }

    private fun transformMove(x: Float, y: Float) {
        val ts = transform ?: return
        ts.m.set(tm0)
        when (tMode) {
            1 -> ts.m.postTranslate(x - tStartX, y - tStartY)
            2, 3 -> {
                val vx = x - tCx; val vy = y - tCy
                val a = Math.toDegrees((atan2(vy, vx) - atan2(tV0y, tV0x)).toDouble()).toFloat()
                if (tMode == 2) {
                    val s = (hypot(vx, vy) / hypot(tV0x, tV0y).coerceAtLeast(1f)).coerceIn(0.01f, 100f)
                    ts.m.postScale(s, s, tCx, tCy)
                }
                ts.m.postRotate(a, tCx, tCy)
            }
        }
    }

    // ------------------------------------------------------------------ 텍스트

    fun addText(text: String, x: Float, y: Float, size: Float, bold: Boolean, vertical: Boolean) {
        val d = doc ?: return
        if (text.isBlank()) return
        val before = ArrayList(d.layers); val ba = d.active
        val l = d.addLayer("텍스트: " + text.replace('\n', ' ').take(12))
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = engine.color or (0xFF shl 24)
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val c = Canvas(l.bitmap)
        if (!vertical) {
            val maxW = text.split('\n').maxOf { paint.measureText(it) }
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, ceil(maxW).toInt().coerceAtLeast(1) + 2)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build()
            c.save(); c.translate(x, y); layout.draw(c); c.restore()
        } else {
            var colX = x
            for (line in text.split('\n')) {
                var cy = y + size
                var i = 0
                while (i < line.length) {
                    val cp = line.codePointAt(i)
                    val s = String(Character.toChars(cp))
                    val w = paint.measureText(s)
                    c.drawText(s, colX - w / 2f, cy, paint)
                    cy += size * 1.08f
                    i += Character.charCount(cp)
                }
                colX -= size * 1.25f
            }
        }
        l.touch()
        history.push(StructAction(d, before, ba, ArrayList(d.layers), d.active))
        changed()
    }

    // ------------------------------------------------------------------ 레이어 조작

    fun changed() {
        listener?.onLayersChanged()
        invalidate()
    }

    private inline fun structChange(block: (Document) -> Unit) {
        val d = doc ?: return
        commitTransform()
        val before = ArrayList(d.layers); val ba = d.active
        block(d)
        history.push(StructAction(d, before, ba, ArrayList(d.layers), d.active))
        changed()
    }

    fun addLayer() = structChange { it.addLayer(it.nextLayerName()) }

    fun duplicateLayer() = structChange { d ->
        val src = d.activeLayer()
        val nl = Layer(src.bitmap.copy(Bitmap.Config.ARGB_8888, true), src.name + " 복사")
        nl.applyProps(src.props().copy(name = src.name + " 복사"))
        d.layers.add(d.active + 1, nl); d.active += 1
    }

    fun deleteLayer() {
        val d = doc ?: return
        if (d.layers.size <= 1) {
            listener?.onMessage("마지막 레이어는 삭제할 수 없습니다"); return
        }
        structChange { it.layers.removeAt(it.active); it.active = (it.active - 1).coerceAtLeast(0) }
    }

    fun moveLayer(up: Boolean) {
        val d = doc ?: return
        val i = d.active
        val j = if (up) i + 1 else i - 1
        if (j < 0 || j >= d.layers.size) return
        structChange { it.layers.add(j, it.layers.removeAt(i)); it.active = j }
    }

    fun selectLayer(i: Int) {
        val d = doc ?: return
        if (i == d.active) return
        commitTransform()
        filterPreview = null
        d.active = i
        changed()
    }

    fun mergeDown() {
        val d = doc ?: return
        val i = d.active
        if (i <= 0) {
            listener?.onMessage("아래에 레이어가 없습니다"); return
        }
        commitTransform()
        val upper = d.layers[i]
        val lower = d.layers[i - 1]
        val full = Rect(0, 0, d.width, d.height)
        val before = Bmp.crop(lower.bitmap, full)
        val src = if (upper.clipping) upper.bitmap.copy(Bitmap.Config.ARGB_8888, true).also {
            Canvas(it).drawBitmap(lower.bitmap, 0f, 0f, Paints.dstIn)
        } else upper.bitmap
        val p = Paint().apply {
            alpha = (upper.opacity * 255).toInt(); blendMode = upper.blend
        }
        if (upper.visible) {
            val c = Canvas(lower.bitmap)
            // 블렌드 모드가 아래 레이어의 투명 부분을 망치지 않도록 SRC_ATOP 계열 처리
            if (upper.blend == BlendMode.SRC_OVER) c.drawBitmap(src, 0f, 0f, p)
            else {
                val tmp = lower.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                Canvas(tmp).drawBitmap(src, 0f, 0f, p)
                // 아래 레이어가 투명한 곳은 위 레이어 원색 그대로
                val outside = src.copy(Bitmap.Config.ARGB_8888, true)
                Canvas(outside).drawBitmap(lower.bitmap, 0f, 0f, Paints.dstOut)
                Canvas(tmp).drawBitmap(lower.bitmap, 0f, 0f, Paints.dstIn)
                c.drawColor(0, PorterDuff.Mode.CLEAR)
                c.drawBitmap(tmp, 0f, 0f, null)
                c.drawBitmap(outside, 0f, 0f, Paint().apply { alpha = p.alpha })
                tmp.recycle(); outside.recycle()
            }
        }
        if (src !== upper.bitmap) src.recycle()
        lower.touch()
        val pix = PixelAction.capture(lower, full, before)
        val bl = ArrayList(d.layers); val ba = d.active
        d.layers.removeAt(i); d.active = i - 1
        history.push(CompoundAction(listOf(pix, StructAction(d, bl, ba, ArrayList(d.layers), d.active))))
        changed()
    }

    fun commitProps(layer: Layer, before: LayerProps) {
        val after = layer.props()
        if (after != before) history.push(PropAction(layer, before, after))
        changed()
    }

    fun flipLayer(horizontal: Boolean) {
        val d = doc ?: return
        val l = d.activeLayer()
        val full = Rect(0, 0, d.width, d.height)
        val before = Bmp.crop(l.bitmap, full)
        flipBitmap(l.bitmap, horizontal)
        l.touch()
        history.push(PixelAction.capture(l, full, before))
        changed()
    }

    private fun flipBitmap(b: Bitmap, horizontal: Boolean) {
        val tmp = b.copy(Bitmap.Config.ARGB_8888, false)
        val c = Canvas(b)
        c.drawColor(0, PorterDuff.Mode.CLEAR)
        if (horizontal) c.scale(-1f, 1f, b.width / 2f, b.height / 2f) else c.scale(1f, -1f, b.width / 2f, b.height / 2f)
        c.drawBitmap(tmp, 0f, 0f, null)
        tmp.recycle()
    }

    fun flipCanvas(horizontal: Boolean) {
        val d = doc ?: return
        commitTransform()
        val op = {
            for (l in d.layers) {
                flipBitmap(l.bitmap, horizontal); l.touch()
            }
        }
        if (d.selection != null) setSelection(null)
        op()
        history.push(FuncAction(op, op))
        changed()
    }

    fun clearLayer() {
        val d = doc ?: return
        val l = d.activeLayer()
        val full = Rect(0, 0, d.width, d.height)
        val before = Bmp.crop(l.bitmap, full)
        l.bitmap.eraseColor(0); l.touch()
        history.push(PixelAction.capture(l, full, before))
        changed()
    }

    fun importImage(src: Bitmap) {
        val d = doc ?: return
        structChange { dd ->
            val l = dd.addLayer("이미지")
            val s = min(1f, min(dd.width / src.width.toFloat(), dd.height / src.height.toFloat()))
            val w = src.width * s; val h = src.height * s
            val r = RectF((dd.width - w) / 2f, (dd.height - h) / 2f, (dd.width + w) / 2f, (dd.height + h) / 2f)
            Canvas(l.bitmap).drawBitmap(src, null, r, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            l.touch()
        }
        if (d.layers.isNotEmpty()) invalidate()
    }

    /** 필터 결과를 활성 레이어에 적용 */
    fun applyFilterResult(result: Bitmap) {
        val d = doc ?: return
        val l = d.activeLayer()
        val full = Rect(0, 0, d.width, d.height)
        val before = Bmp.crop(l.bitmap, full)
        val merged = Bmp.maskBlend(l.bitmap, result, d.selection)
        val c = Canvas(l.bitmap)
        if (l.alphaLock) {
            // 투명도 유지
            val keep = merged.copy(Bitmap.Config.ARGB_8888, true)
            Canvas(keep).drawBitmap(l.bitmap, 0f, 0f, Paints.dstIn)
            c.drawBitmap(keep, 0f, 0f, Paint().apply { blendMode = BlendMode.SRC_ATOP })
            keep.recycle()
        } else {
            c.drawBitmap(merged, 0f, 0f, Paints.src)
        }
        if (merged !== result) merged.recycle()
        l.touch()
        filterPreview = null
        history.push(PixelAction.capture(l, full, before))
        changed()
    }

    // ------------------------------------------------------------------ 실행취소

    fun undo() {
        if (transform != null) {
            cancelTransform(); return
        }
        if (engine.active) return
        if (history.undo()) changed() else listener?.onMessage("더 이상 되돌릴 수 없습니다")
    }

    fun redo() {
        if (transform != null || engine.active) return
        if (history.redo()) changed()
    }
}

/** 변형 도구 세션: 레이어(또는 선택 영역)를 떠서 행렬로 변형 */
class TransformSession(private val doc: Document, private val layer: Layer) {
    val floating: Bitmap
    private val base: Bitmap?
    val m = Matrix()
    val box: RectF
    private val fp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    init {
        val sel = doc.selection
        val fl: Bitmap = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        var bs: Bitmap? = null
        if (sel != null) {
            Canvas(fl).drawBitmap(sel, 0f, 0f, Paints.dstIn)
            val b2: Bitmap = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
            Canvas(b2).drawBitmap(sel, 0f, 0f, Paints.dstOut)
            bs = b2
        }
        floating = fl
        base = bs
        val r = Bmp.contentBounds(fl) ?: Rect(0, 0, doc.width, doc.height)
        box = RectF(r)
    }

    fun draw(c: Canvas) {
        base?.let { c.drawBitmap(it, 0f, 0f, null) }
        c.save()
        c.concat(m)
        c.drawBitmap(floating, 0f, 0f, fp)
        c.restore()
    }

    fun corners(): FloatArray {
        val p = floatArrayOf(box.left, box.top, box.right, box.top, box.right, box.bottom, box.left, box.bottom)
        m.mapPoints(p)
        return p
    }

    fun center(): FloatArray {
        val p = floatArrayOf(box.centerX(), box.centerY())
        m.mapPoints(p)
        return p
    }

    fun contains(x: Float, y: Float): Boolean {
        val inv = Matrix()
        if (!m.invert(inv)) return false
        val p = floatArrayOf(x, y)
        inv.mapPoints(p)
        return box.contains(p[0], p[1])
    }

    fun commit(): Action {
        val full = Rect(0, 0, doc.width, doc.height)
        val before = Bmp.crop(layer.bitmap, full)
        val c = Canvas(layer.bitmap)
        c.drawColor(0, PorterDuff.Mode.CLEAR)
        draw(c)
        layer.touch()
        recycle()
        return PixelAction.capture(layer, full, before)
    }

    fun recycle() {
        floating.recycle(); base?.recycle()
    }
}
