package com.artcanvas.app

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GalleryActivity : Activity() {
    private lateinit var grid: LinearLayout
    private lateinit var empty: TextView
    private val reqPhoto = 11

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = vbox()
        root.setBackgroundColor(C_BG)

        val bar = hbox()
        bar.setBackgroundColor(C_BAR)
        bar.setPadding(dp(16), dp(10), dp(8), dp(10))
        bar.addView(label("내 갤러리", 20f, C_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(textButton("사진으로 시작") { pickPhoto() })
        bar.addView(textButton("＋ 새 캔버스") { newCanvasDialog() }.apply { background = roundRect(C_ACCENT, dpf(8f)) })
        root.addView(bar)

        val frame = FrameLayout(this)
        val sv = ScrollView(this)
        grid = vbox(8)
        sv.addView(grid)
        frame.addView(sv)
        empty = label("아직 작품이 없습니다.\n오른쪽 위 ＋ 새 캔버스를 눌러 시작하세요.", 15f, C_SUB).apply { gravity = Gravity.CENTER }
        frame.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        val ctx = applicationContext
        ProjectStore.io.execute {
            val list = ProjectStore.list(ctx)
            val thumbs = list.map { p -> if (p.thumb.exists()) BitmapFactory.decodeFile(p.thumb.absolutePath) else null }
            runOnUiThread { show(list, thumbs) }
        }
    }

    private fun show(list: List<ProjectInfo>, thumbs: List<android.graphics.Bitmap?>) {
        grid.removeAllViews()
        empty.visibility = if (list.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        val cols = (resources.displayMetrics.widthPixels / dp(170)).coerceAtLeast(2)
        val fmt = SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA)
        var row: LinearLayout? = null
        list.forEachIndexed { i, p ->
            if (i % cols == 0) {
                row = hbox().also { grid.addView(it) }
            }
            val cell = vbox(6)
            cell.background = roundRect(C_ITEM, dpf(10f))
            val img = ImageView(this)
            img.scaleType = ImageView.ScaleType.FIT_CENTER
            img.setBackgroundColor(0xFF26272B.toInt())
            thumbs[i]?.let { img.setImageBitmap(Checker.onChecker(it)) }
            cell.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)))
            cell.addView(label(p.name, 14f, C_TEXT, true).apply { setSingleLine() })
            cell.addView(label("${p.w}×${p.h} · ${fmt.format(Date(p.modified))}", 11f, C_SUB))
            cell.setOnClickListener { open(p.id) }
            cell.setOnLongClickListener { itemMenu(p); true }
            row?.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        // 마지막 줄 빈칸 채우기
        val rem = list.size % cols
        if (rem != 0) repeat(cols - rem) {
            row?.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
    }

    private fun open(id: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra("id", id))
    }

    private fun itemMenu(p: ProjectInfo) {
        val items = arrayOf("열기", "이름 바꾸기", "복제", "삭제")
        dialog().setTitle(p.name).setItems(items) { _, which ->
            val ctx = applicationContext
            when (which) {
                0 -> open(p.id)
                1 -> {
                    val et = EditText(this).apply { setText(p.name); setTextColor(C_TEXT); setSelectAllOnFocus(true) }
                    dialog().setTitle("이름 바꾸기").setView(et)
                        .setPositiveButton("확인") { _, _ ->
                            val n = et.text.toString().trim().ifEmpty { "무제" }
                            ProjectStore.io.execute { ProjectStore.rename(ctx, p.id, n); runOnUiThread { reload() } }
                        }.setNegativeButton("취소", null).show()
                }
                2 -> ProjectStore.io.execute { ProjectStore.duplicate(ctx, p.id); runOnUiThread { reload() } }
                3 -> dialog().setMessage("'${p.name}' 작품을 삭제할까요? 되돌릴 수 없습니다.")
                    .setPositiveButton("삭제") { _, _ ->
                        ProjectStore.io.execute { ProjectStore.delete(ctx, p.id); runOnUiThread { reload() } }
                    }.setNegativeButton("취소", null).show()
            }
        }.show()
    }

    private fun newCanvasDialog() {
        val dm = resources.displayMetrics
        val sw = minOf(dm.widthPixels, dm.heightPixels)
        val sh = maxOf(dm.widthPixels, dm.heightPixels)
        val presets = listOf(
            "화면 크기 (${sw}×${sh})" to Pair(sw, sh),
            "SNS 정사각형 (1080×1080)" to Pair(1080, 1080),
            "세로 일러스트 (1080×1920)" to Pair(1080, 1920),
            "가로 (1920×1080)" to Pair(1920, 1080),
            "고해상도 정사각형 (2048×2048)" to Pair(2048, 2048),
            "만화 원고 B5 (1748×2480)" to Pair(1748, 2480),
            "A4 300dpi (2480×3508)" to Pair(2480, 3508),
            "직접 입력…" to Pair(0, 0)
        )
        dialog().setTitle("새 캔버스").setItems(presets.map { it.first }.toTypedArray()) { _, which ->
            val (w, h) = presets[which].second
            if (w == 0) customSizeDialog() else createAndOpen(w, h, null)
        }.show()
    }

    private fun customSizeDialog() {
        val box = vbox(20)
        val ew = EditText(this).apply { hint = "가로 (px)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(C_TEXT); setText("1500") }
        val eh = EditText(this).apply { hint = "세로 (px)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(C_TEXT); setText("2000") }
        box.addView(label("가로 (px)", 12f, C_SUB)); box.addView(ew)
        box.addView(label("세로 (px)", 12f, C_SUB)); box.addView(eh)
        box.addView(label("최대 4096px", 12f, C_SUB))
        dialog().setTitle("캔버스 크기").setView(box).setPositiveButton("만들기") { _, _ ->
            val w = ew.text.toString().toIntOrNull()?.coerceIn(16, 4096) ?: 1500
            val h = eh.text.toString().toIntOrNull()?.coerceIn(16, 4096) ?: 2000
            createAndOpen(w, h, null)
        }.setNegativeButton("취소", null).show()
    }

    private fun createAndOpen(w: Int, h: Int, image: android.graphics.Bitmap?) {
        val ctx = applicationContext
        val n = SimpleDateFormat("MMdd_HHmm", Locale.KOREA).format(Date())
        Toast.makeText(this, "캔버스를 만드는 중…", Toast.LENGTH_SHORT).show()
        ProjectStore.io.execute {
            val id = try {
                ProjectStore.create(ctx, w, h, "작품 $n", image)
            } catch (e: Throwable) {
                null
            }
            image?.recycle()
            runOnUiThread {
                if (id == null) Toast.makeText(this, "만들 수 없습니다 (메모리 부족)", Toast.LENGTH_LONG).show()
                else open(id)
            }
        }
    }

    private fun pickPhoto() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, reqPhoto)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqPhoto || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val ctx = applicationContext
        ProjectStore.io.execute {
            val b = try {
                ProjectStore.decodeUri(ctx, uri, 3000)
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                if (b == null) Toast.makeText(this, "이미지를 열 수 없습니다", Toast.LENGTH_SHORT).show()
                else createAndOpen(b.width, b.height, b)
            }
        }
    }
}
