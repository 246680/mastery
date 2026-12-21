package cn.mastery.study

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream

// Bound decoded size and send only the centered thumbnail, without EXIF metadata.
internal fun avatarThumbnail(resolver: ContentResolver, uri: Uri): String {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val image = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val edge = maxOf(info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(maxOf(1, edge / 768))
        }
    } else {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0)
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1536) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = requireNotNull(resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        })
        val angle = resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
        }
        val matrix = Matrix().apply {
            postRotate(when (angle) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f })
        }
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
    val side = minOf(image.width, image.height)
    val square = Bitmap.createBitmap(image, (image.width-side)/2, (image.height-side)/2, side, side)
    val thumbnail = ThumbnailUtils.extractThumbnail(square, 256, 256)
    val bytes = ByteArrayOutputStream()
    check(thumbnail.compress(Bitmap.CompressFormat.JPEG, 88, bytes))
    return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
}

@Composable
internal fun Avatar(value: String?, size: Int, label: String? = null) {
    val bitmap = remember(value) {
        value?.let { encoded ->
            runCatching {
                val bytes = Base64.decode(encoded, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(size.dp).clip(CircleShape).background(Ink), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, label, Modifier.size(size.dp))
        else Glyph(R.drawable.ui_user, Color.White, size * 5 / 8, label)
    }
}

@Composable
internal fun ProfileButton(avatar: String?, enabled: Boolean, open: () -> Unit) {
    IconButton(onClick = open, enabled = enabled) { Avatar(avatar, 36, "个人中心") }
}
