package dev.trafficlight.app.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads real icons from the current PackageManager and keeps decoded bitmaps
 * only in a bounded process cache. Historical icon content is not implemented;
 * the ledger's pending-icon-content key is never treated as image content.
 */
class AppIconResolver(context: Context) {
    private val packageManager = context.applicationContext.packageManager
    private val density = context.applicationContext.resources.displayMetrics.density
    private val cache = LruCache<String, ImageBitmap>(64)
    private val missing = mutableSetOf<String>()

    fun peek(packageName: String?): ImageBitmap? = packageName?.let(cache::get)

    suspend fun resolve(packageName: String?): ImageBitmap? {
        if (packageName == null) return null
        synchronized(cache) { cache.get(packageName) }?.let { return it }
        synchronized(missing) { if (packageName in missing) return null }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val icon = packageManager.getApplicationIcon(packageName)
                val pixels = (48f * density).toInt().coerceIn(64, 192)
                val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                icon.setBounds(0, 0, pixels, pixels)
                icon.draw(canvas)
                bitmap.asImageBitmap()
            }.getOrNull()
        }
        synchronized(cache) {
            if (decoded == null) {
                synchronized(missing) { missing += packageName }
            } else {
                cache.put(packageName, decoded)
            }
        }
        return decoded
    }
}

@Composable
fun AppIconBadge(
    label: String,
    initial: String,
    packageName: String?,
    resolver: AppIconResolver,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    emphasized: Boolean = false,
    specialGlyph: String? = null,
) {
    val bitmap by produceState(initialValue = resolver.peek(packageName), packageName) {
        value = resolver.resolve(packageName)
    }
    val background = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
    val foreground = if (emphasized) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        modifier = modifier.size(size).clip(RoundedCornerShape(size * .32f)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap = bitmap!!, contentDescription = "$label 图标", modifier = Modifier.size(size), contentScale = ContentScale.Crop)
        } else {
            Text(
                text = specialGlyph ?: initial,
                color = foreground,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.ExtraBold,
            )
        }
    }
}
