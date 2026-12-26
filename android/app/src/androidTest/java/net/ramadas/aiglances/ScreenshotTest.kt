package net.ramadas.aiglances

import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.SystemClock
import android.view.inspector.WindowInspector
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.ui.MainActivity
import net.ramadas.aiglances.ui.WidgetEditorActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Uses the app and the launcher like a person would, with the sample accounts in [Demo], and saves what they look like.
 * `connectedDebugAndroidTest` copies the PNGs to `app/build/outputs/connected_android_test_additional_output/`.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val state: AppState get() = runBlocking { app.store.data.first() }

    @get:Rule
    val testName = TestName()

    @Before
    fun setUp() {
        device.setOrientationNatural()
        runBlocking {
            Demo.clear(app)
            Demo.start(app)
        }
    }

    @After
    fun tearDown() {
        device.executeShellCommand("cmd uimode night no")
    }

    @Test
    fun appScreens() {
        // A new emulator only gets its dynamic colors once a wallpaper is set.
        wallpaper(dark = false)
        for (night in listOf(false, true)) {
            device.executeShellCommand("cmd uimode night " + if (night) "yes" else "no")
            val suffix = if (night) "-dark" else ""
            open(MainActivity.intent(app))
            find(By.text("OpenCode Go"))
            save("settings$suffix")
            scrollTo("Privacy policy")
            find(By.text("Source code"))
            save("settings-about$suffix")
            open(MainActivity.intent(app, ProviderId.COPILOT))
            find(By.text("Replace key"))
            save("provider-connected$suffix")
            open(MainActivity.intent(app, ProviderId.CLAUDE))
            find(By.textContains("Anthropic"))
            save("provider-unavailable$suffix")
            open(WidgetEditorActivity.create(app, WidgetKind.SQUARE))
            find(By.text("Limit to show"))
            save("editor-square$suffix")
            open(WidgetEditorActivity.create(app, WidgetKind.LIST))
            scrollTo("Glass").click()
            SystemClock.sleep(1_000)
            save("editor-list-glass$suffix")
        }
    }

    /** A widget set up in the app keeps its settings when the launcher places it, and its refresh button works. */
    @Test
    fun widgetsOnHomeScreen() {
        for (theme in WidgetTheme.entries) {
            for (kind in WidgetKind.entries) {
                val before = app.updater.placed().keys
                open(WidgetEditorActivity.create(app, kind))
                if (theme == WidgetTheme.GLASS) scrollTo("Glass").click()
                find(By.text("Add")).click()
                find(By.text(Pattern.compile("add to home screen|add automatically", Pattern.CASE_INSENSITIVE))).click()
                waitUntil("$theme $kind was not placed") { app.updater.placed().size > before.size }
                val id = (app.updater.placed().keys - before).single()
                waitUntil("$theme $kind lost its settings") { state.widgets[id]?.theme == theme }
                assertEquals(kind, state.widgets.getValue(id).kind)
            }
        }

        for (dark in listOf(false, true)) {
            wallpaper(dark)
            firstPage()
            repeat(PAGES) { page ->
                save("home-" + (if (dark) "dark" else "light") + "-${page + 1}")
                nextPage()
            }
        }

        firstPage()
        repeat(PAGES) { if (!device.hasObject(By.desc("Refresh"))) nextPage() }
        val tapped = System.currentTimeMillis()
        find(By.desc("Refresh")).click()
        waitUntil("The refresh button did nothing") { state.usage.values.any { it.fetchedAt >= tapped } }

        open(MainActivity.intent(app))
        find(By.textContains("every 30 min"))
        save("settings-with-widgets")
    }

    /**
     * The default setup, against a real companion server with made-up figures. The script that starts it passes its
     * address and token as `serverUrl` and `serverToken`.
     */
    @Test
    fun companionServer() {
        val arguments = InstrumentationRegistry.getArguments()
        val url = arguments.getString("serverUrl")
        val token = arguments.getString("serverToken")
        assumeTrue("No companion server to test with", url != null && token != null)
        wallpaper(dark = false)
        runBlocking { Demo.clear(app) }
        open(MainActivity.intent(app))
        find(By.text("Set up the server"))
        save("server-start")

        // Like a camera that read the server's QR code.
        fun link(token: String) = Intent(Intent.ACTION_VIEW, "aiglances://server?url=${Uri.encode(url)}&token=$token".toUri())
        open(link("x".repeat(43)))
        find(By.text(url!!))
        saveSecure("server-setup")
        find(By.text("Connect")).click()
        find(By.textContains("rejected the token"))
        assertEquals(null, state.server)
        open(link(token!!))
        find(By.text("Connect")).click()
        waitUntil("The server's providers didn't appear") { state.accounts.size == 10 }
        assertEquals(true, state.accounts.values.all { it.fromServer })

        for (night in listOf(false, true)) {
            device.executeShellCommand("cmd uimode night " + if (night) "yes" else "no")
            val suffix = if (night) "-dark" else ""
            open(MainActivity.intent(app))
            find(By.text("Claude"))
            save("server-connected$suffix")
            repeat(3) { device.swipe(device.displayWidth / 2, device.displayHeight * 8 / 10, device.displayWidth / 2, device.displayHeight * 2 / 10, 15) }
            find(By.textContains("isn't installed on the server"))
            save("server-more$suffix")
            open(MainActivity.serverIntent(app))
            find(By.text("Change"))
            save("server-sheet$suffix")
            open(MainActivity.intent(app, ProviderId.ANTIGRAVITY))
            find(By.text("Server settings"))
            save("server-provider$suffix")
        }
        device.executeShellCommand("cmd uimode night no")

        val before = app.updater.placed().keys
        open(WidgetEditorActivity.create(app, WidgetKind.LIST))
        find(By.text("Add")).click()
        find(By.text(Pattern.compile("add to home screen|add automatically", Pattern.CASE_INSENSITIVE))).click()
        waitUntil("The list was not placed") { app.updater.placed().size > before.size }
        firstPage()
        repeat(PAGES) { page ->
            save("server-home-${page + 1}")
            nextPage()
        }
    }

    /** The one without widgets. The home button may only return to the page that was open last, so swipe back. */
    private fun firstPage() {
        device.pressHome()
        SystemClock.sleep(1_500)
        repeat(PAGES) { if (device.hasObject(By.desc("Refresh"))) swipe(from = 1, to = 9) }
    }

    private fun nextPage() = swipe(from = 9, to = 1)

    /** Between tenths of the screen's width. */
    private fun swipe(from: Int, to: Int) {
        val y = device.displayHeight * 2 / 3
        device.swipe(device.displayWidth * from / 10, y, device.displayWidth * to / 10, y, 20)
        SystemClock.sleep(1_500)
    }

    private fun open(intent: Intent) {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        // The key sheet and the lists move into place.
        SystemClock.sleep(1_500)
        device.waitForIdle()
    }

    private fun find(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), 20_000) ?: fail("$selector is not on screen")

    private fun scrollTo(text: String): UiObject2 {
        find(By.scrollable(true)).takeIf { !device.hasObject(By.text(text)) }?.scrollUntil(Direction.DOWN, Until.hasObject(By.text(text)))
        return find(By.text(text))
    }

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > deadline) fail(message)
            SystemClock.sleep(200)
        }
    }

    /** Leaves what was on screen next to the screenshots. */
    private fun fail(message: String): Nothing {
        save("failed-${testName.methodName}")
        TestStorage().openOutputFile("failed-${testName.methodName}.xml").use { device.dumpWindowHierarchy(it) }
        throw AssertionError(message)
    }

    private fun wallpaper(dark: Boolean) {
        val bitmap = Bitmap.createBitmap(device.displayWidth, device.displayHeight, Bitmap.Config.ARGB_8888)
        val (from, to) = if (dark) 0xFF0E1B2B to 0xFF3B6470 else 0xFFF4D9B8 to 0xFF9CC9D3
        val paint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), from.toInt(), to.toInt(), Shader.TileMode.MIRROR,
            )
        }
        Canvas(bitmap).drawPaint(paint)
        instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.SET_WALLPAPER")
        try {
            WallpaperManager.getInstance(app).setBitmap(bitmap)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
        // The launcher takes its colors from the new wallpaper.
        SystemClock.sleep(3_000)
        device.waitForIdle()
    }

    private fun save(name: String) {
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: throw AssertionError("No screenshot for $name")
        // A software copy can drop the alpha channel; the screenshot itself may be a hardware bitmap.
        val bitmap = shot.copy(Bitmap.Config.ARGB_8888, true).apply { setHasAlpha(false) }
        TestStorage().openOutputFile("$name.png").use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "Could not encode $name" }
        }
    }

    /** Draws this app's windows, because a screenshot leaves out one that keeps a key secret. */
    private fun saveSecure(name: String) {
        val bitmap = Bitmap.createBitmap(device.displayWidth, device.displayHeight, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            val canvas = Canvas(bitmap)
            WindowInspector.getGlobalWindowViews().filter { it.isShown }.forEach { it.draw(canvas) }
        }
        bitmap.setHasAlpha(false)
        TestStorage().openOutputFile("$name.png").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        /** The default page and enough for six widgets. */
        const val PAGES = 4
    }
}
