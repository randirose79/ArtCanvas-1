package com.artcanvas.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class ProjectInfo(val id: String, val name: String, val w: Int, val h: Int, val modified: Long, val thumb: File)

/** 저장 직전 UI 스레드에서 떠 둔 스냅샷 */
class SaveJob(val json: JSONObject, val layerFiles: List<Pair<String, Bitmap?>>, val thumb: Bitmap)

object ProjectStore {
    /** 모든 파일 입출력은 이 단일 스레드에서 순서대로 */
    val io: ExecutorService = Executors.newSingleThreadExecutor()

    fun root(ctx: Context): File = File(ctx.filesDir, "projects").also { it.mkdirs() }
    fun dir(ctx: Context, id: String): File = File(root(ctx), id)

    fun list(ctx: Context): List<ProjectInfo> {
        val out = ArrayList<ProjectInfo>()
        root(ctx).listFiles()?.forEach { d ->
            val f = File(d, "doc.json")
            if (!f.exists()) return@forEach
            try {
                val o = JSONObject(f.readText())
                out.add(ProjectInfo(d.name, o.optString("name", "무제"), o.getInt("w"), o.getInt("h"),
                    o.optLong("modified", f.lastModified()), File(d, "thumb.png")))
            } catch (_: Exception) {
            }
        }
        out.sortByDescending { it.modified }
        return out
    }

    fun newId(): String = "p" + System.currentTimeMillis()

    /** 새 작품 만들기 (io 스레드에서 호출) */
    fun create(ctx: Context, w: Int, h: Int, name: String, image: Bitmap? = null): String {
        val id = newId()
        val doc = Document(w, h)
        doc.name = name
        val l = doc.addLayer("레이어 1", 0)
        if (image != null) {
            Canvas(l.bitmap).drawBitmap(image, null, android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            l.name = "사진"
        }
        write(ctx, id, snapshot(doc, ctx, id))
        doc.layers.forEach { it.bitmap.recycle() }
        return id
    }

    fun snapshot(doc: Document, ctx: Context, id: String): SaveJob {
        val d = dir(ctx, id)
        val o = JSONObject()
        o.put("w", doc.width); o.put("h", doc.height); o.put("name", doc.name)
        o.put("bg", doc.bgColor.toLong() and 0xFFFFFFFFL); o.put("bgVisible", doc.bgVisible)
        o.put("active", doc.active); o.put("modified", System.currentTimeMillis())
        val arr = JSONArray()
        val files = ArrayList<Pair<String, Bitmap?>>()
        for (l in doc.layers) {
            val fname = "L_${l.uid}.png"
            arr.put(JSONObject().apply {
                put("uid", l.uid); put("file", fname); put("name", l.name); put("visible", l.visible)
                put("opacity", l.opacity.toDouble()); put("blend", l.blend.name); put("clip", l.clipping)
                put("lock", l.alphaLock)
            })
            val needs = l.version != l.savedVersion || !File(d, fname).exists()
            files.add(fname to if (needs) l.bitmap.copy(Bitmap.Config.ARGB_8888, false) else null)
            l.savedVersion = l.version
        }
        o.put("layers", arr)
        val s = (400f / maxOf(doc.width, doc.height)).coerceAtMost(1f)
        return SaveJob(o, files, doc.composite(true, s))
    }

    fun write(ctx: Context, id: String, job: SaveJob) {
        val d = dir(ctx, id)
        d.mkdirs()
        for ((name, bmp) in job.layerFiles) {
            if (bmp == null) continue
            val tmp = File(d, "$name.tmp")
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(File(d, name))
            bmp.recycle()
        }
        FileOutputStream(File(d, "thumb.png")).use { job.thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
        job.thumb.recycle()
        val tmp = File(d, "doc.json.tmp")
        tmp.writeText(job.json.toString())
        tmp.renameTo(File(d, "doc.json"))
        // 더 이상 쓰지 않는 레이어 파일 정리
        val keep = job.layerFiles.map { it.first }.toSet()
        d.listFiles()?.forEach { f ->
            if (f.name.startsWith("L_") && f.name.endsWith(".png") && f.name !in keep) f.delete()
        }
    }

    fun load(ctx: Context, id: String): Document? {
        val d = dir(ctx, id)
        val f = File(d, "doc.json")
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        val doc = Document(o.getInt("w"), o.getInt("h"))
        doc.name = o.optString("name", "무제")
        doc.bgColor = o.optLong("bg", 0xFFFFFFFFL).toInt()
        doc.bgVisible = o.optBoolean("bgVisible", true)
        val arr = o.getJSONArray("layers")
        val opts = BitmapFactory.Options().apply {
            inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false
        }
        for (i in 0 until arr.length()) {
            val lo = arr.getJSONObject(i)
            val file = File(d, lo.getString("file"))
            var bmp: Bitmap? = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath, opts) else null
            if (bmp == null || bmp.width != doc.width || bmp.height != doc.height || !bmp.isMutable) {
                val blank = doc.newBitmap()
                if (bmp != null) {
                    Canvas(blank).drawBitmap(bmp, 0f, 0f, null); bmp.recycle()
                }
                bmp = blank
            }
            val l = Layer(bmp!!, lo.optString("name", "레이어"))
            l.uid = lo.optString("uid", l.uid)
            l.visible = lo.optBoolean("visible", true)
            l.opacity = lo.optDouble("opacity", 1.0).toFloat()
            l.blend = try {
                BlendMode.valueOf(lo.optString("blend", "SRC_OVER"))
            } catch (_: Exception) {
                BlendMode.SRC_OVER
            }
            l.clipping = lo.optBoolean("clip", false)
            l.alphaLock = lo.optBoolean("lock", false)
            l.savedVersion = l.version
            doc.layers.add(l)
        }
        if (doc.layers.isEmpty()) doc.addLayer("레이어 1", 0)
        doc.active = o.optInt("active", 0).coerceIn(0, doc.layers.size - 1)
        return doc
    }

    fun delete(ctx: Context, id: String) {
        dir(ctx, id).deleteRecursively()
    }

    fun duplicate(ctx: Context, id: String): String {
        val nid = newId()
        dir(ctx, id).copyRecursively(dir(ctx, nid), overwrite = true)
        val jf = File(dir(ctx, nid), "doc.json")
        val o = JSONObject(jf.readText())
        o.put("name", o.optString("name", "무제") + " 복사")
        o.put("modified", System.currentTimeMillis())
        jf.writeText(o.toString())
        return nid
    }

    fun rename(ctx: Context, id: String, name: String) {
        val jf = File(dir(ctx, id), "doc.json")
        val o = JSONObject(jf.readText())
        o.put("name", name)
        jf.writeText(o.toString())
    }

    /** 사진 앱(갤러리)에 저장. 성공하면 Uri */
    fun exportToGallery(ctx: Context, bmp: Bitmap, name: String, jpeg: Boolean): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name + if (jpeg) ".jpg" else ".png")
            put(MediaStore.Images.Media.MIME_TYPE, if (jpeg) "image/jpeg" else "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ArtCanvas")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            cr.openOutputStream(uri)?.use {
                bmp.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, if (jpeg) 95 else 100, it)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            cr.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            return null
        }
    }

    /** 이미지 Uri 를 최대 변 길이 제한으로 읽기 */
    fun decodeUri(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
        val cr = ctx.contentResolver
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bo) }
        if (bo.outWidth <= 0) return null
        var sample = 1
        while (bo.outWidth / sample > maxSide * 2 || bo.outHeight / sample > maxSide * 2) sample *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val s = minOf(1f, maxSide / maxOf(b.width, b.height).toFloat())
        if (s >= 1f) return b
        val r = Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        if (r !== b) b.recycle()
        return r
    }
}
