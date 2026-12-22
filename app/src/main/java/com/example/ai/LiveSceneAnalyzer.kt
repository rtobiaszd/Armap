package com.example.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.example.model.ObjectCategory
import com.example.model.SpatialCatalog
import com.example.model.SurfaceKind
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Instantaneous on-device visual recognition suggestion drawn live over the camera feed.
 * Combines real neural-network detections from EfficientDet-Lite0 (MediaPipe) with
 * high-precision structural computer vision for architectural elements (Parede, Piso, Porta, Janela).
 */
data class LiveSceneSuggestion(
    val id: String,
    val labelPt: String,
    val category: ObjectCategory,
    val surfaceKind: SurfaceKind,
    val confidence: Float,
    val boxNorm: RectF,          // 0f..1f in upright preview coordinates
    val dominantColorHex: String,
    val secondaryColorHex: String,
    val roughness: Float,
    val stabilityFrames: Int = 1,
    val isFromMediaPipe: Boolean = false,
)

/**
 * Hybrid offline scene analyzer combining:
 * 1. Real MediaPipe EfficientDet-Lite0 neural detections (chairs, sofas, tables, beds, TVs, fridges, plants, counters).
 * 2. Strict architectural CV detectors (Parede, Piso, Porta, Janela) tuned for low false positives.
 * 3. Multi-frame IoU tracking with EMA bounding-box smoothing so overlays lock steadily onto objects.
 */
class LiveSceneAnalyzer {

    private val prevSuggestions = mutableListOf<LiveSceneSuggestion>()

    fun analyze(
        bitmap: Bitmap,
        pitchDegrees: Float,
        mediaPipeDetections: List<FrameDetection2D> = emptyList(),
        zoomRatio: Float = 1.0f,
    ): List<LiveSceneSuggestion> {
        val raw = mutableListOf<LiveSceneSuggestion>()

        // 1. Prioritize REAL neural-network MediaPipe detections first (exact class + tight box)
        val neuralObjects = mediaPipeDetections
            .filter { it.category != ObjectCategory.UNKNOWN && it.confidence >= 0.34f }
            .sortedByDescending { it.confidence }
            .take(5)

        neuralObjects.forEachIndexed { idx, det ->
            val iw = det.imageWidth.coerceAtLeast(1).toFloat()
            val ih = det.imageHeight.coerceAtLeast(1).toFloat()
            val normBox = RectF(
                (det.boundingBox.left / iw).coerceIn(0f, 1f),
                (det.boundingBox.top / ih).coerceIn(0f, 1f),
                (det.boundingBox.right / iw).coerceIn(0f, 1f),
                (det.boundingBox.bottom / ih).coerceIn(0f, 1f),
            )
            // Ignore degenerate tiny or full-screen boxes
            if (normBox.width() < 0.05f || normBox.height() < 0.05f) return@forEachIndexed
            if (normBox.width() > 0.96f && normBox.height() > 0.96f) return@forEachIndexed

            val stats = sampleBoxStats(bitmap, normBox)
            raw += LiveSceneSuggestion(
                id = "mp_${det.category.name}_$idx",
                labelPt = det.category.displayNamePt,
                category = det.category,
                surfaceKind = if (det.category == ObjectCategory.DOOR || det.category == ObjectCategory.WINDOW) {
                    SurfaceKind.WALL
                } else {
                    SurfaceKind.OBJECT
                },
                confidence = det.confidence.coerceIn(0.35f, 0.99f),
                boxNorm = normBox,
                dominantColorHex = stats.dominantHex,
                secondaryColorHex = stats.secondaryHex,
                roughness = stats.roughness,
                isFromMediaPipe = true,
            )
        }

        // 2. Downsample frame to 64x84 for crisp structural edge & horizon analysis
        val gw = 64
        val gh = 84
        val small = Bitmap.createScaledBitmap(bitmap, gw, gh, true)
        val pixels = IntArray(gw * gh)
        small.getPixels(pixels, 0, gw, 0, 0, gw, gh)
        if (small !== bitmap) small.recycle()

        val luma = FloatArray(gw * gh)
        val rArr = IntArray(gw * gh)
        val gArr = IntArray(gw * gh)
        val bArr = IntArray(gw * gh)
        val sat = FloatArray(gw * gh)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            rArr[i] = r; gArr[i] = g; bArr[i] = b
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val mx = max(r, max(g, b)).toFloat()
            val mn = min(r, min(g, b)).toFloat()
            sat[i] = if (mx > 1f) (mx - mn) / mx else 0f
        }

        val gradX = FloatArray(gw * gh)
        val gradY = FloatArray(gw * gh)
        val edgeMag = FloatArray(gw * gh)
        val colVertEdge = FloatArray(gw)
        val rowHorizEdge = FloatArray(gh)

        for (y in 1 until gh - 1) {
            for (x in 1 until gw - 1) {
                val i = y * gw + x
                // Weighted 3x3 Sobel-like gradient for cleaner straight lines (noise resistant)
                val gx = abs(
                    (luma[i - gw + 1] + 2f * luma[i + 1] + luma[i + gw + 1]) -
                        (luma[i - gw - 1] + 2f * luma[i - 1] + luma[i + gw - 1]),
                ) * 0.25f
                val gy = abs(
                    (luma[i + gw - 1] + 2f * luma[i + gw] + luma[i + gw + 1]) -
                        (luma[i - gw - 1] + 2f * luma[i - gw] + luma[i - gw + 1]),
                ) * 0.25f
                gradX[i] = gx
                gradY[i] = gy
                edgeMag[i] = (gx + gy).coerceAtMost(1f)
                if (y in (gh * 0.12f).toInt()..(gh * 0.86f).toInt()) {
                    colVertEdge[x] += gx
                }
                rowHorizEdge[y] += gy
            }
        }

        val upperBandStats = sampleBandStats(rArr, gArr, bArr, luma, edgeMag, gw, gh, (gh * 0.10f).toInt(), (gh * 0.45f).toInt())
        val lowerBandStats = sampleBandStats(rArr, gArr, bArr, luma, edgeMag, gw, gh, (gh * 0.65f).toInt(), (gh * 0.94f).toInt())

        // 3. Structural Surface Classification (Piso & Parede)
        // Piso: detected cleanly when looking down OR when lower band is homogeneous beneath a horizontal horizon edge
        val horizonY = findHorizonRow(rowHorizEdge, gh)
        if (pitchDegrees < -20f || (pitchDegrees < -8f && lowerBandStats.edgeDensity < 0.085f && lowerBandStats.lumaStd < 0.16f)) {
            val topFrac = if (pitchDegrees < -28f) 0.26f else (horizonY.toFloat() / gh).coerceIn(0.46f, 0.72f)
            val floorBox = RectF(0.10f, topFrac, 0.90f, 0.94f)
            val fStats = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, floorBox)
            raw += LiveSceneSuggestion(
                id = "struct_floor",
                labelPt = "Piso",
                category = ObjectCategory.UNKNOWN,
                surfaceKind = SurfaceKind.FLOOR,
                confidence = if (pitchDegrees < -26f) 0.88f else 0.74f,
                boxNorm = floorBox,
                dominantColorHex = fStats.dominantHex,
                secondaryColorHex = fStats.secondaryHex,
                roughness = fStats.roughness,
            )
        }

        // Parede: upper-mid wall region with genuinely low edge texture (prevents flagging cluttered shelves as plain walls)
        if (pitchDegrees in -24f..32f && upperBandStats.edgeDensity < 0.095f && upperBandStats.lumaStd < 0.19f) {
            val bottomFrac = if (horizonY > gh * 0.42f) (horizonY.toFloat() / gh).coerceIn(0.42f, 0.66f) else 0.56f
            val wallBox = RectF(0.08f, 0.12f, 0.92f, bottomFrac)
            val wStats = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, wallBox)
            raw += LiveSceneSuggestion(
                id = "struct_wall",
                labelPt = "Parede",
                category = ObjectCategory.UNKNOWN,
                surfaceKind = SurfaceKind.WALL,
                confidence = (0.90f - upperBandStats.edgeDensity * 3.8f).coerceIn(0.58f, 0.92f),
                boxNorm = wallBox,
                dominantColorHex = wStats.dominantHex,
                secondaryColorHex = wStats.secondaryHex,
                roughness = wStats.roughness,
            )
        }

        // 4. Strict Window Detection: bright opening SIGNIFICANTLY brighter than surrounding wall + 4 strong frame edges
        if (pitchDegrees in -16f..34f) {
            detectWindowStrict(luma, gradX, gradY, rArr, gArr, bArr, gw, gh, upperBandStats.meanLuma, zoomRatio)?.let { win ->
                if (raw.none { it.isFromMediaPipe && iou(it.boxNorm, win.boxNorm) > 0.35f }) {
                    raw += win
                }
            }
        }

        // 5. Strict Door Detection: tall vertical frame reaching lower zone with strong dual edges + distinct interior color
        if (pitchDegrees in -16f..22f) {
            detectDoorStrict(colVertEdge, gradX, gradY, rArr, gArr, bArr, luma, gw, gh, upperBandStats, zoomRatio)?.let { door ->
                if (raw.none { it.isFromMediaPipe && iou(it.boxNorm, door.boxNorm) > 0.40f }) {
                    raw += door
                }
            }
        }

        // 6. Fallback CV furniture clustering ONLY when MediaPipe didn't already find objects in this frame
        if (neuralObjects.isEmpty() && pitchDegrees <= 24f) {
            detectPlantFallback(rArr, gArr, bArr, sat, luma, edgeMag, gw, gh)?.let { raw += it }
            detectFallbackFurniture(
                rArr, gArr, bArr, luma, edgeMag, gradX, gradY, gw, gh,
                upperBandStats.meanR, upperBandStats.meanG, upperBandStats.meanB,
            ).forEach { cand ->
                if (raw.none { it.surfaceKind == SurfaceKind.OBJECT && iou(it.boxNorm, cand.boxNorm) > 0.38f }) {
                    raw += cand
                }
            }
        }

        // 7. Temporal IoU Tracking + EMA Box Smoothing (eliminates jumpy boxes!)
        val prioritized = (raw.filter { it.isFromMediaPipe } + raw.filter { !it.isFromMediaPipe }.sortedByDescending { it.confidence })
            .take(6)

        val stabilized = prioritized.map { cand ->
            val prev = prevSuggestions.firstOrNull {
                (it.labelPt == cand.labelPt || it.category == cand.category && cand.category != ObjectCategory.UNKNOWN) &&
                    iou(it.boxNorm, cand.boxNorm) > 0.22f
            }
            if (prev != null) {
                val a = if (cand.isFromMediaPipe) 0.58f else 0.38f
                val smoothed = RectF(
                    prev.boxNorm.left * (1f - a) + cand.boxNorm.left * a,
                    prev.boxNorm.top * (1f - a) + cand.boxNorm.top * a,
                    prev.boxNorm.right * (1f - a) + cand.boxNorm.right * a,
                    prev.boxNorm.bottom * (1f - a) + cand.boxNorm.bottom * a,
                )
                cand.copy(
                    boxNorm = smoothed,
                    stabilityFrames = (prev.stabilityFrames + 1).coerceAtMost(24),
                    confidence = (prev.confidence * 0.52f + cand.confidence * 0.48f).coerceIn(0.35f, 0.98f),
                )
            } else {
                cand
            }
        }

        prevSuggestions.clear()
        prevSuggestions.addAll(stabilized)
        return stabilized
    }

    private fun findHorizonRow(rowHorizEdge: FloatArray, gh: Int): Int {
        val start = (gh * 0.38f).toInt()
        val end = (gh * 0.72f).toInt()
        var bestRow = (gh * 0.58f).toInt()
        var bestVal = -1f
        for (y in start..end) {
            if (rowHorizEdge[y] > bestVal) {
                bestVal = rowHorizEdge[y]
                bestRow = y
            }
        }
        return bestRow
    }

    private fun detectWindowStrict(
        luma: FloatArray, gradX: FloatArray, gradY: FloatArray,
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        gw: Int, gh: Int, wallMeanLuma: Float,
        zoomRatio: Float,
    ): LiveSceneSuggestion? {
        // Window interior must be markedly brighter than average wall (stops white walls triggering false windows!)
        val brightThreshold = max(0.80f, wallMeanLuma + 0.16f).coerceAtMost(0.95f)
        var minX = gw; var maxX = -1; var minY = gh; var maxY = -1; var brightCount = 0
        for (y in (gh * 0.06f).toInt() until (gh * 0.62f).toInt()) {
            for (x in (gw * 0.06f).toInt() until (gw * 0.94f).toInt()) {
                val i = y * gw + x
                if (luma[i] >= brightThreshold) {
                    brightCount++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (maxX <= minX || maxY <= minY) return null
        val boxW = maxX - minX + 1
        val boxH = maxY - minY + 1
        val areaFrac = (boxW * boxH).toFloat() / (gw * gh)
        val minArea = if (zoomRatio < 0.75f) 0.035f else 0.06f
        if (areaFrac !in minArea..0.38f || brightCount < (boxW * boxH * 0.62f)) return null

        // Require real framing contrast on at least 3 of 4 borders
        var topG = 0f; var botG = 0f
        for (x in minX..maxX) {
            if (minY > 1) topG += gradY[minY * gw + x] + gradY[(minY - 1) * gw + x]
            if (maxY < gh - 2) botG += gradY[maxY * gw + x] + gradY[(maxY + 1) * gw + x]
        }
        var leftG = 0f; var rightG = 0f
        for (y in minY..maxY) {
            if (minX > 1) leftG += gradX[y * gw + minX] + gradX[y * gw + minX - 1]
            if (maxX < gw - 2) rightG += gradX[y * gw + maxX] + gradX[y * gw + maxX + 1]
        }
        val strongSides = listOf(
            topG / boxW > 0.09f,
            botG / boxW > 0.09f,
            leftG / boxH > 0.09f,
            rightG / boxH > 0.09f,
        ).count { it }
        if (strongSides < 3) return null

        val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
        val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        return LiveSceneSuggestion(
            id = "cv_window",
            labelPt = "Janela",
            category = ObjectCategory.WINDOW,
            surfaceKind = SurfaceKind.WALL,
            confidence = (0.60f + strongSides * 0.06f).coerceIn(0.60f, 0.88f),
            boxNorm = box,
            dominantColorHex = st.dominantHex,
            secondaryColorHex = st.secondaryHex,
            roughness = 0.22f,
        )
    }

    private fun detectDoorStrict(
        colVertEdge: FloatArray,
        gradX: FloatArray, gradY: FloatArray,
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gw: Int, gh: Int,
        wallStats: BoxStats,
        zoomRatio: Float,
    ): LiveSceneSuggestion? {
        val avgEdge = colVertEdge.average().toFloat().coerceAtLeast(0.01f)
        val minSpan = if (zoomRatio < 0.75f) 0.14f else 0.22f
        val maxSpan = if (zoomRatio < 0.75f) 0.44f else 0.56f

        val lx = ((gw * 0.08f).toInt()..(gw * 0.45f).toInt()).maxByOrNull { colVertEdge[it] } ?: return null
        val rx = ((gw * 0.52f).toInt()..(gw * 0.92f).toInt()).maxByOrNull { colVertEdge[it] } ?: return null
        val spanFrac = (rx - lx).toFloat() / gw
        if (spanFrac !in minSpan..maxSpan) return null
        if (colVertEdge[lx] < avgEdge * 1.95f || colVertEdge[rx] < avgEdge * 1.95f) return null

        // Verify vertical edge CONTINUITY across >= 60% of the door height (rules out random wall objects!)
        val yTop = (gh * 0.12f).toInt()
        val yBot = (gh * 0.88f).toInt()
        var contL = 0; var contR = 0
        for (y in yTop..yBot) {
            if (gradX[y * gw + lx] > 0.045f) contL++
            if (gradX[y * gw + rx] > 0.045f) contR++
        }
        val spanH = (yBot - yTop + 1).coerceAtLeast(1)
        if (contL.toFloat() / spanH < 0.52f || contR.toFloat() / spanH < 0.52f) return null

        // Verify interior panel is reasonably distinct from wall color AND uniform (not a hallway clutter)
        val box = RectF(lx.toFloat() / gw, 0.12f, rx.toFloat() / gw, 0.90f)
        val inside = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        val colorDelta = abs(inside.meanR - wallStats.meanR) +
            abs(inside.meanG - wallStats.meanG) +
            abs(inside.meanB - wallStats.meanB)
        if (colorDelta < 28 && inside.lumaStd > 0.18f) return null

        // Check for horizontal lintel top edge
        var topLintel = 0f
        for (x in lx..rx) topLintel += gradY[yTop * gw + x] + gradY[(yTop + 2).coerceAtMost(gh - 1) * gw + x]
        val lintelBoost = if (topLintel / (rx - lx + 1) > 0.05f) 0.08f else 0f

        val conf = ((colVertEdge[lx] + colVertEdge[rx]) / (avgEdge * 5.2f) + lintelBoost).coerceIn(0.56f, 0.87f)
        return LiveSceneSuggestion(
            id = "cv_door",
            labelPt = "Porta",
            category = ObjectCategory.DOOR,
            surfaceKind = SurfaceKind.WALL,
            confidence = conf,
            boxNorm = box,
            dominantColorHex = inside.dominantHex,
            secondaryColorHex = inside.secondaryHex,
            roughness = inside.roughness,
        )
    }

    private fun detectPlantFallback(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, sat: FloatArray,
        luma: FloatArray, edgeMag: FloatArray,
        gw: Int, gh: Int,
    ): LiveSceneSuggestion? {
        var minX = gw; var maxX = -1; var minY = gh; var maxY = -1; var greenCount = 0; var edgeSum = 0f
        for (y in (gh * 0.15f).toInt() until (gh * 0.92f).toInt()) {
            for (x in (gw * 0.05f).toInt() until (gw * 0.95f).toInt()) {
                val i = y * gw + x
                val g = gArr[i]; val r = rArr[i]; val b = bArr[i]
                if (g > r * 1.18f && g > b * 1.24f && g > 55 && sat[i] > 0.25f) {
                    greenCount++
                    edgeSum += edgeMag[i]
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (greenCount < 65 || maxX <= minX || maxY <= minY) return null
        // Foliage has noticeable leaf edge density (avoids green painted walls!)
        if (edgeSum / greenCount < 0.055f) return null
        val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
        val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        return LiveSceneSuggestion(
            id = "cv_plant",
            labelPt = "Planta",
            category = ObjectCategory.PLANT,
            surfaceKind = SurfaceKind.OBJECT,
            confidence = (0.55f + (greenCount / 280f).coerceAtMost(0.25f)),
            boxNorm = box,
            dominantColorHex = st.dominantHex,
            secondaryColorHex = st.secondaryHex,
            roughness = 0.78f,
        )
    }

    private fun detectFallbackFurniture(
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        luma: FloatArray, edgeMag: FloatArray,
        gradX: FloatArray, gradY: FloatArray,
        gw: Int, gh: Int,
        bgR: Int, bgG: Int, bgB: Int,
    ): List<LiveSceneSuggestion> {
        // Detect dark crisp TV screen on wall even if MediaPipe is temporarily occluded
        var tvMinX = gw; var tvMaxX = -1; var tvMinY = gh; var tvMaxY = -1; var darkCount = 0
        for (y in (gh * 0.18f).toInt() until (gh * 0.62f).toInt()) {
            for (x in (gw * 0.08f).toInt() until (gw * 0.92f).toInt()) {
                val i = y * gw + x
                if (luma[i] < 0.15f && edgeMag[i] < 0.09f) {
                    darkCount++
                    if (x < tvMinX) tvMinX = x; if (x > tvMaxX) tvMaxX = x
                    if (y < tvMinY) tvMinY = y; if (y > tvMaxY) tvMaxY = y
                }
            }
        }
        val out = mutableListOf<LiveSceneSuggestion>()
        if (darkCount > 90 && tvMaxX > tvMinX && tvMaxY > tvMinY) {
            val wFrac = (tvMaxX - tvMinX + 1f) / gw
            val hFrac = (tvMaxY - tvMinY + 1f) / gh
            val aspect = wFrac / hFrac.coerceAtLeast(0.05f)
            val fill = darkCount.toFloat() / ((tvMaxX - tvMinX + 1) * (tvMaxY - tvMinY + 1)).coerceAtLeast(1)
            if (wFrac in 0.24f..0.72f && aspect in 1.25f..2.45f && fill > 0.64f) {
                val box = RectF(tvMinX.toFloat() / gw, tvMinY.toFloat() / gh, (tvMaxX + 1f) / gw, (tvMaxY + 1f) / gh)
                val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
                out += LiveSceneSuggestion(
                    id = "cv_tv",
                    labelPt = "TV",
                    category = ObjectCategory.TV,
                    surfaceKind = SurfaceKind.OBJECT,
                    confidence = 0.64f,
                    boxNorm = box,
                    dominantColorHex = st.dominantHex,
                    secondaryColorHex = st.secondaryHex,
                    roughness = 0.22f,
                )
            }
        }

        // Foreground salient object clusters with stricter threshold + morphological isolation
        val isSalient = BooleanArray(gw * gh)
        for (y in (gh * 0.28f).toInt() until (gh * 0.92f).toInt()) {
            for (x in 2 until gw - 2) {
                val i = y * gw + x
                val colorDist = abs(rArr[i] - bgR) + abs(gArr[i] - bgG) + abs(bArr[i] - bgB)
                if (colorDist > 105 && edgeMag[i] > 0.05f) {
                    isSalient[i] = true
                }
            }
        }

        val visited = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        for (sy in (gh * 0.32f).toInt() until (gh * 0.90f).toInt() step 2) {
            for (sx in 4 until gw - 4 step 2) {
                val start = sy * gw + sx
                if (!isSalient[start] || visited[start]) continue
                var head = 0; var tail = 0
                queue[tail++] = start
                visited[start] = true
                var minX = sx; var maxX = sx; var minY = sy; var maxY = sy; var count = 0
                var gXSum = 0f; var gYSum = 0f

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % gw; val cy = cur / gw
                    count++; gXSum += gradX[cur]; gYSum += gradY[cur]
                    if (cx < minX) minX = cx; if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy; if (cy > maxY) maxY = cy
                    val nbs = intArrayOf(cur - 1, cur + 1, cur - gw, cur + gw)
                    for (nb in nbs) {
                        if (nb in 0 until gw * gh && !visited[nb] && isSalient[nb]) {
                            visited[nb] = true
                            queue[tail++] = nb
                        }
                    }
                }

                val wFrac = (maxX - minX + 1f) / gw
                val hFrac = (maxY - minY + 1f) / gh
                val centerY = ((minY + maxY) / 2f) / gh
                val aspect = wFrac / hFrac.coerceAtLeast(0.05f)
                if (count < 72 || wFrac !in 0.16f..0.78f || hFrac !in 0.14f..0.68f) continue

                val horizDominance = gYSum / (gXSum + 0.01f)
                val cat = when {
                    hFrac >= 0.46f && wFrac in 0.18f..0.44f && horizDominance < 1.15f -> ObjectCategory.WARDROBE
                    wFrac >= 0.44f && centerY >= 0.60f && aspect >= 1.48f -> ObjectCategory.SOFA
                    aspect >= 1.28f && horizDominance > 1.12f && centerY in 0.44f..0.76f -> ObjectCategory.DINING_TABLE
                    wFrac in 0.16f..0.38f && hFrac in 0.20f..0.48f && centerY >= 0.48f -> ObjectCategory.CHAIR
                    else -> continue // Skip ambiguous blobs instead of guessing random furniture!
                }

                val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
                val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
                out += LiveSceneSuggestion(
                    id = "cv_${cat.name}_${minX}_${minY}",
                    labelPt = cat.displayNamePt,
                    category = cat,
                    surfaceKind = SurfaceKind.OBJECT,
                    confidence = (0.48f + (count / 450f).coerceAtMost(0.20f)).coerceIn(0.46f, 0.68f),
                    boxNorm = box,
                    dominantColorHex = st.dominantHex,
                    secondaryColorHex = st.secondaryHex,
                    roughness = st.roughness,
                )
            }
        }
        return out.sortedByDescending { it.confidence }.take(2)
    }

    private data class BoxStats(
        val dominantHex: String,
        val secondaryHex: String,
        val roughness: Float,
        val meanR: Int,
        val meanG: Int,
        val meanB: Int,
        val meanLuma: Float,
        val lumaStd: Float,
        val edgeDensity: Float = 0f,
    )

    private fun sampleBandStats(
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        luma: FloatArray, edgeMag: FloatArray,
        gw: Int, gh: Int, yStart: Int, yEnd: Int,
    ): BoxStats {
        val ys = yStart.coerceIn(0, gh - 1)
        val ye = yEnd.coerceIn(ys + 1, gh)
        var sr = 0L; var sg = 0L; var sb = 0L; var lSum = 0f; var eSum = 0f; var cnt = 0
        for (y in ys until ye) {
            for (x in 4 until gw - 4) {
                val i = y * gw + x
                sr += rArr[i]; sg += gArr[i]; sb += bArr[i]
                lSum += luma[i]; eSum += edgeMag[i]; cnt++
            }
        }
        if (cnt == 0) return BoxStats("#CBD5E1", "#94A3B8", 0.72f, 200, 205, 212, 0.78f, 0.08f, 0.04f)
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        val ml = lSum / cnt
        var varSum = 0f
        for (y in ys until ye) {
            for (x in 4 until gw - 4) {
                val d = luma[y * gw + x] - ml
                varSum += d * d
            }
        }
        val std = sqrt(varSum / cnt)
        return BoxStats(
            dominantHex = SpatialCatalog.toColorHex(mr, mg, mb),
            secondaryHex = SpatialCatalog.toColorHex((mr * 0.80f).toInt(), (mg * 0.80f).toInt(), (mb * 0.80f).toInt()),
            roughness = (0.40f + std * 1.9f).coerceIn(0.25f, 0.92f),
            meanR = mr, meanG = mg, meanB = mb, meanLuma = ml, lumaStd = std,
            edgeDensity = eSum / cnt,
        )
    }

    private fun sampleBoxStatsFromGrid(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gw: Int, gh: Int, box: RectF,
    ): BoxStats {
        val x0 = (box.left * gw).toInt().coerceIn(0, gw - 1)
        val x1 = (box.right * gw).toInt().coerceIn(x0 + 1, gw)
        val y0 = (box.top * gh).toInt().coerceIn(0, gh - 1)
        val y1 = (box.bottom * gh).toInt().coerceIn(y0 + 1, gh)
        var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0; var lSum = 0f
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val i = y * gw + x
                sr += rArr[i]; sg += gArr[i]; sb += bArr[i]; lSum += luma[i]; cnt++
            }
        }
        if (cnt == 0) return BoxStats("#CBD5E1", "#94A3B8", 0.7f, 200, 205, 212, 0.78f, 0.08f)
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        val ml = lSum / cnt
        var varSum = 0f
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val d = luma[y * gw + x] - ml
                varSum += d * d
            }
        }
        val std = sqrt(varSum / cnt)
        return BoxStats(
            dominantHex = SpatialCatalog.toColorHex(mr, mg, mb),
            secondaryHex = SpatialCatalog.toColorHex((mr * 0.78f).toInt(), (mg * 0.78f).toInt(), (mb * 0.78f).toInt()),
            roughness = (0.38f + std * 1.85f).coerceIn(0.24f, 0.92f),
            meanR = mr, meanG = mg, meanB = mb, meanLuma = ml, lumaStd = std,
        )
    }

    private fun sampleBoxStats(bitmap: Bitmap, normBox: RectF): BoxStats {
        val x0 = (normBox.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = (normBox.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = (normBox.right * bitmap.width).toInt().coerceIn(x0 + 1, bitmap.width)
        val y1 = (normBox.bottom * bitmap.height).toInt().coerceIn(y0 + 1, bitmap.height)
        val stepX = max(1, (x1 - x0) / 10)
        val stepY = max(1, (y1 - y0) / 10)
        var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0; var lSum = 0f
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                sr += r; sg += g; sb += b
                lSum += (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                cnt++
                x += stepX
            }
            y += stepY
        }
        if (cnt == 0) return BoxStats("#94A3B8", "#64748B", 0.65f, 148, 163, 184, 0.6f, 0.1f)
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        return BoxStats(
            dominantHex = SpatialCatalog.toColorHex(mr, mg, mb),
            secondaryHex = SpatialCatalog.toColorHex((mr * 0.78f).toInt(), (mg * 0.78f).toInt(), (mb * 0.78f).toInt()),
            roughness = 0.60f,
            meanR = mr, meanG = mg, meanB = mb, meanLuma = lSum / cnt, lumaStd = 0.1f,
        )
    }

    private fun iou(a: RectF, b: RectF): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val inter = (right - left) * (bottom - top)
        val areaA = max(0f, a.width()) * max(0f, a.height())
        val areaB = max(0f, b.width()) * max(0f, b.height())
        val union = areaA + areaB - inter
        return if (union <= 0f) 0f else inter / union
    }
}
