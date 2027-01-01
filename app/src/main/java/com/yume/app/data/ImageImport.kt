package com.yume.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import com.yume.app.engine.DocumentSnapshot
import com.yume.app.engine.LayerBlend
import com.yume.app.engine.LayerSnapshotData
import com.yume.app.engine.MemoryBudget
import com.yume.app.engine.TileFile
import com.yume.app.engine.TileStoreConfig
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** Why a picture could not become an artwork, in words for the user. */
class ImageImportException(message: String) : Exception(message)

/** A picture (PNG, JPEG, WebP, HEIC…) as a new artwork of its own size, with the picture as its one layer. */
object ImageImport {
    /** [width] x [height] of the artwork; [reduced]: smaller than the file, which did not fit. */
    class Result(val id: String, val width: Int, val height: Int, val reduced: Boolean)

    fun isImage(file: File): Boolean = bounds(file) != null

    private fun bounds(file: File): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    fun importAsProject(store: ProjectStore, file: File, title: String): Result {
        val (fullW, fullH) = bounds(file) ?: throw ImageImportException("That picture could not be read")
        // The decoded picture may take a third of the heap; a larger one is read at 1/2, 1/4…
        val maxPixels = Runtime.getRuntime().maxMemory() / 3 / 4
        var sample = 1
        while (max(fullW, fullH) / sample > MemoryBudget.MAX_SPARSE_EDGE ||
            (fullW.toLong() / sample) * (fullH / sample) > maxPixels
        ) sample *= 2
        var src: Bitmap? = null
        while (src == null) {
            try {
                src = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
                }) ?: throw ImageImportException("That picture could not be read")
            } catch (e: OutOfMemoryError) {
                sample *= 2
                if (sample > 64) throw ImageImportException("Not enough memory for that picture")
            }
        }
        // Photos are stored as the sensor saw them, with a note how to turn them.
        val turn = Matrix()
        val sideways = orient(file, turn, src.width.toFloat(), src.height.toFloat())
        val w = if (sideways) src.height else src.width
        val h = if (sideways) src.width else src.height
        if (!MemoryBudget.fitsDocument(w, h, 1)) {
            src.recycle()
            throw ImageImportException(MemoryBudget.documentRefusal(w, h, 1))
        }

        val id = UUID.randomUUID().toString()
        val dir = store.projectDir(id).apply { mkdirs() }
        try {
            val layer = File(dir, "layer_0.${TileFile.EXT}")
            writeLayer(layer, src, turn, w, h)
            val picture = src
            store.saveProject(id, DocumentSnapshot(
                title = title, width = w, height = h,
                // A see-through picture stays see-through; others get the white of a new canvas.
                background = if (src.hasAlpha()) 0 else 0xFFFFFFFF.toInt(),
                activeIndex = 0,
                layers = listOf(LayerSnapshotData(title, null, 1f, LayerBlend.Normal, true, false, file = layer)),
                composeThumb = { maxPx ->
                    val s = min(1f, maxPx.toFloat() / max(w, h))
                    Bitmap.createBitmap(max(1, (w * s).toInt()), max(1, (h * s).toInt()), Bitmap.Config.ARGB_8888).also {
                        Canvas(it).drawBitmap(
                            picture, Matrix(turn).apply { postScale(s, s) },
                            Paint(Paint.FILTER_BITMAP_FLAG)
                        )
                    }
                }
            ))
            if (!File(dir, "manifest.json").exists()) throw ImageImportException("That picture could not be saved")
            return Result(id, w, h, sample > 1)
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw when (e) {
                is ImageImportException -> e
                is OutOfMemoryError -> ImageImportException("Not enough memory for that picture")
                else -> ImageImportException("That picture could not be saved")
            }
        } finally {
            src.recycle()
        }
    }

    /** Sets [m] to turn a [w] x [h] picture upright; true when that swaps its sides. */
    private fun orient(file: File, m: Matrix, w: Float, h: Float): Boolean {
        val o = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        // The matrix as rows: x' = a x + b y + c, y' = d x + e y + f.
        fun set(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) =
            m.setValues(floatArrayOf(a, b, c, d, e, f, 0f, 0f, 1f))
        when (o) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> set(-1f, 0f, w, 0f, 1f, 0f)
            ExifInterface.ORIENTATION_ROTATE_180 -> set(-1f, 0f, w, 0f, -1f, h)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> set(1f, 0f, 0f, 0f, -1f, h)
            ExifInterface.ORIENTATION_TRANSPOSE -> set(0f, 1f, 0f, 1f, 0f, 0f)
            ExifInterface.ORIENTATION_ROTATE_90 -> set(0f, -1f, h, 1f, 0f, 0f)
            ExifInterface.ORIENTATION_TRANSVERSE -> set(0f, -1f, h, -1f, 0f, w)
            ExifInterface.ORIENTATION_ROTATE_270 -> set(0f, 1f, 0f, -1f, 0f, w)
            else -> return false
        }
        return o >= ExifInterface.ORIENTATION_TRANSPOSE
    }

    /** Draws the turned picture tile by tile, so it is never held twice. */
    private fun writeLayer(file: File, src: Bitmap, turn: Matrix, w: Int, h: Int) {
        val ts = TileStoreConfig.tileSize
        val cols = (w + ts - 1) / ts
        val tiles = HashMap<Pair<Int, Int>, Bitmap>()
        try {
            TileFile.write(file, w, h, ts, 0) { ty ->
                val th = min(ts, h - ty * ts)
                Array(cols) { tx ->
                    val tw = min(ts, w - tx * ts)
                    val tile = tiles.getOrPut(tw to th) { Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888) }
                    tile.eraseColor(0)
                    Canvas(tile).drawBitmap(src, Matrix(turn).apply { postTranslate(-tx * ts.toFloat(), -ty * ts.toFloat()) }, null)
                    val bytes = ByteArray(tile.byteCount)
                    tile.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
                    if (bytes.all { it == 0.toByte() }) TileFile.TileData(TileFile.KIND_DEFAULT, null)
                    else TileFile.TileData(TileFile.KIND_PIXELS, bytes)
                }
            }
        } finally {
            tiles.values.forEach { it.recycle() }
        }
    }
}
