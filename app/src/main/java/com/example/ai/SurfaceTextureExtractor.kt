package com.example.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.YuvImage
import android.media.Image
import com.example.model.SpatialCatalog
import com.google.ar.core.Frame
import com.google.ar.core.LightEstimate
import com.google.ar.core.Pose
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SurfaceAppearance(
    val dominantColorHex: String,
    val secondaryColorHex: String,
    val roughness: Float,
    val texturePath: String?,
)

data class AmbientLightData(
    val intensity: Float,
    val colorHex: String,
)

/**
 * Extracts real surface colors, estimated PBR roughness, ambient lighting, and cropped JPEG
 * textures directly from the ARCore camera YUV frame (100% offline, zero synthetic textures).
 */
object SurfaceTextureExtractor {

    /**
     * Properly converts YUV_420_888 respecting rowStride and pixelStride across real hardware.
     */
    fun yuvImageToBitmap(image: Image, jpegQuality: Int = 78): Bitmap? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val nv21 = yuv420888ToNv21(image) ?: return null
        return runCatching {
            val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            val out = ByteArrayOutputStream()
            yuv.compressToJpeg(Rect(0, 0, image.width, image.height), jpegQuality, out)
            val bytes = out.toByteArray()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    private fun yuv420888ToNv21(image: Image): ByteArray? = runCatching {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val uvSize = width * height / 2
        val nv21 = ByteArray(ySize + uvSize)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var outIndex = 0
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            if (yPixelStride == 1) {
                yBuf.position(rowStart)
                yBuf.get(nv21, outIndex, width)
                outIndex += width
            } else {
                for (col in 0 until width) {
                    nv21[outIndex++] = yBuf.get(rowStart + col * yPixelStride)
                }
            }
        }

        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val halfH = height / 2
        val halfW = width / 2
        var uvIndex = ySize
        for (row in 0 until halfH) {
            val uRow = row * uRowStride
            val vRow = row * vRowStride
            for (col in 0 until halfW) {
                val vPos = vRow + col * vPixelStride
                val uPos = uRow + col * uPixelStride
                // NV21 interleaves V then U
                nv21[uvIndex++] = if (vPos < vBuf.limit()) vBuf.get(vPos) else 128.toByte()
                nv21[uvIndex++] = if (uPos < uBuf.limit()) uBuf.get(uPos) else 128.toByte()
            }
        }
        nv21
    }.getOrNull()

    /**
     * Reads ARCore real environmental light estimate so 3D viewer matches the room lighting.
     */
    fun readAmbientLight(frame: Frame): AmbientLightData? = runCatching {
        val le = frame.lightEstimate
        if (le.state != LightEstimate.State.VALID) return null
        val colorCorrection = FloatArray(4)
        le.getColorCorrection(colorCorrection, 0)
        val r = (colorCorrection[0] * 255f).roundToInt().coerceIn(80, 255)
        val g = (colorCorrection[1] * 255f).roundToInt().coerceIn(80, 255)
        val b = (colorCorrection[2] * 255f).roundToInt().coerceIn(80, 255)
        val intensity = (le.pixelIntensity * 1.4f).coerceIn(0.45f, 1.85f)
        AmbientLightData(intensity = intensity, colorHex = SpatialCatalog.toColorHex(r, g, b))
    }.getOrNull()

    /**
     * Projects a 3D world coordinate into ARCore camera image pixel space (u, v).
     * Returns null if behind camera or outside image bounds.
     */
    fun projectWorldPointToImage(
        frame: Frame,
        worldX: Float,
        worldY: Float,
        worldZ: Float,
        imageWidth: Int,
        imageHeight: Int,
    ): FloatArray? = runCatching {
        val camPose: Pose = frame.camera.pose
        val inv = camPose.inverse()
        val camSpace = inv.transformPoint(floatArrayOf(worldX, worldY, worldZ))
        // ARCore camera looks down -Z axis
        val depth = -camSpace[2]
        if (depth <= 0.15f) return null

        val intrinsics = frame.camera.imageIntrinsics
        val dims = intrinsics.imageDimensions
        val dimW = dims.getOrElse(0) { imageWidth }.coerceAtLeast(1)
        val dimH = dims.getOrElse(1) { imageHeight }.coerceAtLeast(1)
        val fx = intrinsics.focalLength[0]
        val fy = intrinsics.focalLength[1]
        val cx = intrinsics.principalPoint[0]
        val cy = intrinsics.principalPoint[1]

        // Image coordinates in intrinsics frame (y points down in image space)
        val px = cx + (camSpace[0] / depth) * fx
        val py = cy - (camSpace[1] / depth) * fy

        val u = px * (imageWidth.toFloat() / dimW)
        val v = py * (imageHeight.toFloat() / dimH)
        if (u < 0f || v < 0f || u >= imageWidth || v >= imageHeight) return null
        floatArrayOf(u, v)
    }.getOrNull()

    /**
     * Extracts real dominant RGB, secondary RGB, luminance-variance roughness, and saves a
     * cropped JPEG patch of the camera image to [texturesDir].
     */
    fun extractAppearanceFromBox(
        bitmap: Bitmap,
        box: RectF,
        texturesDir: File?,
        fileKey: String,
        targetSize: Int = 256,
    ): SurfaceAppearance? = runCatching {
        val left = box.left.roundToInt().coerceIn(0, (bitmap.width - 2).coerceAtLeast(0))
        val top = box.top.roundToInt().coerceIn(0, (bitmap.height - 2).coerceAtLeast(0))
        val right = box.right.roundToInt().coerceIn(left + 1, bitmap.width)
        val bottom = box.bottom.roundToInt().coerceIn(top + 1, bitmap.height)
        val cropW = right - left
        val cropH = bottom - top
        if (cropW < 12 || cropH < 12) return null

        val rawCrop = Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
        val scaled = Bitmap.createScaledBitmap(rawCrop, targetSize, targetSize, true)
        if (scaled !== rawCrop) rawCrop.recycle()

        // Sample 16x16 grid for dominant color, secondary color & contrast-based roughness
        var sumR = 0L; var sumG = 0L; var sumB = 0L
        var darkR = 0L; var darkG = 0L; var darkB = 0L; var darkCount = 0
        var lightR = 0L; var lightG = 0L; var lightB = 0L; var lightCount = 0
        val lumas = FloatArray(256)
        var idx = 0

        for (gy in 0 until 16) {
            val py = ((gy + 0.5f) * targetSize / 16f).toInt().coerceIn(0, targetSize - 1)
            for (gx in 0 until 16) {
                val px = ((gx + 0.5f) * targetSize / 16f).toInt().coerceIn(0, targetSize - 1)
                val c = scaled.getPixel(px, py)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                sumR += r; sumG += g; sumB += b
                lumas[idx++] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            }
        }

        val meanR = (sumR / 256).toInt()
        val meanG = (sumG / 256).toInt()
        val meanB = (sumB / 256).toInt()
        val meanLuma = lumas.average().toFloat()

        var variance = 0f
        var pIdx = 0
        for (gy in 0 until 16) {
            val py = ((gy + 0.5f) * targetSize / 16f).toInt().coerceIn(0, targetSize - 1)
            for (gx in 0 until 16) {
                val px = ((gx + 0.5f) * targetSize / 16f).toInt().coerceIn(0, targetSize - 1)
                val c = scaled.getPixel(px, py)
                val d = lumas[pIdx] - meanLuma
                variance += d * d
                if (lumas[pIdx] < meanLuma - 0.04f) {
                    darkR += Color.red(c); darkG += Color.green(c); darkB += Color.blue(c); darkCount++
                } else if (lumas[pIdx] > meanLuma + 0.04f) {
                    lightR += Color.red(c); lightG += Color.green(c); lightB += Color.blue(c); lightCount++
                }
                pIdx++
            }
        }
        val stdDev = sqrt(variance / 256f)

        val secHex = if (darkCount >= lightCount && darkCount > 0) {
            SpatialCatalog.toColorHex((darkR / darkCount).toInt(), (darkG / darkCount).toInt(), (darkB / darkCount).toInt())
        } else if (lightCount > 0) {
            SpatialCatalog.toColorHex((lightR / lightCount).toInt(), (lightG / lightCount).toInt(), (lightB / lightCount).toInt())
        } else {
            SpatialCatalog.toColorHex(
                (meanR * 0.85f).toInt(),
                (meanG * 0.85f).toInt(),
                (meanB * 0.85f).toInt(),
            )
        }

        // Low luminance variance on smooth surfaces (glass, fridge, tile) -> slightly smoother
        val roughness = (0.42f + stdDev * 1.9f).coerceIn(0.28f, 0.92f)

        var savedPath: String? = null
        if (texturesDir != null) {
            texturesDir.mkdirs()
            val outFile = File(texturesDir, "${sanitizeFileKey(fileKey)}.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            savedPath = outFile.absolutePath
        }
        scaled.recycle()

        SurfaceAppearance(
            dominantColorHex = SpatialCatalog.toColorHex(meanR, meanG, meanB),
            secondaryColorHex = secHex,
            roughness = roughness,
            texturePath = savedPath,
        )
    }.getOrNull()

    fun extractAppearanceAtCenter(
        bitmap: Bitmap,
        centerU: Float,
        centerV: Float,
        patchHalfPx: Float,
        texturesDir: File?,
        fileKey: String,
    ): SurfaceAppearance? {
        val box = RectF(
            (centerU - patchHalfPx).coerceAtLeast(0f),
            (centerV - patchHalfPx).coerceAtLeast(0f),
            (centerU + patchHalfPx).coerceAtMost(bitmap.width.toFloat()),
            (centerV + patchHalfPx).coerceAtMost(bitmap.height.toFloat()),
        )
        return extractAppearanceFromBox(bitmap, box, texturesDir, fileKey)
    }

    /**
     * Computes average brightness difference to avoid overwriting a well-lit sharp texture
     * with a dark/washed frame.
     */
    fun colorDistance(hexA: String?, hexB: String?): Float {
        if (hexA == null || hexB == null) return 999f
        return runCatching {
            val a = Color.parseColor(hexA)
            val b = Color.parseColor(hexB)
            abs(Color.red(a) - Color.red(b)) +
                abs(Color.green(a) - Color.green(b)) +
                abs(Color.blue(a) - Color.blue(b))
        }.getOrDefault(999f).toFloat()
    }

    private fun sanitizeFileKey(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9_\\-]+"), "_").trim('_').take(48).ifEmpty { "tex" }
}
