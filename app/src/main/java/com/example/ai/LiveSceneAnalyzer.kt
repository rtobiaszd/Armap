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
 * Instantaneous on-device visual recognition suggestion drawn live over the camera feed
 * so the user immediately sees what the local analyzer recognizes (Parede, Porta, Janela,
 * Mesa, Cadeira, Sofá, TV, Planta, Piso, etc.) even without an external .tflite file.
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
 * Real-time, 100% offline CPU computer-vision scene analyzer running directly on live
 * CameraX / ARCore RGB frames (~15–30ms). Combines:
 * - Coarse 12x16 luminance/color/HSV/gradient grid
 * - Edge density & horizontal/vertical structural line histograms (doors, windows, walls)
 * - Salient foreground region clustering (tables, chairs, sofas, beds, TVs, plants)
 * - Device pitch angle so floors/walls/furniture are separated cleanly
 */
class LiveSceneAnalyzer {

    private val prevSuggestions = mutableListOf<LiveSceneSuggestion>()

    fun analyze(
        bitmap: Bitmap,
        pitchDegrees: Float,
        mediaPipeDetections: List<FrameDetection2D> = emptyList(),
    ): List<LiveSceneSuggestion> {
        val raw = mutableListOf<LiveSceneSuggestion>()

        // 1. Always prioritize real MediaPipe detections first if a .tflite model is active
        mediaPipeDetections.forEachIndexed { idx, det ->
            val iw = det.imageWidth.coerceAtLeast(1).toFloat()
            val ih = det.imageHeight.coerceAtLeast(1).toFloat()
            val normBox = RectF(
                (det.boundingBox.left / iw).coerceIn(0f, 1f),
                (det.boundingBox.top / ih).coerceIn(0f, 1f),
                (det.boundingBox.right / iw).coerceIn(0f, 1f),
                (det.boundingBox.bottom / ih).coerceIn(0f, 1f),
            )
            val stats = sampleBoxStats(bitmap, normBox)
            raw += LiveSceneSuggestion(
                id = "mp_${det.category.name}_$idx",
                labelPt = det.category.displayNamePt,
                category = det.category,
                surfaceKind = if (det.category == ObjectCategory.DOOR || det.category == ObjectCategory.WINDOW) SurfaceKind.WALL else SurfaceKind.OBJECT,
                confidence = det.confidence.coerceIn(0.4f, 0.99f),
                boxNorm = normBox,
                dominantColorHex = stats.dominantHex,
                secondaryColorHex = stats.secondaryHex,
                roughness = stats.roughness,
                isFromMediaPipe = true,
            )
        }

        // 2. Downsample frame to 48x64 for fast edge/color/region analysis (zero external models)
        val gw = 48
        val gh = 64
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

        // Sobel horizontal & vertical edge magnitudes + column/row energy profiles
        val colVertEdge = FloatArray(gw)
        val rowHorizEdge = FloatArray(gh)
        val edgeMag = FloatArray(gw * gh)
        var upperEdgeSum = 0f; var upperCount = 0
        var lowerEdgeSum = 0f; var lowerCount = 0

        for (y in 1 until gh - 1) {
            for (x in 1 until gw - 1) {
                val i = y * gw + x
                val gx = abs(luma[i + 1] - luma[i - 1])
                val gy = abs(luma[i + gw] - luma[i - gw])
                edgeMag[i] = (gx + gy).coerceAtMost(1f)
                colVertEdge[x] += gx
                rowHorizEdge[y] += gy
                if (y < gh / 2) {
                    upperEdgeSum += edgeMag[i]; upperCount++
                } else {
                    lowerEdgeSum += edgeMag[i]; lowerCount++
                }
            }
        }
        val upperEdgeAvg = if (upperCount > 0) upperEdgeSum / upperCount else 0f
        val lowerEdgeAvg = if (lowerCount > 0) lowerEdgeSum / lowerCount else 0f

        // Compute background dominant color from upper wall band (y in 12%..42%)
        val bgStats = sampleBandStats(rArr, gArr, bArr, luma, gw, gh, yStart = 8, yEnd = 27)
        val bgR = bgStats.meanR; val bgG = bgStats.meanG; val bgB = bgStats.meanB

        // 3. Primary Structural Surface Classification (Piso vs Parede)
        if (pitchDegrees < -24f) {
            val floorBox = RectF(0.14f, 0.34f, 0.86f, 0.90f)
            val fStats = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, floorBox)
            raw += LiveSceneSuggestion(
                id = "struct_floor",
                labelPt = "Piso",
                category = ObjectCategory.UNKNOWN,
                surfaceKind = SurfaceKind.FLOOR,
                confidence = if (lowerEdgeAvg < 0.14f) 0.86f else 0.72f,
                boxNorm = floorBox,
                dominantColorHex = fStats.dominantHex,
                secondaryColorHex = fStats.secondaryHex,
                roughness = fStats.roughness,
            )
        } else if (pitchDegrees in -24f..32f && upperEdgeAvg < 0.16f) {
            val wallBox = RectF(0.10f, 0.14f, 0.90f, 0.56f)
            val wStats = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, wallBox)
            raw += LiveSceneSuggestion(
                id = "struct_wall",
                labelPt = "Parede",
                category = ObjectCategory.UNKNOWN,
                surfaceKind = SurfaceKind.WALL,
                confidence = (0.88f - upperEdgeAvg * 2.2f).coerceIn(0.55f, 0.92f),
                boxNorm = wallBox,
                dominantColorHex = wStats.dominantHex,
                secondaryColorHex = wStats.secondaryHex,
                roughness = wStats.roughness,
            )
        }

        // 4. Door Detection (two tall strong vertical frame edges enclosing distinct tall panel)
        detectDoorCandidate(colVertEdge, rArr, gArr, bArr, luma, gw, gh, pitchDegrees)?.let { raw += it }

        // 5. Window Detection (bright crisp rectangle in upper/mid half)
        detectWindowCandidate(luma, edgeMag, rArr, gArr, bArr, gw, gh, pitchDegrees)?.let { raw += it }

        // 6. TV / Monitor Detection (dark low-roughness horizontal rectangle in mid/upper band)
        detectTvCandidate(luma, edgeMag, rArr, gArr, bArr, gw, gh, pitchDegrees)?.let { raw += it }

        // 7. Plant Detection (natural green hue cluster)
        detectPlantCandidate(rArr, gArr, bArr, sat, luma, gw, gh)?.let { raw += it }

        // 8. Salient Furniture Proposals (Mesa, Cadeira, Sofá, Cama, Geladeira/Armário)
        detectFurnitureClusters(
            rArr, gArr, bArr, luma, edgeMag, gw, gh,
            bgR, bgG, bgB, pitchDegrees,
        ).forEach { cand ->
            if (raw.none { iou(it.boxNorm, cand.boxNorm) > 0.45f && it.surfaceKind == SurfaceKind.OBJECT }) {
                raw += cand
            }
        }

        // Temporal stabilization: boost stabilityFrames when same label+region persists across frames
        val stabilized = raw
            .sortedByDescending { it.confidence }
            .take(5)
            .map { cand ->
                val prev = prevSuggestions.firstOrNull {
                    it.labelPt == cand.labelPt && iou(it.boxNorm, cand.boxNorm) > 0.25f
                }
                if (prev != null) {
                    cand.copy(
                        stabilityFrames = (prev.stabilityFrames + 1).coerceAtMost(20),
                        confidence = ((prev.confidence * 0.6f) + (cand.confidence * 0.4f)).coerceIn(0.4f, 0.96f),
                    )
                } else cand
            }

        prevSuggestions.clear()
        prevSuggestions.addAll(stabilized)
        return stabilized
    }

    private fun detectDoorCandidate(
        colVertEdge: FloatArray,
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gw: Int, gh: Int, pitchDegrees: Float,
    ): LiveSceneSuggestion? {
        if (pitchDegrees !in -18f..22f) return null
        // Look for left peak in 10..42 and right peak in 58..90 of frame width
        val avgEdge = colVertEdge.average().toFloat().coerceAtLeast(0.01f)
        val leftRange = (gw * 0.08f).toInt()..(gw * 0.42f).toInt()
        val rightRange = (gw * 0.56f).toInt()..(gw * 0.92f).toInt()
        val lx = leftRange.maxByOrNull { colVertEdge[it] } ?: return null
        val rx = rightRange.maxByOrNull { colVertEdge[it] } ?: return null
        val spanFrac = (rx - lx).toFloat() / gw
        if (spanFrac !in 0.22f..0.58f) return null

        val strongBoth = colVertEdge[lx] > avgEdge * 1.65f && colVertEdge[rx] > avgEdge * 1.65f
        if (!strongBoth) return null

        val box = RectF(lx.toFloat() / gw, 0.14f, rx.toFloat() / gw, 0.92f)
        val insideStats = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        val conf = (((colVertEdge[lx] + colVertEdge[rx]) / (avgEdge * 4.6f))).coerceIn(0.54f, 0.86f)
        return LiveSceneSuggestion(
            id = "cv_door",
            labelPt = "Porta",
            category = ObjectCategory.DOOR,
            surfaceKind = SurfaceKind.WALL,
            confidence = conf,
            boxNorm = box,
            dominantColorHex = insideStats.dominantHex,
            secondaryColorHex = insideStats.secondaryHex,
            roughness = insideStats.roughness,
        )
    }

    private fun detectWindowCandidate(
        luma: FloatArray, edgeMag: FloatArray,
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        gw: Int, gh: Int, pitchDegrees: Float,
    ): LiveSceneSuggestion? {
        if (pitchDegrees !in -15f..35f) return null
        var minX = gw; var maxX = -1; var minY = gh; var maxY = -1; var brightCount = 0
        for (y in (gh * 0.08f).toInt() until (gh * 0.58f).toInt()) {
            for (x in (gw * 0.08f).toInt() until (gw * 0.92f).toInt()) {
                val i = y * gw + x
                if (luma[i] > 0.82f) {
                    brightCount++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        val boxArea = if (maxX > minX && maxY > minY) ((maxX - minX) * (maxY - minY)).toFloat() / (gw * gh) else 0f
        if (boxArea !in 0.07f..0.42f || brightCount < 60) return null
        val fillRatio = brightCount.toFloat() / ((maxX - minX + 1) * (maxY - minY + 1)).coerceAtLeast(1)
        if (fillRatio < 0.52f) return null

        val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
        val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        return LiveSceneSuggestion(
            id = "cv_window",
            labelPt = "Janela",
            category = ObjectCategory.WINDOW,
            surfaceKind = SurfaceKind.WALL,
            confidence = (0.58f + fillRatio * 0.25f).coerceIn(0.55f, 0.88f),
            boxNorm = box,
            dominantColorHex = st.dominantHex,
            secondaryColorHex = st.secondaryHex,
            roughness = 0.22f,
        )
    }

    private fun detectTvCandidate(
        luma: FloatArray, edgeMag: FloatArray,
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        gw: Int, gh: Int, pitchDegrees: Float,
    ): LiveSceneSuggestion? {
        if (pitchDegrees !in -15f..25f) return null
        var minX = gw; var maxX = -1; var minY = gh; var maxY = -1; var darkCount = 0
        for (y in (gh * 0.20f).toInt() until (gh * 0.65f).toInt()) {
            for (x in (gw * 0.10f).toInt() until (gw * 0.90f).toInt()) {
                val i = y * gw + x
                if (luma[i] < 0.16f && edgeMag[i] < 0.12f) {
                    darkCount++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (darkCount < 75 || maxX <= minX || maxY <= minY) return null
        val wFrac = (maxX - minX + 1f) / gw
        val hFrac = (maxY - minY + 1f) / gh
        val aspect = wFrac / hFrac.coerceAtLeast(0.05f)
        val fill = darkCount.toFloat() / ((maxX - minX + 1) * (maxY - minY + 1)).coerceAtLeast(1)
        if (wFrac !in 0.26f..0.78f || aspect !in 1.15f..2.6f || fill < 0.56f) return null

        val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
        val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        return LiveSceneSuggestion(
            id = "cv_tv",
            labelPt = "TV",
            category = ObjectCategory.TV,
            surfaceKind = SurfaceKind.OBJECT,
            confidence = (0.58f + fill * 0.25f).coerceIn(0.55f, 0.87f),
            boxNorm = box,
            dominantColorHex = st.dominantHex,
            secondaryColorHex = st.secondaryHex,
            roughness = 0.24f,
        )
    }

    private fun detectPlantCandidate(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, sat: FloatArray, luma: FloatArray,
        gw: Int, gh: Int,
    ): LiveSceneSuggestion? {
        var minX = gw; var maxX = -1; var minY = gh; var maxY = -1; var greenCount = 0
        for (y in (gh * 0.15f).toInt() until (gh * 0.92f).toInt()) {
            for (x in (gw * 0.05f).toInt() until (gw * 0.95f).toInt()) {
                val i = y * gw + x
                val g = gArr[i]; val r = rArr[i]; val b = bArr[i]
                if (g > r * 1.18f && g > b * 1.22f && g > 55 && sat[i] > 0.24f) {
                    greenCount++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (greenCount < 45 || maxX <= minX || maxY <= minY) return null
        val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
        val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
        return LiveSceneSuggestion(
            id = "cv_plant",
            labelPt = "Planta",
            category = ObjectCategory.PLANT,
            surfaceKind = SurfaceKind.OBJECT,
            confidence = (0.56f + (greenCount / 220f).coerceAtMost(0.28f)),
            boxNorm = box,
            dominantColorHex = st.dominantHex,
            secondaryColorHex = st.secondaryHex,
            roughness = 0.78f,
        )
    }

    private fun detectFurnitureClusters(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray, edgeMag: FloatArray,
        gw: Int, gh: Int,
        bgR: Int, bgG: Int, bgB: Int,
        pitchDegrees: Float,
    ): List<LiveSceneSuggestion> {
        if (pitchDegrees > 25f) return emptyList()
        // Analyze central/lower region where furniture sits (y: 34%..92%)
        val visited = BooleanArray(gw * gh)
        val isSalient = BooleanArray(gw * gh)
        for (y in (gh * 0.30f).toInt() until (gh * 0.92f).toInt()) {
            for (x in 2 until gw - 2) {
                val i = y * gw + x
                val dr = abs(rArr[i] - bgR)
                val dg = abs(gArr[i] - bgG)
                val db = abs(bArr[i] - bgB)
                val colorDist = dr + dg + db
                if (colorDist > 85 || edgeMag[i] > 0.19f) {
                    isSalient[i] = true
                }
            }
        }

        val clusters = mutableListOf<LiveSceneSuggestion>()
        val queue = IntArray(gw * gh)
        for (sy in (gh * 0.30f).toInt() until (gh * 0.92f).toInt() step 2) {
            for (sx in 2 until gw - 2 step 2) {
                val start = sy * gw + sx
                if (!isSalient[start] || visited[start]) continue
                var head = 0; var tail = 0
                queue[tail++] = start
                visited[start] = true
                var minX = sx; var maxX = sx; var minY = sy; var maxY = sy; var count = 0

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % gw
                    val cy = cur / gw
                    count++
                    if (cx < minX) minX = cx; if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy; if (cy > maxY) maxY = cy

                    val neighbors = intArrayOf(cur - 1, cur + 1, cur - gw, cur + gw)
                    for (nb in neighbors) {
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
                if (count < 42 || wFrac < 0.16f || hFrac < 0.14f) continue
                // Skip whole-frame noise blobs
                if (wFrac > 0.88f && hFrac > 0.56f) continue

                val cat = when {
                    wFrac >= 0.48f && centerY >= 0.62f && aspect >= 1.45f -> ObjectCategory.SOFA
                    wFrac >= 0.52f && centerY >= 0.58f && hFrac >= 0.24f -> ObjectCategory.BED
                    aspect >= 1.25f && centerY in 0.44f..0.76f -> ObjectCategory.DINING_TABLE
                    hFrac >= 0.44f && wFrac in 0.18f..0.44f -> ObjectCategory.WARDROBE
                    wFrac in 0.16f..0.38f && hFrac in 0.20f..0.44f && centerY >= 0.48f -> ObjectCategory.CHAIR
                    else -> ObjectCategory.COUNTER
                }

                val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
                val st = sampleBoxStatsFromGrid(rArr, gArr, bArr, luma, gw, gh, box)
                val conf = (0.48f + (count / 340f).coerceAtMost(0.28f)).coerceIn(0.48f, 0.76f)
                clusters += LiveSceneSuggestion(
                    id = "cv_${cat.name}_${minX}_${minY}",
                    labelPt = cat.displayNamePt,
                    category = cat,
                    surfaceKind = SurfaceKind.OBJECT,
                    confidence = conf,
                    boxNorm = box,
                    dominantColorHex = st.dominantHex,
                    secondaryColorHex = st.secondaryHex,
                    roughness = st.roughness,
                )
            }
        }
        return clusters.sortedByDescending { it.confidence }.take(2)
    }

    private data class BoxStats(
        val dominantHex: String,
        val secondaryHex: String,
        val roughness: Float,
        val meanR: Int,
        val meanG: Int,
        val meanB: Int,
    )

    private fun sampleBandStats(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gw: Int, gh: Int, yStart: Int, yEnd: Int,
    ): BoxStats {
        val ys = yStart.coerceIn(0, gh - 1)
        val ye = yEnd.coerceIn(ys + 1, gh)
        var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0
        var lSum = 0f
        for (y in ys until ye) {
            for (x in 4 until gw - 4) {
                val i = y * gw + x
                sr += rArr[i]; sg += gArr[i]; sb += bArr[i]; lSum += luma[i]; cnt++
            }
        }
        if (cnt == 0) return BoxStats("#CBD5E1", "#94A3B8", 0.7f, 200, 205, 212)
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        val ml = lSum / cnt
        var varSum = 0f
        for (y in ys until ye) {
            for (x in 4 until gw - 4) {
                val d = luma[y * gw + x] - ml
                varSum += d * d
            }
        }
        val rough = (0.40f + sqrt(varSum / cnt) * 1.9f).coerceIn(0.25f, 0.92f)
        return BoxStats(
            dominantHex = SpatialCatalog.toColorHex(mr, mg, mb),
            secondaryHex = SpatialCatalog.toColorHex((mr * 0.80f).toInt(), (mg * 0.80f).toInt(), (mb * 0.80f).toInt()),
            roughness = rough,
            meanR = mr, meanG = mg, meanB = mb,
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
        if (cnt == 0) return BoxStats("#CBD5E1", "#94A3B8", 0.7f, 200, 205, 212)
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        val ml = lSum / cnt
        var varSum = 0f
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val d = luma[y * gw + x] - ml
                varSum += d * d
            }
        }
        val rough = (0.38f + sqrt(varSum / cnt) * 1.85f).coerceIn(0.24f, 0.92f)
        return BoxStats(
            dominantHex = SpatialCatalog.toColorHex(mr, mg, mb),
            secondaryHex = SpatialCatalog.toColorHex((mr * 0.78f).toInt(), (mg * 0.78f).toInt(), (mb * 0.78f).toInt()),
            roughness = rough,
            meanR = mr, meanG = mg, meanB = mb,
        )
    }

    private fun sampleBoxStats(bitmap: Bitmap, normBox: RectF): BoxStats {
        val x0 = (normBox.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y0 = (normBox.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val x1 = (normBox.right * bitmap.width).toInt().coerceIn(x0 + 1, bitmap.width)
        val y1 = (normBox.bottom * bitmap.height).toInt().coerceIn(y0 + 1, bitmap.height)
        val stepX = max(1, (x1 - x0) / 10)
        val stepY = max(1, (y1 - y0) / 10)
        var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val c = bitmap.getPixel(x, y)
                sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++
                x += stepX
            }
            y += stepY
        }
        if (cnt == 0) return BoxStats("#94A3B8", "#64748B", 0.65f, 148, 163, 184)
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        return BoxStats(
            dominantHex = SpatialCatalog.toColorHex(mr, mg, mb),
            secondaryHex = SpatialCatalog.toColorHex((mr * 0.78f).toInt(), (mg * 0.78f).toInt(), (mb * 0.78f).toInt()),
            roughness = 0.62f,
            meanR = mr, meanG = mg, meanB = mb,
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
