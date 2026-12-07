package com.artcanvas.app

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** 색상환 대신 ibisPaint 의 "박스" 모드에 해당하는 SV 사각형 + 색조 막대 */
class ColorPickerView(ctx: Context) : View(ctx) {
    private val hsv = floatArrayOf(0f, 0f, 0f)
    var onChange: ((Int) -> Unit)? = null
    private val d = resources.displayMetrics.density
    private val svRect = RectF()
    private val hueRect = RectF()
    private val svPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val huePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.WHITE }
    private val ring2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1 * d; color = Color.BLACK }
    private var dragging = 0
    private var lastHue = -1f

    var color: Int
        get() = Color.HSVToColor(hsv)
        set(v) {
            Color.colorToHSV(v, hsv); invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (w * 0.78f).toInt().coerceAtMost((300 * d).toInt())
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val pad = 8 * d
        val hueW = 30 * d
        svRect.set(pad, pad, w - hueW - pad * 3, h - pad)
        hueRect.set(w - hueW - pad, pad, w - pad, h - pad)
        val colors = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
        huePaint.shader = LinearGradient(0f, hueRect.top, 0f, hueRect.bottom, colors, null, Shader.TileMode.CLAMP)
        lastHue = -1f
    }

    override fun onDraw(c: Canvas) {
        if (lastHue != hsv[0]) {
            val pure = Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f))
            val sat = LinearGradient(svRect.left, 0f, svRect.right, 0f, Color.WHITE, pure, Shader.TileMode.CLAMP)
            val v = LinearGradient(0f, svRect.top, 0f, svRect.bottom, Color.WHITE, Color.BLACK, Shader.TileMode.CLAMP)
            svPaint.shader = ComposeShader(sat, v, PorterDuff.Mode.MULTIPLY)
            lastHue = hsv[0]
        }
        c.drawRoundRect(svRect, 6 * d, 6 * d, svPaint)
        c.drawRoundRect(hueRect, 6 * d, 6 * d, huePaint)
        val sx = svRect.left + hsv[1] * svRect.width()
        val sy = svRect.top + (1 - hsv[2]) * svRect.height()
        c.drawCircle(sx, sy, 9 * d, ring); c.drawCircle(sx, sy, 10.5f * d, ring2)
        val hy = hueRect.top + hsv[0] / 360f * hueRect.height()
        c.drawRect(hueRect.left - 3 * d, hy - 3 * d, hueRect.right + 3 * d, hy + 3 * d, ring)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = if (e.x >= hueRect.left - 10 * d) 2 else 1
                update(e)
            }
            MotionEvent.ACTION_MOVE -> update(e)
        }
        return true
    }

    private fun update(e: MotionEvent) {
        if (dragging == 1) {
            hsv[1] = ((e.x - svRect.left) / svRect.width()).coerceIn(0f, 1f)
            hsv[2] = 1f - ((e.y - svRect.top) / svRect.height()).coerceIn(0f, 1f)
        } else {
            hsv[0] = (((e.y - hueRect.top) / hueRect.height()).coerceIn(0f, 1f) * 360f).coerceAtMost(359.9f)
        }
        invalidate()
        onChange?.invoke(color)
    }
}

object ColorStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("colors", Context.MODE_PRIVATE)

    fun recent(ctx: Context): MutableList<Int> = load(ctx, "recent", listOf(Color.BLACK, Color.WHITE, 0xFFE53935.toInt(), 0xFF1E88E5.toInt()))
    fun palette(ctx: Context): MutableList<Int> = load(ctx, "palette", listOf(
        0xFF000000.toInt(), 0xFF555555.toInt(), 0xFFAAAAAA.toInt(), 0xFFFFFFFF.toInt(),
        0xFFFFE0CC.toInt(), 0xFFF5C6A5.toInt(), 0xFFD9967A.toInt(), 0xFF8D5524.toInt(),
        0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(),
        0xFF00ACC1.toInt(), 0xFF1E88E5.toInt(), 0xFF5E35B1.toInt(), 0xFFD81B60.toInt()
    ))

    private fun load(ctx: Context, key: String, def: List<Int>): MutableList<Int> {
        val s = prefs(ctx).getString(key, null) ?: return def.toMutableList()
        return s.split(',').mapNotNull { it.toLongOrNull()?.toInt() }.toMutableList()
    }

    fun save(ctx: Context, key: String, list: List<Int>) {
        prefs(ctx).edit().putString(key, list.joinToString(",") { (it.toLong() and 0xFFFFFFFFL).toString() }).apply()
    }

    fun pushRecent(ctx: Context, c: Int) {
        val r = recent(ctx)
        r.remove(c); r.add(0, c)
        while (r.size > 14) r.removeAt(r.size - 1)
        save(ctx, "recent", r)
    }
}

object ColorDialog {
    fun show(act: Activity, initial: Int, onPick: (Int) -> Unit) {
        val root = act.vbox(12)
        val picker = ColorPickerView(act)
        picker.color = initial
        root.addView(picker, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val row = act.hbox()
        val oldV = View(act).apply { background = roundRect(initial, act.dpf(6f)) }
        val newV = View(act).apply { background = roundRect(initial, act.dpf(6f)) }
        row.addView(oldV, LinearLayout.LayoutParams(act.dp(40), act.dp(32)))
        row.addView(act.label(" → ", 16f))
        row.addView(newV, LinearLayout.LayoutParams(act.dp(40), act.dp(32)))
        val hex = EditText(act).apply {
            setTextColor(C_TEXT); textSize = 15f
            filters = arrayOf(InputFilter.LengthFilter(7))
            setSingleLine()
            setText(String.format("#%06X", initial and 0xFFFFFF))
        }
        row.addView(hex, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = act.dp(12) })
        root.addView(row)

        var current = initial or (0xFF shl 24)
        var internal = false
        fun setCurrent(c: Int, fromHex: Boolean) {
            current = c or (0xFF shl 24)
            newV.background = roundRect(current, act.dpf(6f))
            if (!fromHex) {
                internal = true
                hex.setText(String.format("#%06X", current and 0xFFFFFF))
                internal = false
            }
        }
        picker.onChange = { setCurrent(it, false) }
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (internal) return
                val t = s?.toString()?.trim()?.removePrefix("#") ?: return
                if (t.length == 6) {
                    val v = t.toLongOrNull(16) ?: return
                    val c = v.toInt() or (0xFF shl 24)
                    picker.color = c
                    setCurrent(c, true)
                }
            }
        })

        fun swatchRow(title: String, colors: List<Int>, onLong: ((Int) -> Unit)?, extra: View?): View {
            val box = act.vbox()
            box.addView(act.sectionTitle(title))
            val hs = HorizontalScrollView(act)
            val line = act.hbox()
            for (c in colors) {
                val v = View(act)
                v.background = roundRect(c, act.dpf(16f), act.dp(1), 0x55FFFFFF)
                v.setOnClickListener { picker.color = c; setCurrent(c, false) }
                if (onLong != null) v.setOnLongClickListener { onLong(c); true }
                line.addView(v, LinearLayout.LayoutParams(act.dp(32), act.dp(32)).apply { setMargins(act.dp(3), 0, act.dp(3), 0) })
            }
            if (extra != null) line.addView(extra)
            hs.addView(line)
            box.addView(hs)
            return box
        }

        root.addView(swatchRow("최근 사용한 색", ColorStore.recent(act), null, null))
        val palette = ColorStore.palette(act)
        val paletteHolder = act.vbox()
        lateinit var rebuild: () -> Unit
        rebuild = {
            paletteHolder.removeAllViews()
            val add = TextView(act).apply {
                text = "+"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(C_TEXT)
                background = roundRect(C_ITEM, act.dpf(16f))
                layoutParams = LinearLayout.LayoutParams(act.dp(32), act.dp(32)).apply { setMargins(act.dp(3), 0, act.dp(3), 0) }
                setOnClickListener {
                    palette.add(current); ColorStore.save(act, "palette", palette); rebuild()
                }
            }
            paletteHolder.addView(swatchRow("팔레트 (+ 추가, 길게 눌러 삭제)", palette, { c ->
                palette.remove(c); ColorStore.save(act, "palette", palette); rebuild()
            }, add))
        }
        rebuild()
        root.addView(paletteHolder)

        val sv = android.widget.ScrollView(act)
        sv.addView(root)
        act.dialog()
            .setView(sv)
            .setPositiveButton("확인") { _, _ ->
                ColorStore.pushRecent(act, current)
                onPick(current)
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
