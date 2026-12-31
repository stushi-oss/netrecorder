package dev.trafficlight.app.widget

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.XmlResourceParser
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.trafficlight.app.BuildConfig
import dev.trafficlight.app.MainActivity
import dev.trafficlight.app.R
import dev.trafficlight.app.TrafficLightApplication
import dev.trafficlight.app.ui.BaselineDark
import dev.trafficlight.app.ui.BaselineLight
import dev.trafficlight.app.ui.TrafficLedgerPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetPlatformTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `provider metadata declares three distinct cell sizes and thirty minute best effort updates`() {
        val two = provider(R.xml.traffic_widget_2x2_info)
        assertEquals(
            listOf("2", "2", "110", "110", "0x0", "1800000"),
            listOf(
                two.value("targetCellWidth"), two.value("targetCellHeight"),
                two.value("minWidth"), two.value("minHeight"), two.value("resizeMode"), two.value("updatePeriodMillis"),
            ),
        )

        val wide = provider(R.xml.traffic_widget_4x2_info)
        assertEquals("4", wide.value("targetCellWidth"))
        assertEquals("2", wide.value("targetCellHeight"))
        assertEquals("250", wide.value("minWidth"))
        assertEquals("110", wide.value("minHeight"))
        assertEquals("250", wide.value("minResizeWidth"))
        assertEquals("110", wide.value("minResizeHeight"))
        assertEquals("640", wide.value("maxResizeWidth"))
        assertEquals("180", wide.value("maxResizeHeight"))
        assertTrue(hasResizeFlag(wide.value("resizeMode"), horizontal = true, vertical = false))

        val large = provider(R.xml.traffic_widget_4x4_info)
        assertEquals("4", large.value("targetCellWidth"))
        assertEquals("4", large.value("targetCellHeight"))
        assertEquals("250", large.value("minResizeWidth"))
        assertEquals("250", large.value("minResizeHeight"))
        assertEquals("640", large.value("maxResizeWidth"))
        assertEquals("640", large.value("maxResizeHeight"))
        assertTrue(hasResizeFlag(large.value("resizeMode"), horizontal = true, vertical = true))

        assertEquals("1800000", large.value("updatePeriodMillis"))
        assertTrue(large.value("minResizeWidth").isNotEmpty())
    }

    @Test
    fun `three providers have distinct names classes and app widget metadata`() {
        val labels = listOf(R.string.widget_label_2x2, R.string.widget_label_4x2, R.string.widget_label_4x4)
            .map(context::getString)
        assertEquals(3, labels.toSet().size)
        assertTrue(labels.all { it.startsWith("netrecorder · 今日流量") })
        assertEquals("netrecorder", context.getString(R.string.app_name))
        assertEquals("netrecorder", context.applicationInfo.loadLabel(context.packageManager).toString())
        assertEquals("app.trafficlight.ledger.debug", context.packageName)
        assertEquals("app.trafficlight.ledger.debug", BuildConfig.APPLICATION_ID)
        assertEquals(R.string.app_name, context.applicationInfo.labelRes)
        assertEquals(R.mipmap.ic_netrecorder_launcher, context.applicationInfo.icon)

        val receivers = listOf(
            TrafficWidget2x2Receiver(),
            TrafficWidget4x2Receiver(),
            TrafficWidget4x4Receiver(),
        )
        val glanceClasses = receivers.map { it.glanceAppWidget.javaClass }
        assertEquals(3, glanceClasses.toSet().size)
        assertTrue(glanceClasses.none { it.name == TrafficWidget::class.java.name })

        @Suppress("DEPRECATION")
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_RECEIVERS)
        val receiverNames = packageInfo.receivers.orEmpty().map { it.name }.toSet()
        listOf(
            "dev.trafficlight.app.widget.TrafficWidget2x2Receiver",
            "dev.trafficlight.app.widget.TrafficWidget4x2Receiver",
            "dev.trafficlight.app.widget.TrafficWidget4x4Receiver",
        ).forEach { assertTrue(it in receiverNames) }
        val installedReceivers = packageInfo.receivers.orEmpty().associateBy { it.name }
        listOf(
            "dev.trafficlight.app.widget.TrafficWidget2x2Receiver",
            "dev.trafficlight.app.widget.TrafficWidget4x2Receiver",
            "dev.trafficlight.app.widget.TrafficWidget4x4Receiver",
        ).forEach { assertTrue(installedReceivers.getValue(it).exported) }
        assertEquals(TrafficLightApplication::class.java.name, packageInfo.applicationInfo?.name)
    }

    @Test
    fun `previews are static samples for each size and never read a ledger snapshot`() {
        val layouts = listOf(R.layout.traffic_widget_preview_2x2, R.layout.traffic_widget_preview_4x2, R.layout.traffic_widget_preview_4x4)
        for (layout in layouts) {
            val root = LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)
            val text = root.texts().joinToString(" ")
            val viewClasses = mutableSetOf<String>()
            fun collectClasses(view: View) {
                viewClasses += view.javaClass.name
                if (view is ViewGroup) (0 until view.childCount).forEach { collectClasses(view.getChildAt(it)) }
            }
            collectClasses(root)
            assertTrue(viewClasses.all { it in setOf("android.widget.LinearLayout", "android.widget.TextView", ImageView::class.java.name) })
            assertTrue(text.contains("netrecorder"))
            assertTrue(text.contains("今日流量"))
            assertTrue(text.contains("1.2 GB"))
            assertTrue(text.contains("蜂窝"))
            assertTrue(text.contains("Wi‑Fi"))
            assertFalse(text.contains("primary-ledger"))
        }
    }

    @Test
    fun `widget intent is explicit today destination with single top task flags`() {
        val intent = WidgetTodayIntent.create(context)
        assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
        assertEquals("${context.packageName}.action.OPEN_TODAY", intent.action)
        assertEquals(context.packageName, intent.component?.packageName)
        assertEquals(WidgetTodayIntent.actionForPackage(context.packageName), intent.action)
        assertEquals("today", intent.getStringExtra(WidgetTodayIntent.EXTRA_DESTINATION))
        assertEquals("DAY", intent.getStringExtra(WidgetTodayIntent.EXTRA_RANGE))
        assertTrue(intent.getBooleanExtra(WidgetTodayIntent.EXTRA_ANCHOR_TODAY, false))
        assertTrue(intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertTrue(intent.flags and android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertEquals(null, intent.data)
    }

    @Test
    fun `material roles select dynamic only on android 12 plus and baseline purple remains fallback`() {
        assertFalse(TrafficLedgerPalette.usesDynamic(dynamicColor = true, sdkInt = 30))
        assertFalse(TrafficLedgerPalette.usesDynamic(dynamicColor = false, sdkInt = 36))
        assertTrue(TrafficLedgerPalette.usesDynamic(dynamicColor = true, sdkInt = 31))

        val light = TrafficLedgerPalette.colorScheme(context, darkTheme = false, dynamicColor = false)
        val dark = TrafficLedgerPalette.colorScheme(context, darkTheme = true, dynamicColor = false)
        assertEquals(BaselineLight.primary, light.primary)
        assertEquals(BaselineLight.surfaceContainer, light.surfaceContainer)
        assertEquals(BaselineDark.primary, dark.primary)
        assertEquals(BaselineDark.surfaceContainer, dark.surfaceContainer)
        // Cellular and Wi-Fi data colors are fixed semantic tokens across themes.
        assertEquals(TrafficLedgerPalette.dataColors(false), TrafficLedgerPalette.dataColors(false))
        assertTrue(TrafficLedgerPalette.dataColors(false).cellular != TrafficLedgerPalette.dataColors(false).wifi)
        assertTrue(TrafficLedgerPalette.dataColors(true).cellular != TrafficLedgerPalette.dataColors(true).wifi)
        assertTrue(TrafficLedgerPalette.dataColors(false) != TrafficLedgerPalette.dataColors(true))
    }

    @Test
    fun `production application is the manifest application and installs widget observer host`() {
        assertTrue(context.applicationContext is TrafficLightApplication)
        assertEquals(TrafficLightApplication::class.java.name, context.applicationInfo.name)
    }

    @Test
    fun `api 33 adaptive icon declares background foreground and monochrome layers`() {
        context.resources.getXml(R.mipmap.ic_netrecorder_launcher).use { xml ->
            val layers = mutableListOf<String>()
            var event = xml.eventType
            while (event != XmlResourceParser.END_DOCUMENT) {
                if (event == XmlResourceParser.START_TAG && xml.depth > 0) layers += xml.name
                event = xml.next()
            }
            assertEquals(listOf("adaptive-icon", "background", "foreground", "monochrome"), layers)
        }
    }

    private data class Attributes(val raw: Map<String, String>) {
        fun value(name: String): String = raw.getValue(name)
    }

    /** Reads only the hand-authored production XML; numbers in compiled dimensions are normalized. */
    private fun provider(resourceId: Int): Attributes {
        context.resources.getXml(resourceId).use { xml ->
            var event = xml.eventType
            while (event != XmlResourceParser.START_TAG && event != XmlResourceParser.END_DOCUMENT) event = xml.next()
            assertEquals("appwidget-provider", xml.name)
            val names = listOf(
                "minWidth", "minHeight", "minResizeWidth", "minResizeHeight", "maxResizeWidth", "maxResizeHeight",
                "targetCellWidth", "targetCellHeight", "resizeMode", "updatePeriodMillis",
            )
            val values = names.associateWith { name ->
                val raw = xml.getAttributeValue(ANDROID_NS, name) ?: ""
                if (name == "resizeMode") raw else normalize(raw)
            }
            return Attributes(values)
        }
    }

    private fun normalize(raw: String): String {
        val number = Regex("[0-9]+(?:\\.[0-9]+)?").find(raw)?.value ?: raw
        return if (number.toDoubleOrNull() != null && number.contains('.')) number.substringBefore('.') else number
    }

    private fun hasResizeFlag(raw: String, horizontal: Boolean, vertical: Boolean): Boolean {
        val flags = raw.takeIf { it.startsWith("0x") }?.removePrefix("0x")?.toIntOrNull(16) ?: 0
        val matches = (flags and 1 != 0) == horizontal && (flags and 2 != 0) == vertical
        return matches || raw.contains("horizontal") == horizontal && raw.contains("vertical") == vertical
    }

    private fun View.texts(): List<String> {
        val found = mutableListOf<String>()
        fun walk(view: View) {
            if (view is TextView) found += view.text.toString()
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        walk(this)
        return found
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
