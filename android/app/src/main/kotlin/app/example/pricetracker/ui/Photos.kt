package app.example.pricetracker.ui

import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.domain.Product

/** Provided by MainActivity (Hilt injects the store there). */
val LocalPhotoStore = staticCompositionLocalOf<PhotoStore?> { null }

/** Decoded photos are small (480 px), so a handful of them in memory keeps scrolling smooth without an image library. */
private val cache = LruCache<String, ImageBitmap>(48)

private val placeholderColors = listOf(
    Color(0xFFCFE3F5) to Color(0xFF1D4E89), Color(0xFFF3DFC4) to Color(0xFF7A4A12),
    Color(0xFFE6D9F2) to Color(0xFF5B2E8A), Color(0xFFD8EDD8) to Color(0xFF2A6B2A),
    Color(0xFFF5D5D5) to Color(0xFF8A2A2A), Color(0xFFD3EDEA) to Color(0xFF0F5C56),
)

/**
 * A product's photo, or a tinted box with its initial. The caller sets the size in [modifier]. It is decorative by
 * default: the product name is always shown next to it, so pass [description] only where it stands alone.
 */
@Composable
fun ProductPhoto(
    product: Product,
    modifier: Modifier,
    corner: Dp = 12.dp,
    initialSize: TextUnit = 20.sp,
    description: String? = null,
) {
    val store = LocalPhotoStore.current
    val image by produceState<ImageBitmap?>(null, product.id, product.photoVersion, store) {
        val version = product.photoVersion
        value = if (version == null || store == null) null else {
            val key = "${product.id}@$version"
            cache.get(key) ?: store.load(product.id)?.asImageBitmap()?.also { cache.put(key, it) }
        }
    }
    val frame = modifier.clip(RoundedCornerShape(corner))
    val bitmap = image
    if (bitmap != null) {
        Image(bitmap, contentDescription = description, contentScale = ContentScale.Crop, modifier = frame)
    } else {
        val (bg, fg) = placeholderColors[(product.name.hashCode() and Int.MAX_VALUE) % placeholderColors.size]
        Box(frame.background(bg), contentAlignment = Alignment.Center) {
            Text(product.name.firstOrNull()?.uppercase() ?: "?", color = fg, fontSize = initialSize, fontWeight = FontWeight.Bold)
        }
    }
}
