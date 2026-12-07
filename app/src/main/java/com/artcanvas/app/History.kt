package com.artcanvas.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect

abstract class Action {
    abstract fun undo()
    abstract fun redo()
    open val bytes: Long get() = 0L
    open fun dispose() {}
}

class History(private val onChange: () -> Unit) {
    private val undos = ArrayList<Action>()
    private val redos = ArrayList<Action>()
    private val budget: Long = (Runtime.getRuntime().maxMemory() / 3).coerceIn(48L shl 20, 400L shl 20)
    private val maxSteps = 60

    val canUndo get() = undos.isNotEmpty()
    val canRedo get() = redos.isNotEmpty()

    fun push(a: Action) {
        undos.add(a)
        for (r in redos) r.dispose()
        redos.clear()
        trim()
        onChange()
    }

    fun undo(): Boolean {
        if (undos.isEmpty()) return false
        val a = undos.removeAt(undos.size - 1)
        a.undo()
        redos.add(a)
        onChange()
        return true
    }

    fun redo(): Boolean {
        if (redos.isEmpty()) return false
        val a = redos.removeAt(redos.size - 1)
        a.redo()
        undos.add(a)
        onChange()
        return true
    }

    fun clear() {
        for (a in undos) a.dispose()
        for (a in redos) a.dispose()
        undos.clear(); redos.clear()
        onChange()
    }

    private fun trim() {
        var total = undos.sumOf { it.bytes }
        while (undos.size > 1 && (undos.size > maxSteps || total > budget)) {
            val a = undos.removeAt(0)
            total -= a.bytes
            a.dispose()
        }
    }
}

/** 레이어의 사각 영역 픽셀 변경 */
class PixelAction(private val layer: Layer, private val rect: Rect, private val before: Bitmap, private val after: Bitmap) : Action() {
    private fun put(b: Bitmap) {
        Canvas(layer.bitmap).drawBitmap(b, rect.left.toFloat(), rect.top.toFloat(), Paints.src)
        layer.touch()
    }

    override fun undo() = put(before)
    override fun redo() = put(after)
    override val bytes: Long get() = before.byteCount.toLong() + after.byteCount.toLong()
    override fun dispose() {
        before.recycle(); after.recycle()
    }

    companion object {
        /** before 를 받아 현재 상태를 after 로 기록 */
        fun capture(layer: Layer, rect: Rect, before: Bitmap): PixelAction =
            PixelAction(layer, Rect(rect), before, Bmp.crop(layer.bitmap, rect))
    }
}

/** 레이어 목록 구조 변경 (추가/삭제/순서) */
class StructAction(
    private val doc: Document,
    private val before: List<Layer>, private val beforeActive: Int,
    private val after: List<Layer>, private val afterActive: Int
) : Action() {
    override fun undo() {
        doc.layers.clear(); doc.layers.addAll(before); doc.active = beforeActive
    }

    override fun redo() {
        doc.layers.clear(); doc.layers.addAll(after); doc.active = afterActive
    }

    override val bytes: Long
        get() {
            val extra = before.filter { it !in after } + after.filter { it !in before }
            return extra.sumOf { it.bitmap.byteCount.toLong() }
        }
}

class PropAction(private val layer: Layer, private val before: LayerProps, private val after: LayerProps) : Action() {
    override fun undo() = layer.applyProps(before)
    override fun redo() = layer.applyProps(after)
}

class SelectionAction(private val doc: Document, private val before: Bitmap?, private val after: Bitmap?) : Action() {
    override fun undo() = doc.setSelection(before)
    override fun redo() = doc.setSelection(after)
    override val bytes: Long get() = (before?.byteCount ?: 0).toLong() + (after?.byteCount ?: 0).toLong()
}

class FuncAction(private val u: () -> Unit, private val r: () -> Unit) : Action() {
    override fun undo() = u()
    override fun redo() = r()
}

class CompoundAction(private val list: List<Action>) : Action() {
    override fun undo() {
        for (i in list.indices.reversed()) list[i].undo()
    }

    override fun redo() {
        for (a in list) a.redo()
    }

    override val bytes: Long get() = list.sumOf { it.bytes }
    override fun dispose() {
        for (a in list) a.dispose()
    }
}
