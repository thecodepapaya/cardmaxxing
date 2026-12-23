package dev.thecodepapaya.cardmaxxing.ui.design

import android.app.Application
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every page of the component gallery (ui/design/Gallery.kt) in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*DesignGalleryScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/gallery_<page>_<variant>.png.
 *
 * Template for screen agents: copy this class, keep the three annotations, call [captureVariants] with your screen
 * composable fed from a preview state.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class DesignGalleryScreenshotTest : ScreenshotTest() {

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test
    fun galleryPages() {
        DesignGallery.pages.forEach { (name, page) -> captureVariants("gallery_$name", heightDp = if (name == "8_screen") 800 else 1000) { page() } }
    }
}
