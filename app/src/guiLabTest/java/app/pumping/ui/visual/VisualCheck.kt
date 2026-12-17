package app.pumping.ui.visual

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import java.io.File

/**
 * Visual regression check (docs/gui/VISUAL_REGRESSION.md).
 *
 * Captures the composed root with Robolectric native graphics and compares it with the reviewed reference PNG in
 * `src/guiLabTest/visual-baselines/`. A pixel differs when any channel differs by more than [CHANNEL_TOLERANCE]; the
 * case fails when the image size differs or more than [MAX_DIFF_FRACTION] of pixels differ. Unchanged reruns on the
 * reference environment produce identical pixels (measured: 0 differing pixels), so the small allowance only absorbs
 * anti-aliasing noise; a 1dp shift, a color role change or a missing element changes thousands of pixels.
 *
 * Reference images are written only when the build runs with `-PvisualRecord=true`. The check itself never
 * refreshes them, and a missing reference is a failure, not an automatic recording.
 */
object VisualCheck {
    const val CHANNEL_TOLERANCE = 3
    const val MAX_DIFF_FRACTION = 0.0001

    private val moduleDir = listOf(File("."), File("app")).first { File(it, "src/guiLabTest").isDirectory }
    val referenceDir = File(moduleDir, "src/guiLabTest/visual-baselines")
    val outputDir = File(moduleDir, "build/visual-regression")
    val recording get() = System.getProperty("visual.record") == "true"

    data class Result(val name: String, val differing: Int, val total: Int, val message: String?)

    fun compare(name: String, actual: Bitmap): Result {
        outputDir.mkdirs(); referenceDir.mkdirs()
        val reference = File(referenceDir, "$name.png")
        File(outputDir, "$name-actual.png").outputStream().use { actual.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (recording) {
            reference.outputStream().use { actual.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return Result(name, 0, actual.width * actual.height, null)
        }
        if (!reference.isFile) return Result(name, -1, 0,
            "No reference for '$name'. Review the capture in ${outputDir.path}, then record deliberately with -PvisualRecord=true.")
        val expected = BitmapFactory.decodeFile(reference.path)
        reference.copyTo(File(outputDir, "$name-reference.png"), overwrite = true)
        if (expected.width != actual.width || expected.height != actual.height)
            return Result(name, -1, 0, "'$name' size changed: reference ${expected.width}x${expected.height}, actual ${actual.width}x${actual.height}")
        val w = actual.width; val h = actual.height
        val a = IntArray(w * h).also { actual.getPixels(it, 0, w, 0, 0, w, h) }
        val e = IntArray(w * h).also { expected.getPixels(it, 0, w, 0, 0, w, h) }
        val diff = IntArray(w * h)
        var differing = 0
        for (i in a.indices) {
            val p = a[i]; val q = e[i]
            val delta = maxOf(Math.abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)), Math.abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)),
                Math.abs((p and 0xFF) - (q and 0xFF)), Math.abs((p ushr 24) - (q ushr 24)))
            if (delta > CHANNEL_TOLERANCE) { differing++; diff[i] = 0xFFFF0040.toInt() }
            else { val g = ((q shr 16 and 0xFF) + (q shr 8 and 0xFF) + (q and 0xFF)) / 3 / 3 + 40; diff[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
        }
        if (differing > 0) Bitmap.createBitmap(diff, w, h, Bitmap.Config.ARGB_8888)
            .let { b -> File(outputDir, "$name-diff.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val fraction = differing.toDouble() / (w * h)
        return Result(name, differing, w * h,
            if (fraction > MAX_DIFF_FRACTION) "'$name' differs from its reference in $differing of ${w * h} pixels " +
                "(${"%.3f".format(fraction * 100)}%); see ${outputDir.path}/$name-diff.png" else null)
    }
}

/** Captures the root and checks it against the reference; throws with readable paths on a meaningful difference. */
fun ComposeContentTestRule.verifyVisual(name: String) {
    waitForIdle()
    val image = onRoot().captureToImage().asAndroidBitmap()
    val result = VisualCheck.compare(name, image)
    println("VISUAL $name: ${if (VisualCheck.recording) "recorded" else "differing=${result.differing}/${result.total}"}")
    if (result.message != null) throw AssertionError(result.message)
}
