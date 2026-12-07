package com.artcanvas.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.pow
import kotlin.math.sqrt

class MainActivity : Activity(), CanvasView.Listener {

    private lateinit var cv: CanvasView
    private lateinit var prefs: SharedPreferences
    private var projectId = ""
    private var loaded = false

    private lateinit var optionBar: LinearLayout
    private lateinit var optionScroll: HorizontalScrollView
    private lateinit var toolBtn: ImageButton
    private lateinit var brushBtn: ImageButton
    private lateinit var colorSwatch: View
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private lateinit var sizeSlider: VerticalSlider
    private lateinit var alphaSlider: VerticalSlider
    private lateinit var sliderCol: LinearLayout
    private lateinit var sheetHost: FrameLayout
    private lateinit var busyView: ProgressBar

    private var sheetKind = ""
    private val currentPreset = HashMap<ToolCat, BrushPreset>()
    private val thumbCache = HashMap<String, Pair<Int, Bitmap>>()

    private val topH get() = dp(48)
    private val optH get() = dp(44)
    private val bottomH get() = dp(56)

    private val reqImport = 21

    // ================================================================== 생명주기

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        projectId = intent.getStringExtra("id") ?: run { finish(); return }
        loadBrushSettings()
        buildUi()

        busy(true)
        val ctx = applicationContext
        ProjectStore.io.execute {
            val doc = try {
                ProjectStore.load(ctx, projectId)
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                busy(false)
                if (doc == null) {
                    toast("작품을 열 수 없습니다"); finish(); return@runOnUiThread
                }
                cv.setDocument(doc)
                loaded = true
                applyTool(Tool.BRUSH)
                updateHistoryButtons()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        saveNow()
        saveBrushSettings()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sheetKind.isNotEmpty()) {
            closeSheet(); return
        }
        if (cv.transform != null) {
            cv.commitTransform(); applyTool(Tool.BRUSH); return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun saveNow() {
        val d = cv.doc ?: return
        if (!loaded) return
        cv.commitTransform()
        val job = try {
            ProjectStore.snapshot(d, applicationContext, projectId)
        } catch (e: Throwable) {
            toast("저장 실패: 메모리 부족"); return
        }
        val ctx = applicationContext
        ProjectStore.io.execute {
            try {
                ProjectStore.write(ctx, projectId, job)
            } catch (_: Throwable) {
            }
        }
    }

    // ================================================================== 화면 구성

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(C_BG)

        cv = CanvasView(this)
        cv.listener = this
        cv.topInset = topH + optH
        cv.bottomInset = bottomH
        root.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 위쪽 바
        val top = hbox()
        top.setBackgroundColor(C_BAR)
        top.addView(iconButton(R.drawable.ic_back) { finish() })
        undoBtn = iconButton(R.drawable.ic_undo) { cv.undo(); updateHistoryButtons() }
        redoBtn = iconButton(R.drawable.ic_redo) { cv.redo(); updateHistoryButtons() }
        top.addView(undoBtn); top.addView(redoBtn)
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(iconButton(R.drawable.ic_ruler) { rulerDialog() })
        top.addView(iconButton(R.drawable.ic_fx) { filterMenu() })
        top.addView(iconButton(R.drawable.ic_flip) { cv.flipView(); toast("화면 좌우반전") })
        top.addView(iconButton(R.drawable.ic_more) { mainMenu(it) })
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, topH, Gravity.TOP))

        // 도구 옵션 바
        optionScroll = HorizontalScrollView(this)
        optionScroll.setBackgroundColor(0xD9232428.toInt())
        optionScroll.isHorizontalScrollBarEnabled = false
        optionBar = hbox()
        optionBar.setPadding(dp(6), 0, dp(6), 0)
        optionScroll.addView(optionBar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, optH))
        root.addView(optionScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, optH, Gravity.TOP).apply { topMargin = topH })

        // 왼쪽 세로 슬라이더 (크기 / 불투명도)
        sliderCol = vbox()
        sizeSlider = VerticalSlider(this, "크기")
        alphaSlider = VerticalSlider(this, "불투명")
        sliderCol.addView(sizeSlider, LinearLayout.LayoutParams(dp(46), dp(190)))
        sliderCol.addView(View(this), LinearLayout.LayoutParams(1, dp(14)))
        sliderCol.addView(alphaSlider, LinearLayout.LayoutParams(dp(46), dp(170)))
        root.addView(sliderCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(2)
        })
        sizeSlider.onChange = { v -> setSizeFromSlider(v) }
        alphaSlider.onChange = { v -> setAlphaFromSlider(v) }

        // 아래쪽 바
        val bottom = hbox()
        bottom.setBackgroundColor(C_BAR)
        bottom.gravity = Gravity.CENTER
        toolBtn = iconButton(R.drawable.ic_brush, 52) { toolSheet() }
        brushBtn = iconButton(R.drawable.ic_brush, 52) { brushSheet() }
        colorSwatch = View(this).apply {
            setOnClickListener { ColorDialog.show(this@MainActivity, cv.engine.color) { setColor(it) } }
        }
        val colorWrap = FrameLayout(this)
        colorWrap.addView(colorSwatch, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        fun cell(v: View, caption: String): LinearLayout {
            val b = vbox()
            b.gravity = Gravity.CENTER_HORIZONTAL
            b.addView(v, LinearLayout.LayoutParams(dp(52), dp(38)))
            b.addView(label(caption, 10f, C_SUB).apply { gravity = Gravity.CENTER })
            return b
        }
        val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        bottom.addView(cell(toolBtn, "도구"), lp())
        bottom.addView(cell(brushBtn, "브러시"), lp())
        bottom.addView(cell(colorWrap, "색"), lp())
        bottom.addView(cell(iconButton(R.drawable.ic_layers, 52) { layerSheet() }, "레이어"), lp())
        bottom.addView(cell(iconButton(R.drawable.ic_rect_sel, 52) { selectionMenu(it) }, "선택"), lp())
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bottomH, Gravity.BOTTOM))

        sheetHost = FrameLayout(this)
        sheetHost.visibility = View.GONE
        root.addView(sheetHost, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        busyView = ProgressBar(this)
        busyView.visibility = View.GONE
        root.addView(busyView, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))

        setContentView(root)
        setColor(prefs.getInt("color", 0xFF000000.toInt()), remember = false)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun showBusy(b: Boolean) = busy(b)

    private fun busy(b: Boolean) {
        busyView.visibility = if (b) View.VISIBLE else View.GONE
    }

    private fun setColor(c: Int, remember: Boolean = true) {
        val col = c or (0xFF shl 24)
        cv.engine.color = col
        colorSwatch.background = roundRect(col, dpf(17f), dp(2), 0xFFFFFFFF.toInt())
        prefs.edit().putInt("color", col).apply()
        if (remember) ColorStore.pushRecent(this, col)
    }

    private fun updateHistoryButtons() {
        undoBtn.alpha = if (cv.history.canUndo || cv.transform != null) 1f else 0.35f
        redoBtn.alpha = if (cv.history.canRedo) 1f else 0.35f
    }

    // ================================================================== 브러시 설정 저장

    private fun loadBrushSettings() {
        for (p in BrushLibrary.all) {
            prefs.getString("brush_" + p.key, null)?.let {
                try {
                    p.fromJson(JSONObject(it))
                } catch (_: Exception) {
                }
            }
        }
        for (cat in ToolCat.values()) {
            val k = prefs.getString("cur_" + cat.name, null)
            currentPreset[cat] = BrushLibrary.byKey(k)?.takeIf { it.cat == cat } ?: BrushLibrary.of(cat).first()
        }
    }

    private fun saveBrushSettings() {
        val e = prefs.edit()
        for (p in BrushLibrary.all) e.putString("brush_" + p.key, p.toJson().toString())
        for ((cat, p) in currentPreset) e.putString("cur_" + cat.name, p.key)
        e.putInt("stabilizer", cv.engine.stabilizer)
        e.apply()
    }

    // ================================================================== 도구

    private fun applyTool(t: Tool) {
        if (!loaded) return
        cv.filterPreview = null
        if (t == Tool.TRANSFORM) {
            cv.tool = t
            if (cv.transform == null) {
                cv.tool = Tool.BRUSH
                return applyTool(Tool.BRUSH)
            }
        } else cv.tool = t
        val cat = t.cat ?: if (t == Tool.SHAPE) ToolCat.BRUSH else null
        if (cat != null) cv.engine.preset = currentPreset[cat]!!
        cv.engine.stabilizer = prefs.getInt("stabilizer", cv.engine.stabilizer)
        toolBtn.setImageResource(t.icon)
        brushBtn.setImageResource(if (t.cat != null) t.icon else R.drawable.ic_brush)
        updateSliders()
        buildOptionBar()
        updateHistoryButtons()
    }

    private fun sizeToSlider(s: Float) = sqrt(((s - 1f) / 499f).coerceIn(0f, 1f))
    private fun sliderToSize(v: Float) = 1f + 499f * v.pow(2)

    private fun updateSliders() {
        val t = cv.tool
        val p = cv.engine.preset
        val usesBrush = t.isPaint || t == Tool.SHAPE
        sizeSlider.visibility = if (usesBrush) View.VISIBLE else View.GONE
        alphaSlider.visibility = if (usesBrush || t == Tool.FILL || t == Tool.GRADIENT) View.VISIBLE else View.GONE
        sliderCol.visibility = if (sizeSlider.visibility == View.VISIBLE || alphaSlider.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        if (usesBrush) {
            sizeSlider.value = sizeToSlider(p.size)
            sizeSlider.text = fmtSize(p.size)
        }
        val a = when (t) {
            Tool.FILL -> cv.fillOpacity
            Tool.GRADIENT -> cv.gradOpacity
            else -> p.opacity
        }
        alphaSlider.value = a
        alphaSlider.text = "${(a * 100).toInt()}%"
    }

    private fun fmtSize(s: Float) = if (s < 10) String.format("%.1f", s) else s.toInt().toString()

    private fun setSizeFromSlider(v: Float) {
        val s = sliderToSize(v)
        cv.engine.preset.size = s
        sizeSlider.text = fmtSize(s)
    }

    private fun setAlphaFromSlider(v: Float) {
        val a = v.coerceIn(0.01f, 1f)
        when (cv.tool) {
            Tool.FILL -> cv.fillOpacity = a
            Tool.GRADIENT -> cv.gradOpacity = a
            else -> cv.engine.preset.opacity = a
        }
        alphaSlider.text = "${(a * 100).toInt()}%"
    }

    // ------------------------------------------------------------------ 옵션 바

    private fun opt(v: View) = optionBar.addView(v)
    private fun optLabel(s: String) = opt(label(s, 12f, C_SUB).apply { setPadding(dp(6), 0, dp(4), 0) })

    private fun buildOptionBar() {
        optionBar.removeAllViews()
        val t = cv.tool
        when (t) {
            Tool.BRUSH, Tool.ERASER, Tool.SMUDGE, Tool.BLUR -> {
                val p = cv.engine.preset
                opt(chip(p.name, true) { brushSheet() })
                opt(chip("손떨림 보정 ${cv.engine.stabilizer}", false) {
                    sliderDialog("손떨림 보정", 0, 20, cv.engine.stabilizer, { "$it" }) { v ->
                        cv.engine.stabilizer = v; prefs.edit().putInt("stabilizer", v).apply(); buildOptionBar()
                    }
                })
                opt(chip("자: " + rulerName(), cv.engine.rulerOn || cv.engine.symmetry != Symmetry.NONE) { rulerDialog() })
                if (t == Tool.BRUSH) {
                    val l = cv.doc?.activeLayer()
                    if (l != null) opt(chip("투명도 보호", l.alphaLock) {
                        val before = l.props(); l.alphaLock = !l.alphaLock; cv.commitProps(l, before); buildOptionBar()
                    })
                }
            }
            Tool.FILL -> {
                opt(chip("허용치 ${cv.fillTolerance}%", false) {
                    sliderDialog("허용치", 0, 100, cv.fillTolerance, { "$it%" }) { cv.fillTolerance = it; buildOptionBar() }
                })
                opt(chip(if (cv.fillRefCanvas) "참조: 캔버스" else "참조: 현재 레이어", true) {
                    cv.fillRefCanvas = !cv.fillRefCanvas; buildOptionBar()
                })
                opt(chip("확장 ${cv.fillExpand}px", false) {
                    sliderDialog("영역 확장", 0, 10, cv.fillExpand, { "${it}px" }) { cv.fillExpand = it; buildOptionBar() }
                })
                opt(chip("틈 메우기 ${cv.fillGap}", cv.fillGap > 0) {
                    sliderDialog("틈 메우기 (선 사이 틈 막기)", 0, 10, cv.fillGap, { "${it}px" }) { cv.fillGap = it; buildOptionBar() }
                })
                optLabel("길게 누르면 스포이트")
            }
            Tool.GRADIENT -> {
                opt(chip("선형", !cv.gradRadial) { cv.gradRadial = false; buildOptionBar() })
                opt(chip("원형", cv.gradRadial) { cv.gradRadial = true; buildOptionBar() })
                optLabel("드래그: 현재 색 → 투명")
            }
            Tool.SHAPE -> {
                for (k in ShapeKind.values()) opt(chip(k.label, cv.shapeKind == k) { cv.shapeKind = k; buildOptionBar() })
                opt(chip("채우기", cv.shapeFill) { cv.shapeFill = !cv.shapeFill; buildOptionBar() })
                optLabel("두께 = 왼쪽 크기")
            }
            Tool.TEXT -> optLabel("글자를 넣을 위치를 탭하세요 (새 레이어로 추가)")
            Tool.SELECT_RECT, Tool.SELECT_LASSO, Tool.SELECT_WAND -> {
                for (m in SelMode.values()) opt(chip(m.label, cv.selMode == m) { cv.selMode = m; buildOptionBar() })
                if (t == Tool.SELECT_WAND) {
                    opt(chip("허용치 ${cv.wandTolerance}%", false) {
                        sliderDialog("허용치", 0, 100, cv.wandTolerance, { "$it%" }) { cv.wandTolerance = it; buildOptionBar() }
                    })
                    opt(chip(if (cv.wandRefCanvas) "참조: 캔버스" else "참조: 현재 레이어", true) {
                        cv.wandRefCanvas = !cv.wandRefCanvas; buildOptionBar()
                    })
                }
                opt(textButton("전체") { cv.selectAll() })
                opt(textButton("해제") { cv.deselect() })
                opt(textButton("반전") { cv.invertSelection() })
                opt(textButton("변형") { applyTool(Tool.TRANSFORM) })
            }
            Tool.TRANSFORM -> {
                opt(textButton("좌우반전") { cv.transformFlip(true) })
                opt(textButton("상하반전") { cv.transformFlip(false) })
                opt(textButton("90° 회전") { cv.transformRotate90() })
                opt(textButton("캔버스에 맞춤") { cv.transformFitCanvas() })
                opt(textButton("취소") { cv.cancelTransform(); applyTool(Tool.BRUSH) })
                opt(textButton("확정") { cv.commitTransform(); applyTool(Tool.BRUSH) }.apply { background = roundRect(C_ACCENT, dpf(8f)) })
            }
            Tool.PICKER -> optLabel("화면을 누른 채 움직여 색을 고르세요")
            Tool.HAND -> {
                opt(textButton("화면 맞춤") { cv.fitToView() })
                opt(textButton("화면 좌우반전") { cv.flipView() })
                optLabel("두 손가락: 확대·회전 / 두 손가락 탭: 실행취소 / 세 손가락 탭: 다시실행")
            }
        }
    }

    private fun rulerName() = when {
        cv.engine.symmetry == Symmetry.MIRROR -> "좌우 대칭"
        cv.engine.symmetry == Symmetry.RADIAL -> "방사 ${cv.engine.symCount}"
        cv.engine.rulerOn -> "직선"
        else -> "없음"
    }

    private fun sliderDialog(title: String, min: Int, max: Int, value: Int, fmt: (Int) -> String, onDone: (Int) -> Unit) {
        var v = value
        val box = vbox(16)
        box.addView(sliderRow(title, min, max, value, fmt) { v = it })
        dialog().setTitle(title).setView(box)
            .setPositiveButton("확인") { _, _ -> onDone(v) }
            .setNegativeButton("취소", null).show()
    }

    private fun rulerDialog() {
        val items = arrayOf("없음", "직선 자", "좌우 대칭 자", "방사 대칭 자…", "자 위치 초기화")
        dialog().setTitle("자 (손잡이를 끌어 위치 조정)").setItems(items) { _, w ->
            val e = cv.engine
            when (w) {
                0 -> { e.rulerOn = false; e.symmetry = Symmetry.NONE }
                1 -> { e.rulerOn = true; e.symmetry = Symmetry.NONE }
                2 -> { e.rulerOn = false; e.symmetry = Symmetry.MIRROR }
                3 -> sliderDialog("분할 수", 2, 24, e.symCount, { "$it" }) {
                    e.rulerOn = false; e.symmetry = Symmetry.RADIAL; e.symCount = it; buildOptionBar(); cv.invalidate()
                }
                4 -> cv.doc?.let { d ->
                    e.symCenter.set(d.width / 2f, d.height / 2f)
                    e.rulerA.set(d.width * 0.2f, d.height * 0.5f); e.rulerB.set(d.width * 0.8f, d.height * 0.5f)
                }
            }
            if (!cv.tool.isPaint && cv.tool != Tool.SHAPE && w in 1..3) applyTool(Tool.BRUSH) else buildOptionBar()
            cv.invalidate()
        }.show()
    }

    // ================================================================== 시트(패널)

    private fun showSheet(kind: String, content: View, right: Boolean, heightPx: Int = ViewGroup.LayoutParams.WRAP_CONTENT, onClose: (() -> Unit)? = null) {
        sheetHost.removeAllViews()
        sheetKind = kind
        sheetCloseHook = onClose
        val scrim = View(this)
        scrim.setBackgroundColor(0x40000000)
        scrim.setOnClickListener { closeSheet() }
        sheetHost.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.isClickable = true
        val lp = if (right) {
            val w = minOf(dp(340), (resources.displayMetrics.widthPixels * 0.88f).toInt())
            FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END).apply {
                topMargin = topH; bottomMargin = bottomH
            }
        } else FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx, Gravity.BOTTOM).apply { bottomMargin = bottomH }
        sheetHost.addView(content, lp)
        sheetHost.visibility = View.VISIBLE
    }

    private var sheetCloseHook: (() -> Unit)? = null

    private fun closeSheet() {
        val hook = sheetCloseHook
        sheetCloseHook = null
        sheetHost.removeAllViews()
        sheetHost.visibility = View.GONE
        sheetKind = ""
        hook?.invoke()
        saveBrushSettings()
    }

    private fun panel(): LinearLayout = vbox(10).apply { background = roundRect(C_PANEL, dpf(14f)) }

    // ------------------------------------------------------------------ 도구 시트

    private fun toolSheet() {
        val p = panel()
        p.addView(label("도구", 16f, C_TEXT, true))
        val groups = listOf(
            "그리기" to listOf(Tool.BRUSH, Tool.ERASER, Tool.SMUDGE, Tool.BLUR, Tool.FILL, Tool.GRADIENT, Tool.SHAPE, Tool.TEXT),
            "선택·변형" to listOf(Tool.SELECT_RECT, Tool.SELECT_LASSO, Tool.SELECT_WAND, Tool.TRANSFORM),
            "기타" to listOf(Tool.PICKER, Tool.HAND)
        )
        for ((title, tools) in groups) {
            p.addView(sectionTitle(title))
            val grid = vbox()
            var row: LinearLayout? = null
            tools.forEachIndexed { i, t ->
                if (i % 4 == 0) row = hbox().also { grid.addView(it) }
                val b = vbox(6)
                b.gravity = Gravity.CENTER
                b.background = roundRect(if (cv.tool == t) C_ITEM_SEL else C_ITEM, dpf(10f))
                val iv = ImageView(this); iv.setImageResource(t.icon)
                b.addView(iv, LinearLayout.LayoutParams(dp(26), dp(26)))
                b.addView(label(t.label, 11f).apply { gravity = Gravity.CENTER })
                b.setOnClickListener { closeSheet(); applyTool(t) }
                row?.addView(b, LinearLayout.LayoutParams(0, dp(66), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            val rem = tools.size % 4
            if (rem != 0) repeat(4 - rem) { row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }) }
            p.addView(grid)
        }
        val sv = ScrollView(this); sv.addView(p)
        showSheet("tool", sv, false)
    }

    // ------------------------------------------------------------------ 브러시 시트

    private fun brushSheet() {
        val t = cv.tool
        val cat = t.cat ?: ToolCat.BRUSH
        if (t.cat == null && t != Tool.SHAPE) applyTool(Tool.BRUSH)
        val p = panel()
        val head = hbox()
        head.addView(label(when (cat) {
            ToolCat.BRUSH -> "브러시"; ToolCat.ERASER -> "지우개"; ToolCat.SMUDGE -> "손가락"; ToolCat.BLUR -> "흐림"
        }, 16f, C_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(textButton("기본값으로") {
            cv.engine.preset.reset(); updateSliders(); closeSheet(); brushSheet()
        })
        p.addView(head)

        // 프리셋 목록
        val list = vbox()
        for (bp in BrushLibrary.of(cat)) {
            val row = hbox()
            row.setPadding(dp(6), dp(4), dp(6), dp(4))
            row.background = roundRect(if (bp === cv.engine.preset) C_ITEM_SEL else C_ITEM, dpf(8f))
            val iv = ImageView(this)
            iv.setImageBitmap(DabRenderer.preview(bp, dp(150), dp(34)))
            row.addView(label(bp.name, 14f), LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(iv, LinearLayout.LayoutParams(0, dp(34), 1f))
            row.addView(label(fmtSize(bp.size), 12f, C_SUB))
            row.setOnClickListener {
                currentPreset[cat] = bp
                cv.engine.preset = bp
                updateSliders(); buildOptionBar()
                closeSheet(); brushSheet()
            }
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(2), 0, dp(2)) })
        }
        p.addView(list)

        // 세부 설정
        val bp = cv.engine.preset
        p.addView(sectionTitle("세부 설정 — ${bp.name}"))
        p.addView(sliderRow("크기", 1, 500, bp.size.toInt().coerceIn(1, 500), { "${it}px" }) { bp.size = it.toFloat(); updateSliders() })
        val isDirect = cat == ToolCat.SMUDGE || cat == ToolCat.BLUR
        p.addView(sliderRow(if (isDirect) "강도" else "불투명도", 1, 100, (bp.opacity * 100).toInt(), { "$it%" }) { bp.opacity = it / 100f; updateSliders() })
        if (!isDirect) {
            p.addView(sliderRow("농도(흐름)", 1, 100, (bp.flow * 100).toInt(), { "$it%" }) { bp.flow = it / 100f })
            p.addView(sliderRow("간격", 1, 200, (bp.spacing * 100).toInt(), { "$it%" }) { bp.spacing = it / 100f })
            p.addView(sliderRow("시작 가늘게", 0, 100, (bp.taperStart * 100).toInt(), { "$it%" }) { bp.taperStart = it / 100f })
            p.addView(sliderRow("끝 가늘게", 0, 100, (bp.taperEnd * 100).toInt(), { "$it%" }) { bp.taperEnd = it / 100f })
        }
        p.addView(sliderRow("손떨림 보정", 0, 20, cv.engine.stabilizer, { "$it" }) {
            cv.engine.stabilizer = it; prefs.edit().putInt("stabilizer", it).apply()
        })
        if (!isDirect) {
            p.addView(checkRow("필압 → 굵기 (펜 사용 시)", bp.pressureSize) { bp.pressureSize = it })
            p.addView(checkRow("필압 → 농도 (펜 사용 시)", bp.pressureAlpha) { bp.pressureAlpha = it })
        }
        val sv = ScrollView(this); sv.addView(p)
        showSheet("brush", sv, false, (resources.displayMetrics.heightPixels * 0.6f).toInt()) { buildOptionBar() }
    }

    // ------------------------------------------------------------------ 레이어 시트

    private fun layerSheet() {
        showSheet("layer", buildLayerPanel(), true)
    }

    private fun refreshLayerPanel() {
        if (sheetKind != "layer") return
        val content = buildLayerPanel()
        if (sheetHost.childCount >= 2) {
            val old = sheetHost.getChildAt(1)
            val lp = old.layoutParams
            sheetHost.removeViewAt(1)
            content.isClickable = true
            sheetHost.addView(content, 1, lp)
        }
    }

    private fun thumbOf(l: Layer, w: Int, h: Int): Bitmap {
        val c = thumbCache[l.uid]
        if (c != null && c.first == l.version) return c.second
        val t = Checker.onChecker(Bitmap.createScaledBitmap(l.bitmap, w, h, true))
        thumbCache[l.uid] = l.version to t
        return t
    }

    private fun buildLayerPanel(): View {
        val d = cv.doc ?: return View(this)
        val root = vbox(8)
        root.background = roundRect(C_PANEL, dpf(12f))

        val head = hbox()
        head.addView(label("레이어 ${d.layers.size}", 15f, C_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(iconButton(R.drawable.ic_add, 38) { cv.addLayer() })
        head.addView(iconButton(R.drawable.ic_copy, 38) { cv.duplicateLayer() })
        head.addView(iconButton(R.drawable.ic_up, 38) { cv.moveLayer(true) })
        head.addView(iconButton(R.drawable.ic_down, 38) { cv.moveLayer(false) })
        head.addView(iconButton(R.drawable.ic_merge, 38) { cv.mergeDown() })
        head.addView(iconButton(R.drawable.ic_more, 38) { layerMoreMenu(it) })
        root.addView(head)

        val sv = ScrollView(this)
        val list = vbox()
        val tw = dp(48)
        val th = (tw * d.height / d.width.toFloat()).toInt().coerceIn(dp(24), dp(72))
        val tww = (th * d.width / d.height.toFloat()).toInt().coerceIn(dp(24), dp(72))
        for (i in d.layers.indices.reversed()) {
            val l = d.layers[i]
            val row = hbox()
            row.setPadding(dp(4), dp(4), dp(6), dp(4))
            row.background = roundRect(if (i == d.active) C_ITEM_SEL else C_ITEM, dpf(8f))
            val eye = iconButton(if (l.visible) R.drawable.ic_eye else R.drawable.ic_eye_off, 36) {
                val before = l.props(); l.visible = !l.visible; cv.commitProps(l, before)
            }
            eye.alpha = if (l.visible) 1f else 0.5f
            row.addView(eye)
            if (l.clipping) row.addView(label("↳", 16f, C_ACCENT))
            val iv = ImageView(this)
            iv.setImageBitmap(thumbOf(l, tww, th))
            row.addView(iv, LinearLayout.LayoutParams(tww, th).apply { setMargins(dp(4), 0, dp(8), 0) })
            val info = vbox()
            info.addView(label(l.name, 13f, C_TEXT, true).apply { setSingleLine() })
            val flags = StringBuilder("${Blends.label(l.blend)} · ${(l.opacity * 100).toInt()}%")
            if (l.alphaLock) flags.append(" · 보호")
            if (l.clipping) flags.append(" · 클리핑")
            info.addView(label(flags.toString(), 11f, C_SUB))
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.setOnClickListener { cv.selectLayer(i); buildOptionBar() }
            row.setOnLongClickListener { renameLayer(l); true }
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(2), 0, dp(2)) })
        }
        // 배경
        val bg = hbox()
        bg.setPadding(dp(4), dp(4), dp(6), dp(4))
        bg.background = roundRect(C_ITEM, dpf(8f))
        bg.addView(iconButton(if (d.bgVisible) R.drawable.ic_eye else R.drawable.ic_eye_off, 36) {
            val old = d.bgVisible
            d.bgVisible = !old
            cv.history.push(FuncAction({ d.bgVisible = old }, { d.bgVisible = !old }))
            cv.changed()
        })
        val bgSw = View(this).apply { background = roundRect(d.bgColor, dpf(4f), dp(1), 0x66FFFFFF) }
        bg.addView(bgSw, LinearLayout.LayoutParams(tww, th).apply { setMargins(dp(4), 0, dp(8), 0) })
        bg.addView(label("배경 (탭: 색 변경)", 13f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bg.setOnClickListener {
            ColorDialog.show(this, d.bgColor) { c ->
                val old = d.bgColor
                d.bgColor = c; d.bgVisible = true
                cv.history.push(FuncAction({ d.bgColor = old }, { d.bgColor = c }))
                cv.changed()
            }
        }
        list.addView(bg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(2), 0, dp(2)) })
        sv.addView(list)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 활성 레이어 속성
        val l = d.activeLayer()
        val props = vbox()
        props.setPadding(0, dp(6), 0, 0)
        var before = l.props()
        props.addView(sliderRow("불투명도", 0, 100, (l.opacity * 100).toInt(), { "$it%" },
            onStart = { before = l.props() },
            onEnd = { cv.commitProps(l, before) }) { l.opacity = it / 100f; cv.invalidate() })
        val blendRow = hbox()
        blendRow.addView(label("합성 모드", 13f, C_SUB), LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT))
        blendRow.addView(textButton(Blends.label(l.blend) + "  ▾") {
            val names = Blends.list.map { it.first }.toTypedArray()
            val cur = Blends.list.indexOfFirst { it.second == l.blend }
            dialog().setTitle("합성 모드").setSingleChoiceItems(names, cur) { dlg, w ->
                val b0 = l.props(); l.blend = Blends.list[w].second; cv.commitProps(l, b0); dlg.dismiss()
            }.show()
        })
        props.addView(blendRow)
        val checks = hbox()
        checks.addView(checkRow("클리핑", l.clipping) { val b0 = l.props(); l.clipping = it; cv.commitProps(l, b0) })
        checks.addView(checkRow("투명도 보호", l.alphaLock) { val b0 = l.props(); l.alphaLock = it; cv.commitProps(l, b0); buildOptionBar() })
        props.addView(checks)
        val del = hbox()
        del.addView(textButton("레이어 삭제") { cv.deleteLayer() })
        del.addView(textButton("이름 변경") { renameLayer(l) })
        props.addView(del)
        root.addView(props)
        return root
    }

    private fun renameLayer(l: Layer) {
        val et = EditText(this).apply { setText(l.name); setTextColor(C_TEXT); setSelectAllOnFocus(true) }
        dialog().setTitle("레이어 이름").setView(et).setPositiveButton("확인") { _, _ ->
            val b0 = l.props(); l.name = et.text.toString().ifBlank { l.name }; cv.commitProps(l, b0)
        }.setNegativeButton("취소", null).show()
    }

    private fun layerMoreMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        val m = pm.menu
        m.add(0, 1, 0, "레이어 지우기(비우기)")
        m.add(0, 2, 0, "현재 색으로 채우기")
        m.add(0, 3, 0, "좌우 반전")
        m.add(0, 4, 0, "상하 반전")
        m.add(0, 5, 0, "이미지를 레이어로 불러오기")
        m.add(0, 6, 0, "불투명 부분을 선택 영역으로")
        m.add(0, 7, 0, "아래 레이어와 병합")
        m.add(0, 8, 0, "레이어 삭제")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> cv.clearLayer()
                2 -> cv.fillSelectionArea()
                3 -> cv.flipLayer(true)
                4 -> cv.flipLayer(false)
                5 -> pickImport()
                6 -> cv.selectLayerOpaque()
                7 -> cv.mergeDown()
                8 -> cv.deleteLayer()
            }
            true
        }
        pm.show()
    }

    // ------------------------------------------------------------------ 선택 메뉴

    private fun selectionMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        val m = pm.menu
        m.add(0, 1, 0, "사각 선택 도구")
        m.add(0, 2, 0, "올가미 선택 도구")
        m.add(0, 3, 0, "자동 선택 도구")
        m.add(0, 4, 0, "전체 선택")
        m.add(0, 5, 0, "선택 해제")
        m.add(0, 6, 0, "선택 반전")
        m.add(0, 7, 0, "선택 영역 지우기")
        m.add(0, 8, 0, "선택 영역 채우기")
        m.add(0, 9, 0, "복사해서 새 레이어로")
        m.add(0, 10, 0, "잘라내서 새 레이어로")
        m.add(0, 11, 0, "선택 영역 변형(이동·확대·회전)")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> applyTool(Tool.SELECT_RECT)
                2 -> applyTool(Tool.SELECT_LASSO)
                3 -> applyTool(Tool.SELECT_WAND)
                4 -> cv.selectAll()
                5 -> cv.deselect()
                6 -> cv.invertSelection()
                7 -> cv.clearSelectionArea()
                8 -> cv.fillSelectionArea()
                9 -> cv.copySelectionToLayer(false)
                10 -> cv.copySelectionToLayer(true)
                11 -> applyTool(Tool.TRANSFORM)
            }
            true
        }
        pm.show()
    }

    // ------------------------------------------------------------------ 필터

    private val filterExec = Executors.newSingleThreadExecutor()
    private var filterGen = 0
    private var filterResult: Bitmap? = null

    private fun filterMenu() {
        val d = cv.doc ?: return
        if (!d.activeLayer().visible) {
            toast("숨겨진 레이어입니다"); return
        }
        val types = FilterType.values()
        dialog().setTitle("필터 (현재 레이어${if (d.selection != null) " · 선택 영역" else ""})")
            .setItems(types.map { it.label }.toTypedArray()) { _, w -> filterSheet(types[w]) }.show()
    }

    private fun filterSheet(t: FilterType) {
        cv.commitTransform()
        if (cv.tool == Tool.TRANSFORM) applyTool(Tool.BRUSH)
        val ps = Filters.params(t)
        val values = IntArray(ps.size) { ps[it].def }
        val p = panel()
        p.addView(label(t.label, 16f, C_TEXT, true))
        for ((i, fp) in ps.withIndex()) {
            p.addView(sliderRow(fp.name, fp.min, fp.max, fp.def, { "$it${fp.unit}" }) {
                values[i] = it; runFilterPreview(t, values.copyOf())
            })
        }
        val btns = hbox()
        btns.gravity = Gravity.END
        btns.addView(textButton("취소") { closeSheet() })
        btns.addView(textButton("적용") {
            val gen = filterGen
            val r = filterResult
            if (r != null && gen == appliedGen) {
                filterResult = null
                sheetCloseHook = null
                closeSheet()
                cv.applyFilterResult(r)
            } else {
                // 미리보기가 아직이면 계산 후 적용
                val layer = cv.doc?.activeLayer() ?: return@textButton
                busy(true)
                val v = values.copyOf()
                filterExec.execute {
                    val res = Filters.apply(t, layer.bitmap, v)
                    runOnUiThread {
                        busy(false)
                        sheetCloseHook = null
                        closeSheet()
                        cv.applyFilterResult(res)
                    }
                }
            }
        }.apply { background = roundRect(C_ACCENT, dpf(8f)) })
        p.addView(btns)
        showSheet("filter", p, false, onClose = {
            filterGen++
            cv.filterPreview = null
            filterResult = null
        })
        runFilterPreview(t, values.copyOf())
    }

    private var appliedGen = -1

    private fun runFilterPreview(t: FilterType, v: IntArray) {
        val d = cv.doc ?: return
        val layer = d.activeLayer()
        val gen = ++filterGen
        val sel = d.selection
        filterExec.execute {
            if (gen != filterGen) return@execute
            val res = try {
                Filters.apply(t, layer.bitmap, v)
            } catch (e: Throwable) {
                null
            } ?: return@execute
            val shown = Bmp.maskBlend(layer.bitmap, res, sel)
            runOnUiThread {
                if (gen != filterGen || sheetKind != "filter") return@runOnUiThread
                filterResult = res
                appliedGen = gen
                cv.filterPreview = shown
            }
        }
    }

    // ------------------------------------------------------------------ 메인 메뉴

    private fun mainMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        val m = pm.menu
        m.add(0, 1, 0, "저장")
        m.add(0, 2, 0, "PNG로 사진 앱에 저장")
        m.add(0, 3, 0, "투명 PNG로 저장 (배경 제외)")
        m.add(0, 4, 0, "JPG로 저장")
        m.add(0, 5, 0, "공유")
        m.add(0, 6, 0, "이미지 불러오기 (새 레이어)")
        m.add(0, 7, 0, "캔버스 좌우 반전")
        m.add(0, 8, 0, "캔버스 상하 반전")
        m.add(0, 9, 0, "화면 맞춤")
        m.add(0, 10, 0, "작품 이름 변경")
        m.add(0, 11, 0, "사용법")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> { saveNow(); toast("저장했습니다") }
                2 -> export(false, true)
                3 -> export(false, false)
                4 -> export(true, true)
                5 -> share()
                6 -> pickImport()
                7 -> cv.flipCanvas(true)
                8 -> cv.flipCanvas(false)
                9 -> cv.fitToView()
                10 -> renameDoc()
                11 -> help()
            }
            true
        }
        pm.show()
    }

    private fun export(jpeg: Boolean, withBg: Boolean) {
        val d = cv.doc ?: return
        cv.commitTransform()
        busy(true)
        val bmp = d.composite(withBg || jpeg)
        if (jpeg && !(d.bgVisible)) {
            // JPG 는 투명을 지원하지 않으므로 흰 배경
            val w = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(w); c.drawColor(android.graphics.Color.WHITE); c.drawBitmap(bmp, 0f, 0f, null)
            bmp.recycle()
            doExport(w, d.name, jpeg, false)
        } else doExport(bmp, d.name, jpeg, false)
    }

    private fun doExport(bmp: Bitmap, name: String, jpeg: Boolean, thenShare: Boolean) {
        val ctx = applicationContext
        val fname = name.replace(Regex("[^0-9A-Za-z가-힣 _-]"), "_") + "_" + System.currentTimeMillis() % 100000
        ProjectStore.io.execute {
            val uri = ProjectStore.exportToGallery(ctx, bmp, fname, jpeg)
            bmp.recycle()
            runOnUiThread {
                busy(false)
                if (uri == null) toast("저장하지 못했습니다")
                else if (thenShare) {
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = if (jpeg) "image/jpeg" else "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(i, "공유"))
                } else toast("사진 앱의 Pictures/ArtCanvas 에 저장했습니다")
            }
        }
    }

    private fun share() {
        val d = cv.doc ?: return
        cv.commitTransform()
        busy(true)
        doExport(d.composite(true), d.name, false, true)
    }

    private fun renameDoc() {
        val d = cv.doc ?: return
        val et = EditText(this).apply { setText(d.name); setTextColor(C_TEXT); setSelectAllOnFocus(true) }
        dialog().setTitle("작품 이름").setView(et).setPositiveButton("확인") { _, _ ->
            d.name = et.text.toString().ifBlank { d.name }; saveNow()
        }.setNegativeButton("취소", null).show()
    }

    private fun help() {
        dialog().setTitle("사용법").setMessage(
            "• 한 손가락: 그리기\n" +
                "• 두 손가락: 이동 · 확대 · 회전\n" +
                "• 두 손가락 탭: 실행취소 / 세 손가락 탭: 다시실행\n" +
                "• 브러시·지우개·채우기에서 길게 누르기: 스포이트\n" +
                "• 왼쪽 슬라이더: 브러시 크기 / 불투명도\n" +
                "• 위쪽 자 아이콘: 직선 자 · 좌우 대칭 · 방사 대칭\n" +
                "• FX 아이콘: 필터 (흐림, 색조, 선화 추출 등)\n" +
                "• 레이어: 길게 누르면 이름 변경, 클리핑 · 투명도 보호 · 합성 모드 지원\n" +
                "• 작품은 자동 저장됩니다"
        ).setPositiveButton("확인", null).show()
    }

    private fun pickImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, reqImport)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqImport || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val d = cv.doc ?: return
        val ctx = applicationContext
        busy(true)
        ProjectStore.io.execute {
            val b = try {
                ProjectStore.decodeUri(ctx, uri, maxOf(d.width, d.height))
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                busy(false)
                if (b == null) {
                    toast("이미지를 열 수 없습니다"); return@runOnUiThread
                }
                closeSheet()
                cv.importImage(b)
                b.recycle()
                applyTool(Tool.TRANSFORM)
                toast("위치·크기를 조정한 뒤 확정을 누르세요")
            }
        }
    }

    // ================================================================== CanvasView.Listener

    override fun onColorPicked(color: Int) {
        setColor(color)
    }

    override fun onHistoryChanged() {
        updateHistoryButtons()
    }

    override fun onLayersChanged() {
        refreshLayerPanel()
        updateHistoryButtons()
    }

    override fun onTextRequest(x: Float, y: Float) {
        val box = vbox(16)
        val et = EditText(this).apply {
            hint = "글자 입력"; setTextColor(C_TEXT); setHintTextColor(C_SUB)
            minLines = 2
        }
        box.addView(et)
        val d = cv.doc
        var size = prefs.getInt("textSize", ((d?.width ?: 1000) / 12).coerceIn(12, 400))
        var bold = prefs.getBoolean("textBold", false)
        var vertical = prefs.getBoolean("textVertical", false)
        box.addView(sliderRow("글자 크기", 6, 600, size, { "${it}px" }) { size = it })
        box.addView(checkRow("굵게", bold) { bold = it })
        box.addView(checkRow("세로쓰기", vertical) { vertical = it })
        dialog().setTitle("텍스트").setView(box).setPositiveButton("추가") { _, _ ->
            prefs.edit().putInt("textSize", size).putBoolean("textBold", bold).putBoolean("textVertical", vertical).apply()
            cv.addText(et.text.toString(), x, y, size.toFloat(), bold, vertical)
            if (et.text.isNotBlank()) {
                applyTool(Tool.TRANSFORM)
                toast("끌어서 위치를 옮기고 확정을 누르세요")
            }
        }.setNegativeButton("취소", null).show()
    }

    override fun onBusy(busy: Boolean) {
        showBusy(busy)
    }

    override fun onMessage(msg: String) {
        toast(msg)
    }
}
