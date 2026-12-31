package dev.trafficlight.app.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import android.content.Context

data class TrafficDataColors(
    val cellular: Color,
    val wifi: Color,
    val other: Color,
    val track: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

val LocalTrafficDataColors = staticCompositionLocalOf<TrafficDataColors> {
    error("TrafficDataColors must be provided by TrafficLedgerTheme")
}

internal val BaselineLight = lightColorScheme(
    primary = Color(0xFF6750A4),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEADDFF),
    onPrimaryContainer = Color(0xFF21005D),
    secondaryContainer = Color(0xFFE8DEF8),
    onSecondaryContainer = Color(0xFF332D41),
    background = Color(0xFFFEF7FF),
    onBackground = Color(0xFF1D1B20),
    surface = Color(0xFFFFF7FF),
    onSurface = Color(0xFF1D1B20),
    surfaceVariant = Color(0xFFE7E0EC),
    onSurfaceVariant = Color(0xFF665F70),
    outline = Color(0xFFD4CCD8),
    outlineVariant = Color(0xFFD4CCD8),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

internal val BaselineDark = darkColorScheme(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = Color(0xFFEADDFF),
    secondaryContainer = Color(0xFF4A4458),
    onSecondaryContainer = Color(0xFFE8DEF8),
    background = Color(0xFF141218),
    onBackground = Color(0xFFE8E1E9),
    surface = Color(0xFF1B1A20),
    onSurface = Color(0xFFE8E1E9),
    surfaceVariant = Color(0xFF2E2C35),
    onSurfaceVariant = Color(0xFFCAC4D0),
    outline = Color(0xFF4B4652),
    outlineVariant = Color(0xFF4B4652),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun TrafficLedgerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scheme = TrafficLedgerPalette.colorScheme(context, darkTheme, dynamicColor)
    val dataColors = TrafficLedgerPalette.dataColors(darkTheme)
    CompositionLocalProvider(LocalTrafficDataColors provides dataColors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/**
 * One Material You resolver for Compose and Glance. Glance consumes the
 * resulting roles as plain colors; it never embeds a Compose MaterialTheme.
 */
object TrafficLedgerPalette {
    fun usesDynamic(dynamicColor: Boolean, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        dynamicColor && sdkInt >= Build.VERSION_CODES.S

    fun colorScheme(context: Context, darkTheme: Boolean, dynamicColor: Boolean = true): ColorScheme {
        if (usesDynamic(dynamicColor, Build.VERSION.SDK_INT)) {
            return if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        return if (darkTheme) BaselineDark else BaselineLight
    }

    fun dataColors(darkTheme: Boolean): TrafficDataColors = if (darkTheme) TrafficDataColors(
        cellular = Color(0xFF8BA9FF),
        wifi = Color(0xFF61D4B8),
        other = Color(0xFFB9ACD8),
        track = Color(0xFF393440),
        warningContainer = Color(0xFF4A3B13),
        onWarningContainer = Color(0xFFFFE08A),
    ) else TrafficDataColors(
        cellular = Color(0xFF3F67C8),
        wifi = Color(0xFF167F67),
        other = Color(0xFF7E729D),
        track = Color(0xFFE5DDEA),
        warningContainer = Color(0xFFFFF0C2),
        onWarningContainer = Color(0xFF3E2E00),
    )
}
