package app.cccompare.android.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcCompareTheme
import com.github.takahirom.roborazzi.captureRoboImage

/**
 * Renders [content] on the JVM to PNGs, the way a phone would show it (ui-design.md section 10):
 * 360x[heightDp]dp at 2x density, in three variants:
 *
 * - `<name>_light.png`
 * - `<name>_dark.png`
 * - `<name>_light_font130.png` (font scale 1.3, the accessibility check)
 *
 * Files land in `app/build/outputs/roborazzi/`. Only written when recording:
 * `./gradlew :app:recordRoborazziDebug` (or `--tests` to narrow it). A plain `testDebugUnitTest` runs the same code
 * without writing files, so the test also guards against crashes in composition.
 *
 * Call from a Robolectric test annotated like [DesignGalleryScreenshotTest]. Motion is reduced so skeletons and
 * number rolls are static.
 */
fun captureVariants(name: String, heightDp: Int = 800, content: @Composable () -> Unit) {
    variants.forEach { v ->
        captureRoboImage(filePath = "$OUTPUT_DIR/${name}_${v.suffix}.png") {
            CcCompareTheme(darkTheme = v.dark, reduceMotion = true) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, v.fontScale)) {
                    Box(Modifier.size(360.dp, heightDp.dp).background(MaterialTheme.colorScheme.background)) {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { content() }
                    }
                }
            }
        }
    }
}

const val OUTPUT_DIR = "build/outputs/roborazzi"

/** Robolectric device for [captureVariants]: a 360x800dp phone at xhdpi (2x). */
const val PHONE_QUALIFIERS = "w360dp-h800dp-xhdpi"

private class Variant(val suffix: String, val dark: Boolean, val fontScale: Float)

private val variants = listOf(
    Variant("light", dark = false, fontScale = 1f),
    Variant("dark", dark = true, fontScale = 1f),
    Variant("light_font130", dark = false, fontScale = 1.3f),
)
