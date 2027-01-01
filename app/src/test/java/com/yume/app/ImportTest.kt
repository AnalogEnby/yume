package com.yume.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.yume.app.data.AppSettings
import com.yume.app.data.ImageImport
import com.yume.app.data.ProjectStore
import com.yume.app.engine.BrushAssets
import com.yume.app.engine.DrawingEngine
import com.yume.app.engine.ForeignBrushes
import com.yume.app.engine.TileFile
import com.yume.app.engine.TileStoreConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ImportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        BrushAssets.root = context.filesDir
        TileStoreConfig.useSparseLayers = true
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((n, d) in files) { z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() } }
    }.toByteArray()

    private val tip: ByteArray by lazy {
        val b = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (y in 0 until 32) for (x in 0 until 32) b.setPixel(x, y, if (x in 8..23 && y in 8..23) Color.WHITE else Color.BLACK)
        BrushAssets.pngBytes(b)
    }
    private fun brush() = zip("Shape.png" to tip, "QuickLook/Thumbnail.png" to tip, "Reset/Shape.png" to tip, "Sub01/Shape.png" to tip)
    private fun groups(bytes: ByteArray, name: String) =
        ForeignBrushes.import(bytes, name, context.cacheDir).presets.map { it.group to it.name }

    @Test fun libraryOfBrushFilesKeepsItsSets() {
        val lib = zip(
            ".procreate_meta" to byteArrayOf(1), "__MACOSX/Inks/._A.brush" to byteArrayOf(1),
            "Inks/A.brush" to brush(), "Inks/B.brush" to brush(), "Inking/C.brush" to brush(),
            "Inks/Broken.brush" to byteArrayOf(1, 2, 3)
        )
        val r = ForeignBrushes.import(lib, "Pack.brushlibrary", context.cacheDir)
        // "Inking" is a built-in group that changes how brushes paint.
        assertEquals(listOf("Inks" to "A", "Inks" to "B", "Inking (imported)" to "C"), r.presets.map { it.group to it.name })
        assertEquals("Imported 3 Procreate brushes in 2 sets. 1 could not be read.", r.note)
        assertTrue(r.presets.all { it.shapeId.isNotEmpty() })
    }

    @Test fun libraryOfSetFilesAndFoldersKeepsItsSets() {
        val a = "00000000-0000-0000-0000-00000000000A"
        val b = "00000000-0000-0000-0000-00000000000B"
        val plist = "<plist><dict><key>brushes</key><array><string>$b</string><string>$a</string></array>" +
            "<key>name</key><string>Salt &amp; Ink</string></dict></plist>"
        val set = arrayOf("$a/Shape.png" to tip, "$b/Shape.png" to tip, "$b/Sub01/Shape.png" to tip, "brushset.plist" to plist.toByteArray())
        assertEquals(listOf("Salt & Ink", "Salt & Ink"), groups(zip(*set), "file.brushset").map { it.first })
        assertEquals(listOf("Salt & Ink", "Salt & Ink"), groups(zip("Any.brushset" to zip(*set)), "L.brushlibrary").map { it.first })
        assertEquals(
            listOf("Salt & Ink", "Salt & Ink"),
            groups(zip(*set.map { ("Folder/" + it.first) to it.second }.toTypedArray()), "L.brushlibrary").map { it.first }
        )
        assertEquals(listOf("Clouds"), groups(zip("Clouds/$a/Shape.png" to tip), "L.brushlibrary").map { it.first })
    }

    @Test fun setOfBrushFilesAndSingleBrush() {
        assertEquals(listOf("New Set" to "A"), groups(zip("A.brush" to brush()), "New Set.brushset"))
        assertEquals(listOf("Imported" to "Solo"), groups(brush(), "Solo.brush"))
    }

    @Test fun pictureBecomesArtworkTurnedUpright() {
        val store = ProjectStore(context)
        val src = Bitmap.createBitmap(300, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
            for (y in 0 until 20) for (x in 0 until 150) setPixel(x, y, Color.BLUE)
        }
        val f = File(context.cacheDir, "p.jpg")
        f.outputStream().use { src.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        ExifInterface(f.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        assertTrue(ImageImport.isImage(f))
        val r = ImageImport.importAsProject(store, f, "Photo")
        assertEquals(20 to 300, r.width to r.height)
        val p = store.loadProject(r.id)!!
        assertEquals("Photo", p.name)
        val px = TileFile.decodeFull(p.layers.single().file!!)!!
        // Turned a quarter clockwise, the left end is at the top.
        assertTrue(Color.blue(px.getPixel(10, 10)) > 200)
        assertTrue(Color.red(px.getPixel(10, 290)) > 200)
        assertFalse(ImageImport.isImage(File(context.cacheDir, "no.txt").apply { writeText("no") }))
    }

    @Test fun fingerPaintingIsAnAppSettingAProjectCanOverride() {
        AppSettings.init(context)
        AppSettings.setFingerPaintingValue(false)
        AppSettings.init(context)
        assertFalse(AppSettings.fingerPainting)
        val engine = DrawingEngine(64, 64)
        engine.loadExtras(engine.extrasJson())
        assertNull(engine.fingerPaint)
        engine.fingerPaint = true
        val again = DrawingEngine(64, 64).apply { loadExtras(engine.extrasJson()) }
        assertEquals(true, again.fingerPaint)
        AppSettings.setFingerPaintingValue(true)
    }
}
