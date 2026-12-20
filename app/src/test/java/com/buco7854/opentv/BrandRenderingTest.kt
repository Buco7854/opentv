package com.buco7854.opentv

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandRenderingTest {
    @Test
    fun launcherArtworkFitsInsideTheAdaptiveIconSafeCircle() {
        // A 108dp adaptive layer has a 66dp safe diameter. Sample at twice that resolution.
        for (resource in listOf(R.drawable.ic_launcher_foreground, R.drawable.ic_launcher_monochrome)) {
            val layer = render(resource, 216, 216)
            var painted = 0
            for (y in 0 until layer.height) for (x in 0 until layer.width) {
                if (Color.alpha(layer.getPixel(x, y)) == 0) continue
                val dx = x + 0.5 - 108
                val dy = y + 0.5 - 108
                assertTrue("Clipped artwork at ($x, $y)", dx * dx + dy * dy <= 66 * 66)
                painted++
            }
            assertTrue("Empty launcher artwork", painted > 0)
        }
    }

    @Test
    fun launcherAndTvBannerRenderFromPackagedResources() {
        val icon = render(R.mipmap.ic_launcher, 192, 192)
        val banner = render(R.drawable.tv_banner, 640, 360)
        assertTrue(Color.alpha(icon.getPixel(96, 96)) > 0)
        assertTrue(Color.alpha(banner.getPixel(320, 180)) > 0)
    }

    private fun render(resource: Int, width: Int, height: Int): Bitmap {
        val app = RuntimeEnvironment.getApplication()
        val drawable = requireNotNull(app.getDrawable(resource))
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(Canvas(bitmap))
        System.getenv("OPENTV_SCREENSHOT_DIR")?.let { directory ->
            val name = app.resources.getResourceEntryName(resource)
            File(directory).mkdirs()
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return bitmap
    }
}
