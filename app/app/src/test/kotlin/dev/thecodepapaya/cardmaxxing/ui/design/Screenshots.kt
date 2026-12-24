package dev.thecodepapaya.cardmaxxing.ui.design

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import javax.imageio.ImageIO

/**
 * Base class for the JVM screenshot tests (ui-design.md section 10). Renders content to PNGs the way a phone shows
 * it: 360dp wide at 2x density, in four variants:
 *
 * - `<name>_dark.png` (the default theme)
 * - `<name>_light.png`
 * - `<name>_dark_font130.png` and `<name>_light_font130.png` (font scale 1.3, the accessibility check)
 *
 * [captureTight] renders one more, `<name>_w320_font200.png`: 320dp wide at font scale 2, where nothing may clip.
 *
 * [captureFilmstrip] renders motion: it stops Compose's clock, steps it through a list of times and lays the frames
 * side by side in one `motion_<name>.png`, so easing and choreography can be judged without a device.
 *
 * Files land in `app/build/outputs/roborazzi/`. Only written when recording: `./gradlew :app:recordRoborazziDebug`
 * (or `--tests` to narrow it). A plain `testDebugUnitTest` runs the same code without writing files, so the tests
 * also guard every state against crashes in composition.
 *
 * Why a compose test rule: rendering through Roborazzi's composable overload (a fresh activity per capture, with no
 * Compose idling) came out fully transparent for about a sixth of the images whenever several tests ran in one JVM.
 * The rule drives Compose's frame clock itself and waits for idle before every capture, and each variant gets a fresh
 * composition. Every image is then checked (the written PNG when recording, an in-memory capture otherwise): a blank
 * one (fully transparent, or one colour) fails the test at once, so a broken render can never be reviewed by mistake.
 *
 * Usage: extend this class, call [captureVariants] once or more per test. The Robolectric window is
 * [PHONE_QUALIFIERS] (360x800dp); a taller capture needs a taller window, set on the test method with
 * `@Config(qualifiers = "w360dp-h<height>dp-xhdpi")`. Motion is reduced so skeletons, entrances and counts are static.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
abstract class ScreenshotTest {

    @get:Rule val composeRule = createComposeRule()

    private var scene: Scene? by mutableStateOf(null)
    private var started = false
    private var serial = 0

    /** Captures [content] in the three variants. [heightDp] defaults to the window height and must not exceed it. */
    fun captureVariants(name: String, heightDp: Int? = null, content: @Composable () -> Unit) {
        ensureStarted()
        captureAll(name, heightDp, content)
    }

    /**
     * Captures [content] once at the tightest size the app is checked at: 320dp wide at font scale 2, dark theme
     * (`<name>_w320_font200.png`). Nothing may be clipped there; a sheet scrolls instead.
     */
    fun captureTight(name: String, heightDp: Int? = null, content: @Composable () -> Unit) {
        ensureStarted()
        captureAll(name, heightDp, content, listOf(tightVariant))
    }

    private fun ensureStarted() {
        if (!started) {
            started = true
            composeRule.setContent {
                val s = scene ?: return@setContent
                val windowHeight = LocalConfiguration.current.screenHeightDp
                val height = s.heightDp ?: windowHeight
                check(height <= windowHeight) {
                    "${s.name}: a ${height}dp capture needs @Config(qualifiers = \"w360dp-h${height}dp-xhdpi\") on the test (window is ${windowHeight}dp)"
                }
                key(s.serial) {
                    CardMaxxingTheme(darkTheme = s.variant.dark, reduceMotion = s.reduceMotion) {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, s.variant.fontScale)) {
                            Box(Modifier.testTag(ROOT_TAG).requiredSize(s.variant.widthDp.dp, height.dp).background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.TopStart) {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { s.content() }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun captureAll(name: String, heightDp: Int?, content: @Composable () -> Unit, shown: List<Variant> = variants) {
        shown.forEach { v ->
            val label = "${name}_${v.suffix}"
            val file = File("$OUTPUT_DIR/$label.png")
            render(Scene(serial++, name, heightDp, v, content))
            val before = if (file.exists()) file.lastModified() else -1L
            composeRule.onNodeWithTag(ROOT_TAG).captureRoboImage(file.path)
            val recorded = file.exists() && file.lastModified() != before
            val pixels = if (recorded) file.argb() else composeRule.onNodeWithTag(ROOT_TAG).captureToImage().argb()
            // No second try: a blank first frame is a bug in what was drawn, as it was for the picker sheets.
            blankProblem(pixels)?.let { error("$label: $it") }
        }
    }

    /** Shows [s] in a fresh composition and waits until Compose is idle and enter animations have finished. */
    private fun render(s: Scene) {
        scene = s
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(SETTLE_MS)
        composeRule.waitForIdle()
    }

    /**
     * Renders [content] with motion on and the clock stopped, then captures it at each of [frames] (ms after the
     * start) into one strip, `motion_<name>.png`, labelled with the times. Two ways to start:
     *
     * - No [action]: the frames show [content]'s first appearance (entrance, count-up); frame 0 is its first frame.
     * - With [action]: [content] first settles with motion on, then [action] runs at 0 ms (change a state, press a
     *   node with `composeRule.onNodeWithTag(…).performTouchInput { down(center) }`); [events] run later actions at
     *   their times (release the press). The strip shows what follows.
     *
     * The strip is written only when recording; a plain test run still drives every frame (guarding against crashes).
     */
    fun captureFilmstrip(
        name: String,
        frames: List<Long> = FILMSTRIP_FRAMES,
        heightDp: Int? = null,
        dark: Boolean = true,
        action: (() -> Unit)? = null,
        events: Map<Long, () -> Unit> = emptyMap(),
        content: @Composable () -> Unit,
    ) {
        ensureStarted()
        val clock = composeRule.mainClock
        val variant = Variant(if (dark) "dark" else "light", dark, 1f)
        val images = ArrayList<java.awt.image.BufferedImage>()
        try {
            if (action != null) {
                scene = Scene(serial++, name, heightDp, variant, content, reduceMotion = false)
                composeRule.waitForIdle()
                clock.advanceTimeBy(SETTLE_MS)
                composeRule.waitForIdle()
                clock.autoAdvance = false
                action()
            } else {
                // An empty frame of the same size first, so the window has drawn once before the clock stops.
                scene = Scene(serial++, name, heightDp, variant, {}, reduceMotion = false)
                composeRule.waitForIdle()
                clock.autoAdvance = false
                scene = Scene(serial++, name, heightDp, variant, content, reduceMotion = false)
            }
            clock.advanceTimeByFrame()
            var elapsed = 0L
            val pending = events.toSortedMap()
            frames.sorted().forEach { t ->
                while (pending.isNotEmpty() && pending.firstKey() <= t) {
                    val at = pending.firstKey()
                    if (at > elapsed) { clock.advanceTimeBy(at - elapsed); elapsed = at }
                    pending.remove(at)!!.invoke()
                }
                if (t > elapsed) { clock.advanceTimeBy(t - elapsed); elapsed = t }
                images += composeRule.onNodeWithTag(ROOT_TAG).captureToImage().toBuffered()
            }
        } finally {
            clock.autoAdvance = true
        }
        val strip = filmstrip(images, frames.sorted())
        check(blankProblem(strip.argb()) == null) { "motion_$name: the strip came out blank" }
        if (recording()) {
            File(OUTPUT_DIR).mkdirs()
            ImageIO.write(strip, "png", File("$OUTPUT_DIR/motion_$name.png"))
        }
    }

    private class Scene(
        val serial: Int,
        val name: String,
        val heightDp: Int?,
        val variant: Variant,
        val content: @Composable () -> Unit,
        val reduceMotion: Boolean = true,
    )
}

/** Default filmstrip times (ms): dense where most motion happens, then the landing. */
val FILMSTRIP_FRAMES = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L)

/** Whether Roborazzi is recording (`recordRoborazziDebug`), when PNGs are written. */
private fun recording(): Boolean =
    System.getProperty("roborazzi.test.record") == "true" || System.getProperty("roborazzi.record") == "true"

private fun ImageBitmap.toBuffered(): java.awt.image.BufferedImage {
    val px = argb()
    return java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, width, height, px, 0, width) }
}

private fun java.awt.image.BufferedImage.argb(): IntArray = IntArray(width * height).also { getRGB(0, 0, width, height, it, 0, width) }

/** Lays [frames] side by side on a neutral grey, each labelled with its time. */
private fun filmstrip(frames: List<java.awt.image.BufferedImage>, times: List<Long>): java.awt.image.BufferedImage {
    val gap = 16
    val label = 56
    val w = frames.maxOf { it.width }
    val h = frames.maxOf { it.height }
    val out = java.awt.image.BufferedImage(frames.size * (w + gap) + gap, h + label + gap, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = java.awt.Color(0x3A, 0x3B, 0x40)
    g.fillRect(0, 0, out.width, out.height)
    g.font = java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 30)
    frames.forEachIndexed { i, img ->
        val x = gap + i * (w + gap)
        g.color = java.awt.Color(0xE8, 0xE8, 0xEC)
        g.drawString("${times[i]} ms", x + 4, 40)
        g.drawImage(img, x, label, null)
    }
    g.dispose()
    return out
}

/** Why an image counts as blank (every pixel fully transparent, or one colour: only the background drew), or null. */
fun blankProblem(argb: IntArray): String? {
    if (argb.isEmpty()) return "empty image"
    if (argb.none { (it ushr 24) != 0 }) return "blank screenshot (fully transparent)"
    val first = argb[0]
    if (argb.all { it == first }) return "blank screenshot (a single colour, nothing drew)"
    return null
}

private fun File.argb(): IntArray = ImageIO.read(this).let { img -> IntArray(img.width * img.height).also { img.getRGB(0, 0, img.width, img.height, it, 0, img.width) } }

private fun ImageBitmap.argb(): IntArray {
    val map = toPixelMap()
    return IntArray(width * height) { i -> map[i % width, i / width].toArgb() }
}

const val OUTPUT_DIR = "build/outputs/roborazzi"

private const val ROOT_TAG = "screenshot-root"

private const val SETTLE_MS = 2_000L

/** Robolectric device for [ScreenshotTest]: a 360x800dp phone at xhdpi (2x). */
const val PHONE_QUALIFIERS = "w360dp-h800dp-xhdpi"

private class Variant(val suffix: String, val dark: Boolean, val fontScale: Float, val widthDp: Int = 360)

/** The narrowest phone at the largest text the app is checked at (ui-design.md section 9). */
private val tightVariant = Variant("w320_font200", dark = true, fontScale = 2f, widthDp = 320)

private val variants = listOf(
    Variant("dark", dark = true, fontScale = 1f),
    Variant("light", dark = false, fontScale = 1f),
    Variant("dark_font130", dark = true, fontScale = 1.3f),
    Variant("light_font130", dark = false, fontScale = 1.3f),
)

