package net.ramadas.aiglances

import android.app.WallpaperManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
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
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.ui.MainActivity
import net.ramadas.aiglances.ui.WidgetEditorActivity
import net.ramadas.aiglances.widget.WidgetRenderer
import net.ramadas.aiglances.widget.widgetContent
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
        repeat(PAGES) { if (!device.hasObject(By.text("OpenCode Go"))) nextPage() }
        val tapped = System.currentTimeMillis()
        find(By.res("android:id/background").hasDescendant(By.text("OpenCode Go")))
            .findObject(By.desc("Refresh")).click()
        waitUntil("The refresh button did nothing") { state.usage.values.any { it.fetchedAt >= tapped } }

        open(MainActivity.intent(app))
        find(By.textContains("every 30 min"))
        save("settings-with-widgets")
    }

    /** Bars are put in order by dragging a handle or with a screen reader's actions, and the placed widget keeps that order. */
    @Test
    fun providerOrder() {
        wallpaper(dark = false)
        val start = state.defaultConfig(WidgetKind.LIST).providers
        val (first, second, third) = start
        for (night in listOf(false, true)) {
            device.executeShellCommand("cmd uimode night " + if (night) "yes" else "no")
            open(WidgetEditorActivity.create(app, WidgetKind.LIST))
            find(By.desc("Remove ${Providers[first].name}"))
            save("editor-order" + if (night) "-dark" else "")
        }
        device.executeShellCommand("cmd uimode night no")
        open(WidgetEditorActivity.create(app, WidgetKind.LIST))
        // The first bar goes below the second one, then the third one up twice, to the top.
        val from = find(By.desc("Remove ${Providers[first].name}")).visibleCenter
        val to = find(By.desc("Remove ${Providers[second].name}")).visibleCenter
        val handle = (52 * app.resources.displayMetrics.density).toInt()
        device.drag(handle, from.y, handle, to.y, 40)
        find(By.desc("Remove ${Providers[first].name}"))
        waitUntil("The drag moved nothing") { actionsOf(first).size == 2 }
        repeat(2) {
            SystemClock.sleep(500)
            val (node, action) = actionsOf(third).first { it.second.label == "Move up" }
            assertEquals(true, node.performAction(action.id))
        }
        waitUntil("The third bar isn't at the top") { actionsOf(third).map { it.second.label } == listOf("Move down") }
        save("editor-order-changed")

        val before = app.updater.placed().keys
        find(By.text("Add")).click()
        find(By.text(Pattern.compile("add to home screen|add automatically", Pattern.CASE_INSENSITIVE))).click()
        waitUntil("The list was not placed") { app.updater.placed().size > before.size }
        val id = (app.updater.placed().keys - before).single()
        val expected = listOf(third, second, first) + start.drop(3)
        waitUntil("The widget lost its order") { state.widgets[id]?.providers == expected }
        // Opened again, the editor has the saved order.
        open(WidgetEditorActivity.edit(app, id))
        waitUntil("The editor lost the order") { actionsOf(third).map { it.second.label } == listOf("Move down") }
    }

    /** What a screen reader can do with a provider's row in the editor. */
    private fun actionsOf(id: ProviderId): List<Pair<AccessibilityNodeInfo, AccessibilityNodeInfo.AccessibilityAction>> {
        fun AccessibilityNodeInfo.all(): List<AccessibilityNodeInfo> =
            listOf(this) + (0 until childCount).mapNotNull { getChild(it) }.flatMap { it.all() }
        val row = instrumentation.uiAutomation.rootInActiveWindow?.all().orEmpty().firstOrNull { node ->
            node.actionList.any { it.label?.startsWith("Move ") == true } && node.all().any { it.text?.toString() == Providers[id].name }
        } ?: return emptyList()
        return row.actionList.filter { it.label?.startsWith("Move ") == true }.map { row to it }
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
        waitUntil("The server's providers didn't appear") { state.accounts.size == 11 }
        assertEquals(true, state.accounts.values.all { it.fromServer })

        for (night in listOf(false, true)) {
            device.executeShellCommand("cmd uimode night " + if (night) "yes" else "no")
            val suffix = if (night) "-dark" else ""
            open(MainActivity.intent(app))
            find(By.text("Claude"))
            save("server-connected$suffix")
            repeat(5) {
                if (!device.hasObject(By.textContains("isn't installed on the server"))) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 8 / 10, device.displayWidth / 2, device.displayHeight * 2 / 10, 15)
                }
            }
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

    /** The demo that anyone can start, also in a release: from the address "demo" to widgets, and out again. All offline. */
    @Test
    fun demoServer() {
        wallpaper(dark = false)
        runBlocking { Demo.clear(app) }
        device.executeShellCommand("cmd connectivity airplane-mode enable")
        try {
            waitUntil("Still online") { !app.jobs.isOnline }
            open(MainActivity.intent(app))
            find(By.text("Set up the server")).click()
            find(By.textContains("No server yet?"))
            SystemClock.sleep(1_000)
            saveSecure("demo-setup")
            find(By.clazz("android.widget.EditText")).text = "Demo"
            find(By.textContains("Starts the demo"))
            saveSecure("demo-typed")
            find(By.text("Start demo")).click()
            find(By.text("You're in the demo"))
            assertEquals(12, state.accounts.size)

            for (night in listOf(false, true)) {
                device.executeShellCommand("cmd uimode night " + if (night) "yes" else "no")
                val suffix = if (night) "-dark" else ""
                open(MainActivity.intent(app))
                find(By.text("You're in the demo"))
                save("demo-app$suffix")
                repeat(2) { device.swipe(device.displayWidth / 2, device.displayHeight * 8 / 10, device.displayWidth / 2, device.displayHeight * 2 / 10, 15) }
                save("demo-providers$suffix")
                open(MainActivity.serverIntent(app))
                find(By.textContains("made up"))
                save("demo-server$suffix")
                open(MainActivity.intent(app, ProviderId.ANTIGRAVITY))
                find(By.text("Demo, made-up figures"))
                save("demo-provider$suffix")
                saveWidgets("demo-widget-sizes$suffix")
            }
            device.executeShellCommand("cmd uimode night no")

            for (kind in WidgetKind.entries) {
                val before = app.updater.placed().keys
                open(WidgetEditorActivity.create(app, kind))
                find(By.text("Add")).click()
                find(By.text(Pattern.compile("add to home screen|add automatically", Pattern.CASE_INSENSITIVE))).click()
                waitUntil("The demo's $kind was not placed") { app.updater.placed().size > before.size }
            }
            for (dark in listOf(false, true)) {
                wallpaper(dark)
                firstPage()
                repeat(PAGES) { page ->
                    save("demo-home-" + (if (dark) "dark" else "light") + "-${page + 1}")
                    nextPage()
                }
            }
            firstPage()
            repeat(PAGES) { if (!device.hasObject(By.desc("Refresh"))) nextPage() }
            val figures = state.usage
            find(By.desc("Refresh")).click()
            waitUntil("The refresh button changed nothing") { state.usage != figures }

            open(MainActivity.intent(app))
            find(By.text("Leave demo")).click()
            find(By.text("Set up the server"))
            assertEquals(AppState(widgets = state.widgets), state)
            save("demo-left")
            firstPage()
            repeat(PAGES) { page ->
                save("demo-left-home-${page + 1}")
                nextPage()
            }
        } finally {
            device.executeShellCommand("cmd connectivity airplane-mode disable")
            waitUntil("Still offline") { app.jobs.isOnline }
        }
    }

    /** All widgets in sizes that the launcher only gives them after a person resizes them. */
    private fun saveWidgets(name: String) {
        val night = if (name.endsWith("-dark")) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { uiMode = night })
        val now = System.currentTimeMillis()
        val list = state.defaultConfig(WidgetKind.LIST)
        val square = WidgetConfig(WidgetKind.SQUARE, listOf(ProviderId.CHATGPT))
        val antigravity = WidgetConfig(WidgetKind.BAR, listOf(ProviderId.ANTIGRAVITY))
        val shown = listOf(
            square to SizeF(170f, 180f), square.copy(providers = listOf(ProviderId.ANTIGRAVITY), style = SquareStyle.NUMBER) to SizeF(150f, 170f),
            square to SizeF(100f, 100f), square.copy(providers = listOf(ProviderId.ZAI)) to SizeF(170f, 180f),
            antigravity to SizeF(330f, 72f), antigravity to SizeF(200f, 72f), antigravity to SizeF(330f, 110f), antigravity to SizeF(330f, 190f),
            list to SizeF(330f, 200f), list.copy(listStyle = ListStyle.COMPACT) to SizeF(330f, 300f),
        )
        instrumentation.runOnMainSync {
            val density = context.resources.displayMetrics.density
            val sheet = Bitmap.createBitmap((350 * density).toInt(), (shown.sumOf { it.second.height + 10.0 } * density).toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet).apply { drawColor(if (night == Configuration.UI_MODE_NIGHT_YES) 0xFF22313F.toInt() else 0xFFBFD8DC.toInt()) }
            for ((config, size) in shown) {
                val view = WidgetRenderer(context, now).render(config, widgetContent(state, config, false, now), size).apply(context, FrameLayout(context))
                val (width, height) = (size.width * density).toInt() to (size.height * density).toInt()
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, width, height)
                view.draw(canvas)
                canvas.translate(0f, height + 10 * density)
            }
            TestStorage().openOutputFile("$name.png").use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
        /** The default page and enough for the widgets of all tests. */
        const val PAGES = 5
    }
}
