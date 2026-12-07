package com.artcanvas.app

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

const val C_BG = 0xFF1E1F23.toInt()
const val C_BAR = 0xFF2B2D33.toInt()
const val C_PANEL = 0xF0303238.toInt()
const val C_ITEM = 0xFF3A3D45.toInt()
const val C_ITEM_SEL = 0xFF2F5D8C.toInt()
const val C_TEXT = 0xFFEDEDED.toInt()
const val C_SUB = 0xFFA8A8B0.toInt()
const val C_ACCENT = 0xFF3DA9FC.toInt()

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun roundRect(color: Int, radius: Float, strokeW: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (strokeW > 0) setStroke(strokeW, strokeColor)
    }

fun Context.selectableBg(borderless: Boolean = false): Drawable? {
    val tv = TypedValue()
    theme.resolveAttribute(
        if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground,
        tv, true
    )
    return getDrawable(tv.resourceId)
}

fun Context.label(text: String, size: Float = 14f, color: Int = C_TEXT, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

fun Context.iconButton(res: Int, sizeDp: Int = 44, onClick: (View) -> Unit): ImageButton =
    ImageButton(this).apply {
        setImageResource(res)
        background = selectableBg(true)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        setOnClickListener { onClick(it) }
    }

fun Context.textButton(text: String, onClick: (View) -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(C_TEXT)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = roundRect(C_ITEM, dpf(8f))
        setOnClickListener { onClick(it) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(3), dp(3), dp(3), dp(3))
        }
    }

/** 선택 상태를 표시할 수 있는 칩 버튼 */
fun Context.chip(text: String, selected: Boolean, onClick: (View) -> Unit): TextView =
    textButton(text, onClick).apply {
        background = roundRect(if (selected) C_ITEM_SEL else C_ITEM, dpf(16f), if (selected) dp(1) else 0, C_ACCENT)
        setPadding(dp(12), dp(6), dp(12), dp(6))
    }

fun Context.vbox(padDp: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
}

fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun Context.checkRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit): CheckBox =
    CheckBox(this).apply {
        this.text = text
        setTextColor(C_TEXT)
        isChecked = checked
        buttonTintList = ColorStateList.valueOf(C_ACCENT)
        setOnCheckedChangeListener { _, b -> onChange(b) }
    }

/**
 * 제목 + 슬라이더 + 값 표시 한 줄.
 * onChange(value, fromUser) / onEnd(value): 손을 뗄 때
 */
fun Context.sliderRow(
    title: String, min: Int, max: Int, value: Int,
    fmt: (Int) -> String = { it.toString() },
    onStart: (() -> Unit)? = null,
    onEnd: ((Int) -> Unit)? = null,
    onChange: (Int) -> Unit
): LinearLayout {
    val row = hbox()
    row.setPadding(0, dp(2), 0, dp(2))
    val t = label(title, 13f, C_SUB)
    t.layoutParams = LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT)
    val v = label(fmt(value), 13f)
    v.gravity = Gravity.END
    v.layoutParams = LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT)
    val sb = SeekBar(this)
    sb.min = min
    sb.max = max
    sb.progress = value
    sb.progressTintList = ColorStateList.valueOf(C_ACCENT)
    sb.thumbTintList = ColorStateList.valueOf(C_ACCENT)
    sb.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
            v.text = fmt(p)
            if (fromUser) onChange(p)
        }

        override fun onStartTrackingTouch(s: SeekBar?) {
            onStart?.invoke()
        }

        override fun onStopTrackingTouch(s: SeekBar?) {
            onEnd?.invoke(s?.progress ?: 0)
        }
    })
    row.addView(t); row.addView(sb); row.addView(v)
    return row
}

fun Context.dialog(): AlertDialog.Builder = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

fun Context.sectionTitle(text: String): TextView = label(text, 12f, C_ACCENT, true).apply {
    setPadding(0, dp(10), 0, dp(4))
}

object Checker {
    private var shaderBmp: Bitmap? = null
    fun paint(cell: Int): Paint {
        val b = shaderBmp ?: Bitmap.createBitmap(cell * 2, cell * 2, Bitmap.Config.ARGB_8888).also {
            val c = Canvas(it)
            c.drawColor(Color.WHITE)
            val p = Paint().apply { color = 0xFFD0D0D0.toInt() }
            c.drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), p)
            c.drawRect(cell.toFloat(), cell.toFloat(), cell * 2f, cell * 2f, p)
            shaderBmp = it
        }
        return Paint().apply { shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    }

    /** 체크무늬 위에 이미지를 얹은 썸네일 */
    fun onChecker(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawRect(0f, 0f, src.width.toFloat(), src.height.toFloat(), paint(6))
        c.drawBitmap(src, 0f, 0f, null)
        return out
    }
}

/** ibisPaint 처럼 화면 왼쪽에 붙는 세로 슬라이더 */
class VerticalSlider(ctx: Context, private val caption: String) : View(ctx) {
    var value = 0.5f
        set(v) {
            field = v.coerceIn(0f, 1f); invalidate()
        }
    var text: String = ""
        set(v) {
            field = v; invalidate()
        }
    var onChange: ((Float) -> Unit)? = null
    var onRelease: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88000000.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C_ACCENT }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 10f * d; textAlign = Paint.Align.CENTER
        setShadowLayer(3f * d, 0f, 0f, Color.BLACK)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val top = 26f * d
        val bottom = height - 18f * d
        val cx = w / 2
        val tw = 6f * d
        c.drawRoundRect(cx - tw / 2, top, cx + tw / 2, bottom, tw / 2, tw / 2, track)
        val y = bottom - (bottom - top) * value
        c.drawRoundRect(cx - tw / 2, y, cx + tw / 2, bottom, tw / 2, tw / 2, fill)
        c.drawCircle(cx, y, 9f * d, knob)
        c.drawText(text, cx, 14f * d, tp)
        c.drawText(caption, cx, height - 4f * d, tp)
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val top = 26f * d
        val bottom = height - 18f * d
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                value = ((bottom - e.y) / (bottom - top))
                onChange?.invoke(value)
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> onRelease?.invoke()
        }
        return true
    }
}
