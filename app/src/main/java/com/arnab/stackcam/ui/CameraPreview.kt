package com.arnab.stackcam.ui

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Aspect-ratio-preserving Camera2 viewfinder built on [TextureView] inside [AndroidView].
 */
@Composable
fun CameraPreview(
    previewSize: Size,
    modifier: Modifier = Modifier,
    onSurfaceAvailable: (SurfaceTexture) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTextureViewReady: ((TextureView) -> Unit)? = null
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            TextureView(context).apply {
                onTextureViewReady?.invoke(this)
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int
                    ) {
                        applyCenterCropTransform(this@apply, width, height, previewSize)
                        onSurfaceAvailable(surface)
                    }

                    override fun onSurfaceTextureSizeChanged(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int
                    ) {
                        applyCenterCropTransform(this@apply, width, height, previewSize)
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        onSurfaceDestroyed()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        },
        update = { textureView ->
            if (textureView.isAvailable) {
                applyCenterCropTransform(
                    textureView,
                    textureView.width,
                    textureView.height,
                    previewSize
                )
            }
        }
    )
}

/**
 * Applies a center-crop matrix transform assuming portrait orientation where the
 * sensor buffer is landscape (width > height).
 */
private fun applyCenterCropTransform(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    bufferSize: Size
) {
    if (viewWidth == 0 || viewHeight == 0 || bufferSize.width == 0 || bufferSize.height == 0) {
        return
    }

    // In portrait, camera sensor width aligns with view height.
    val bufferPortraitW = bufferSize.height.toFloat()
    val bufferPortraitH = bufferSize.width.toFloat()

    val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
    val bufferRatio = bufferPortraitW / bufferPortraitH

    val scaleX: Float
    val scaleY: Float
    if (bufferRatio > viewRatio) {
        scaleX = bufferRatio / viewRatio
        scaleY = 1f
    } else {
        scaleX = 1f
        scaleY = viewRatio / bufferRatio
    }

    val matrix = Matrix()
    matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
    textureView.setTransform(matrix)
}
