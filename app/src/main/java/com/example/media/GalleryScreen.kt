package com.example.media

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.example.media.gallery.GalleryRoute

/**
 * Entry composable for SoftCam's iOS-inspired Library Grid & Fullscreen Viewer Gallery.
 */
@Composable
fun GalleryScreen(
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  initialMediaUri: Uri? = null,
) {
  GalleryRoute(
    onClose = onClose,
    initialMediaUri = initialMediaUri,
    modifier = modifier,
  )
}
