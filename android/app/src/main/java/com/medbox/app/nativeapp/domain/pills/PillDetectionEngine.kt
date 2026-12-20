package com.medbox.app.nativeapp.domain.pills

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Platform-independent RGBA pixel buffer (row-major, 4 bytes per pixel: R, G, B, A as unsigned bytes).
 */
class RgbaImage(
    val width: Int,
    val height: Int,
    val rgba: ByteArray
) {
    init {
        require(width >= 0 && height >= 0) { "Invalid dimensions: ${width}x${height}" }
        require(rgba.size >= width * height * 4) { "RGBA buffer too small" }
    }

    fun r(pixelIndex: Int): Int = rgba[pixelIndex * 4].toInt() and 0xFF
    fun g(pixelIndex: Int): Int = rgba[pixelIndex * 4 + 1].toInt() and 0xFF
    fun b(pixelIndex: Int): Int = rgba[pixelIndex * 4 + 2].toInt() and 0xFF
}

data class PillPoint(
    val id: Int,
    val x: Int,
    val y: Int,
    val isManual: Boolean = false,
    val confidence: Double? = null
)

data class PillRoi(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double
)

data class PillGridCorner(
    val x: Double,
    val y: Double
)

data class PillGridConfig(
    val rows: Int,
    val cols: Int,
    val corners: List<PillGridCorner>,
    val cells: List<Boolean>
)

data class PillAppearanceCluster(
    val label: String,
    val count: Int,
    val swatch: String,
    val pointIds: List<Int>
)

data class PillDetectOptions(
    val sensitivityOffset: Double = 0.0,
    val minSpacing: Double? = null,
    val roi: PillRoi? = null
)

data class PillDetectionResult(
    val points: List<PillPoint>,
    val elapsedMs: Long,
    val detectedThresh: Double,
    val pillRadius: Double,
    val componentCount: Int
)

/**
 * Pure Kotlin 1:1 parity port of `src/features/pillDetection.ts` (v3.0 + v4.0):
 * - Local block-median + 5x5 grid-median background color field (handles lighting gradients & cast tint)
 * - Perceptual CIE76 Lab + RGB color distance with cast-shadow and soft-glare pruning
 * - Capped Otsu threshold with foreground coverage self-calibration
 * - 3x3 pinhole closing, thin-ring specular preservation, Chamfer distance transform, saddle-checked peak splitting
 * - Low-contrast pill recovery pass
 * - 4.0 interactive sample region-growing, M x N perspective blister grid evaluation, and appearance clustering
 */
object PillDetectionEngine {

    private const val SQRT2 = 1.4142135623730951f
    private const val INF = 1_000_000f
    private const val SCORE_MAX = 255

    private val SRGB_LINEAR_LUT = FloatArray(256) { i ->
        val s = i / 255.0
        (if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)).toFloat()
    }

    private fun fLab(t: Double): Double =
        if (t > 0.008856) cbrt(t) else 7.787 * t + 16.0 / 116.0

    fun rgbToLab(r: Double, g: Double, b: Double): DoubleArray {
        val ri = SRGB_LINEAR_LUT[r.roundToInt().coerceIn(0, 255)].toDouble()
        val gi = SRGB_LINEAR_LUT[g.roundToInt().coerceIn(0, 255)].toDouble()
        val bi = SRGB_LINEAR_LUT[b.roundToInt().coerceIn(0, 255)].toDouble()

        val x = (ri * 0.4124 + gi * 0.3576 + bi * 0.1805) / 0.95047
        val y = ri * 0.2126 + gi * 0.7152 + bi * 0.0722
        val z = (ri * 0.0193 + gi * 0.1192 + bi * 0.9505) / 1.08883

        val fx = fLab(x)
        val fy = fLab(y)
        val fz = fLab(z)

        return doubleArrayOf(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    fun labDistance(a: DoubleArray, b: DoubleArray): Double {
        val dl = a[0] - b[0]
        val da = a[1] - b[1]
        val db = a[2] - b[2]
        return sqrt(dl * dl + da * da + db * db)
    }

    fun detectPills(
        image: RgbaImage,
        options: PillDetectOptions = PillDetectOptions()
    ): PillDetectionResult {
        val started = System.currentTimeMillis()
        val cropped = cropRegion(image, options.roi)
        val target = cropped.image
        val w = target.width
        val h = target.height
        val total = w * h
        if (w < 8 || h < 8 || total <= 0) {
            return PillDetectionResult(emptyList(), 0L, 0.0, 0.0, 0)
        }

        val field = estimateBackgroundField(target)
        val fg = analyzeForeground(target, field)
        val histogram = buildCappedOtsuHistogram(fg.score, fg.shadowDark, w, h, 85)
        var threshold = max(otsuThreshold(histogram, histogramTotal(histogram)) * 0.65, 24.0).coerceIn(24.0, 120.0)
        val userOffset = options.sensitivityOffset.coerceIn(-50.0, 50.0)
        threshold = (threshold - userOffset * 0.45).coerceIn(12.0, 150.0)

        var mask = buildMask(fg.score, w, h, threshold)
        repeat(2) {
            val coverage = countForeground(mask)
            if (coverage > 0.55) {
                threshold = (threshold * 1.35).coerceIn(14.0, 170.0)
                mask = buildMask(fg.score, w, h, threshold)
            } else if (coverage < 0.0012 && threshold > 26.0) {
                threshold = (threshold * 0.85).coerceIn(24.0, 170.0)
                mask = buildMask(fg.score, w, h, threshold)
            } else {
                return@repeat
            }
        }

        pruneShadowsEdgesAndGlare(mask, fg.score, fg.shadowDark, fg.edgeGrad, w, h)

        val extracted = extractPillPointsFromMask(mask, w, h, minSpacing = options.minSpacing)
        val recovered = recoverLowContrastPills(
            score = fg.score,
            shadowDark = fg.shadowDark,
            edgeGrad = fg.edgeGrad,
            width = w,
            height = h,
            threshold = threshold,
            pillRadius = extracted.pillRadius,
            detected = extracted.points,
            minSpacing = options.minSpacing
        )

        val merged = (extracted.points.map { it.x.toDouble() to it.y.toDouble() } + recovered)
            .sortedWith(compareBy<Pair<Double, Double>> { it.second }.thenBy { it.first })
            .mapIndexed { idx, (px, py) ->
                PillPoint(
                    id = idx + 1,
                    x = px.roundToInt() + cropped.offsetX,
                    y = py.roundToInt() + cropped.offsetY,
                    isManual = false
                )
            }

        return PillDetectionResult(
            points = merged,
            elapsedMs = System.currentTimeMillis() - started,
            detectedThresh = threshold,
            pillRadius = extracted.pillRadius,
            componentCount = extracted.componentCount
        )
    }

    fun detectPillsFromSample(
        image: RgbaImage,
        samplePoints: List<Pair<Double, Double>>,
        options: PillDetectOptions = PillDetectOptions(),
        colorToleranceOffset: Double? = null
    ): PillDetectionResult {
        val started = System.currentTimeMillis()
        if (samplePoints.isEmpty()) return detectPills(image, options)

        val cropped = cropRegion(image, options.roi)
        val target = cropped.image
        val w = target.width
        val h = target.height
        val total = w * h
        if (w < 8 || h < 8 || total <= 0) {
            return PillDetectionResult(emptyList(), 0L, 0.0, 0.0, 0)
        }

        val localSamples = samplePoints
            .map { (sx, sy) -> (sx - cropped.offsetX) to (sy - cropped.offsetY) }
            .filter { (sx, sy) -> sx >= 0.0 && sy >= 0.0 && sx < w && sy < h }
        if (localSamples.isEmpty()) return detectPills(image, options)

        val field = estimateBackgroundField(target)
        val offset = colorToleranceOffset ?: options.sensitivityOffset
        val models = localSamples.map { (sx, sy) -> buildSampleModel(target, field, sx, sy, offset) }

        val mask = ByteArray(total)
        for (i in 0 until total) {
            val r = target.r(i).toDouble()
            val g = target.g(i).toDouble()
            val b = target.b(i).toDouble()
            val lab = rgbToLab(r, g, b)
            for (model in models) {
                val dr = r - model.meanRgb[0]
                val dg = g - model.meanRgb[1]
                val db = b - model.meanRgb[2]
                val rgbDist = sqrt(dr * dr + dg * dg + db * db)
                if (rgbDist <= model.rgbTol || labDistance(lab, model.meanLab) <= model.labTol) {
                    mask[i] = 1
                    break
                }
            }
        }

        val medianRadius = medianOf(models.map { it.radius })
        val maxSampleArea = models.maxOf { it.area }
        val extracted = extractPillPointsFromMask(
            mask = mask,
            w = w,
            h = h,
            minSpacing = options.minSpacing,
            overrideRadius = medianRadius,
            maxComponentArea = max(maxSampleArea * 12.0, total * 0.28)
        )
        val points = if (cropped.offsetX != 0 || cropped.offsetY != 0) {
            extracted.points.map { it.copy(x = it.x + cropped.offsetX, y = it.y + cropped.offsetY) }
        } else {
            extracted.points
        }
        return PillDetectionResult(
            points = points,
            elapsedMs = System.currentTimeMillis() - started,
            detectedThresh = (models.firstOrNull()?.labTol ?: 0.0).roundToInt().toDouble(),
            pillRadius = extracted.pillRadius,
            componentCount = extracted.componentCount
        )
    }

    fun evaluateBlisterGrid(
        image: RgbaImage,
        rows: Int,
        cols: Int,
        corners: List<PillGridCorner>? = null,
        sensitivityOffset: Double = 0.0
    ): Pair<PillGridConfig, List<PillPoint>> {
        val safeRows = rows.coerceIn(1, 20)
        val safeCols = cols.coerceIn(1, 20)
        val w = image.width
        val h = image.height
        val quad = if (corners != null && corners.size == 4) {
            corners
        } else {
            listOf(
                PillGridCorner((w * 0.08).roundToInt().toDouble(), (h * 0.08).roundToInt().toDouble()),
                PillGridCorner((w * 0.92).roundToInt().toDouble(), (h * 0.08).roundToInt().toDouble()),
                PillGridCorner((w * 0.92).roundToInt().toDouble(), (h * 0.92).roundToInt().toDouble()),
                PillGridCorner((w * 0.08).roundToInt().toDouble(), (h * 0.92).roundToInt().toDouble())
            )
        }
        if (w < 8 || h < 8) {
            return PillGridConfig(safeRows, safeCols, quad, List(safeRows * safeCols) { false }) to emptyList()
        }

        fun sampleAtUv(u: Double, v: Double): Triple<Double, Double, Double> {
            val pt = interpolateQuad(quad, u, v)
            val px = pt.x.roundToInt().coerceIn(0, w - 1)
            val py = pt.y.roundToInt().coerceIn(0, h - 1)
            val idx = py * w + px
            return Triple(image.r(idx).toDouble(), image.g(idx).toDouble(), image.b(idx).toDouble())
        }

        val borderL = mutableListOf<Double>()
        val borderA = mutableListOf<Double>()
        val borderB = mutableListOf<Double>()
        for (rr in 0..safeRows) {
            val v = rr.toDouble() / safeRows
            var s = 1
            while (s < safeCols * 2) {
                val u = s.toDouble() / (safeCols * 2)
                val (sr, sg, sb) = sampleAtUv(u, v)
                val lab = rgbToLab(sr, sg, sb)
                borderL.add(lab[0])
                borderA.add(lab[1])
                borderB.add(lab[2])
                s += 2
            }
        }
        val foilLab = doubleArrayOf(medianOf(borderL), medianOf(borderA), medianOf(borderB))

        data class CellStat(val cx: Double, val cy: Double, val signal: Double, val foilDelta: Double)
        val stats = mutableListOf<CellStat>()
        for (r in 0 until safeRows) {
            for (c in 0 until safeCols) {
                val cu = (c + 0.5) / safeCols
                val cv = (r + 0.5) / safeRows
                val center = interpolateQuad(quad, cu, cv)
                var sumR = 0.0
                var sumG = 0.0
                var sumB = 0.0
                var count = 0
                for (dv in -2..2) {
                    for (du in -2..2) {
                        val u = cu + (du * 0.08) / safeCols
                        val v = cv + (dv * 0.08) / safeRows
                        val (sr, sg, sb) = sampleAtUv(u, v)
                        sumR += sr
                        sumG += sg
                        sumB += sb
                        count += 1
                    }
                }
                val meanLab = rgbToLab(sumR / count, sumG / count, sumB / count)
                val chroma = hypot(meanLab[1], meanLab[2])
                val foilDelta = labDistance(meanLab, foilLab)
                val isDarkNeutralHole = meanLab[0] < foilLab[0] - 8.0 && chroma < 10.0
                val signal = if (isDarkNeutralHole) {
                    meanLab[0] - 24.0
                } else {
                    meanLab[0] + chroma * 1.45 + max(0.0, foilDelta - 14.0) * 0.4
                }
                stats.add(CellStat(center.x, center.y, signal, foilDelta))
            }
        }

        val signals = stats.map { it.signal }
        val minSig = signals.minOrNull() ?: 0.0
        val maxSig = signals.maxOrNull() ?: 0.0
        val spread = maxSig - minSig
        val sensAdj = sensitivityOffset.coerceIn(-50.0, 50.0) * 0.25

        val cells: List<Boolean> = if (spread > 14.0) {
            var low = minSig
            var high = maxSig
            repeat(8) {
                val mid = (low + high) / 2.0
                var sumLow = 0.0
                var countLow = 0
                var sumHigh = 0.0
                var countHigh = 0
                for (s in signals) {
                    if (s < mid) {
                        sumLow += s
                        countLow += 1
                    } else {
                        sumHigh += s
                        countHigh += 1
                    }
                }
                if (countLow > 0) low = sumLow / countLow
                if (countHigh > 0) high = sumHigh / countHigh
            }
            val splitThresh = (low + high) / 2.0 - sensAdj
            stats.map { it.signal >= splitThresh }
        } else {
            val medianDelta = medianOf(stats.map { it.foilDelta })
            val allFilled = medianDelta > 7.0 - sensAdj * 0.2
            List(stats.size) { allFilled }
        }

        val points = mutableListOf<PillPoint>()
        var nextId = 1
        stats.forEachIndexed { idx, st ->
            if (cells[idx]) {
                points.add(PillPoint(id = nextId++, x = st.cx.roundToInt(), y = st.cy.roundToInt(), isManual = false))
            }
        }
        return PillGridConfig(safeRows, safeCols, quad, cells) to points
    }

    fun clusterPillAppearances(
        image: RgbaImage,
        points: List<PillPoint>
    ): List<PillAppearanceCluster> {
        if (points.size < 2 || image.width <= 0 || image.height <= 0) return emptyList()
        val w = image.width
        val h = image.height

        class ClusterAccum(
            var sumL: Double,
            var sumA: Double,
            var sumB: Double,
            var sumR: Double,
            var sumG: Double,
            var sumBlue: Double,
            val pointIds: MutableList<Int>,
            var meanLab: DoubleArray
        )

        val clusters = mutableListOf<ClusterAccum>()
        val mergeDeltaE = 22.0

        for (pt in points) {
            val cx = pt.x.coerceIn(0, w - 1)
            val cy = pt.y.coerceIn(0, h - 1)
            val rs = mutableListOf<Double>()
            val gs = mutableListOf<Double>()
            val bs = mutableListOf<Double>()
            for (dy in -2..2) {
                val y = (cy + dy).coerceIn(0, h - 1)
                for (dx in -2..2) {
                    val x = (cx + dx).coerceIn(0, w - 1)
                    val pIdx = y * w + x
                    rs.add(image.r(pIdx).toDouble())
                    gs.add(image.g(pIdx).toDouble())
                    bs.add(image.b(pIdx).toDouble())
                }
            }
            val mr = medianOf(rs)
            val mg = medianOf(gs)
            val mb = medianOf(bs)
            val lab = rgbToLab(mr, mg, mb)

            var best: ClusterAccum? = null
            var bestDist = Double.POSITIVE_INFINITY
            for (c in clusters) {
                val d = labDistance(lab, c.meanLab)
                if (d <= mergeDeltaE && d < bestDist) {
                    bestDist = d
                    best = c
                }
            }
            if (best != null) {
                best.pointIds.add(pt.id)
                best.sumL += lab[0]
                best.sumA += lab[1]
                best.sumB += lab[2]
                best.sumR += mr
                best.sumG += mg
                best.sumBlue += mb
                val n = best.pointIds.size
                best.meanLab = doubleArrayOf(best.sumL / n, best.sumA / n, best.sumB / n)
            } else {
                clusters.add(ClusterAccum(lab[0], lab[1], lab[2], mr, mg, mb, mutableListOf(pt.id), lab))
            }
        }
        if (clusters.size < 2) return emptyList()

        val sorted = clusters.sortedByDescending { it.pointIds.size }
        val labelCounts = mutableMapOf<String, Int>()
        return sorted.map { c ->
            val n = c.pointIds.size
            val baseLabel = labelForAppearanceCluster(c.meanLab)
            val seen = (labelCounts[baseLabel] ?: 0) + 1
            labelCounts[baseLabel] = seen
            val label = if (seen > 1) "$baseLabel$seen" else baseLabel
            PillAppearanceCluster(
                label = label,
                count = n,
                swatch = rgbToHex(c.sumR / n, c.sumG / n, c.sumBlue / n),
                pointIds = c.pointIds.toList()
            )
        }
    }

    // ─── Internal Helpers ────────────────────────────────────────────────────────

    private data class CroppedRegion(val image: RgbaImage, val offsetX: Int, val offsetY: Int)

    private data class BackgroundField(
        val cell: Int,
        val gw: Int,
        val gh: Int,
        val r: FloatArray,
        val g: FloatArray,
        val b: FloatArray
    )

    private data class ForegroundAnalysis(
        val score: FloatArray,
        val shadowDark: ByteArray,
        val edgeGrad: FloatArray
    )

    private data class Component(
        val id: Int,
        val area: Int,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int,
        val sumX: Double,
        val sumY: Double,
        var maxDist: Double = 0.0
    )

    private data class HoleInfo(var area: Int, var sumX: Double, var sumY: Double)
    private data class Peak(val x: Int, val y: Int, val d: Double)
    private data class ExtractedMaskResult(val points: List<PillPoint>, val pillRadius: Double, val componentCount: Int)
    private data class SampleColorModel(
        val meanRgb: DoubleArray,
        val meanLab: DoubleArray,
        val rgbTol: Double,
        val labTol: Double,
        val radius: Double,
        val area: Double
    )

    private fun cropRegion(image: RgbaImage, roi: PillRoi?): CroppedRegion {
        if (roi == null) return CroppedRegion(image, 0, 0)
        val x0 = floor(roi.x).toInt().coerceIn(0, image.width)
        val y0 = floor(roi.y).toInt().coerceIn(0, image.height)
        val x1 = ceil(roi.x + roi.width).toInt().coerceIn(x0, image.width)
        val y1 = ceil(roi.y + roi.height).toInt().coerceIn(y0, image.height)
        val cw = x1 - x0
        val ch = y1 - y0
        if (cw < 8 || ch < 8 || (x0 == 0 && y0 == 0 && cw == image.width && ch == image.height)) {
            return CroppedRegion(image, 0, 0)
        }
        val out = ByteArray(cw * ch * 4)
        for (y in 0 until ch) {
            val srcStart = ((y0 + y) * image.width + x0) * 4
            System.arraycopy(image.rgba, srcStart, out, y * cw * 4, cw * 4)
        }
        return CroppedRegion(RgbaImage(cw, ch, out), x0, y0)
    }

    private fun estimateBackgroundField(image: RgbaImage): BackgroundField {
        val w = image.width
        val h = image.height
        val cell = (min(w, h) / 10.0).roundToInt().coerceIn(12, 64)
        val gw = ceil(w.toDouble() / cell).toInt()
        val gh = ceil(h.toDouble() / cell).toInt()
        val count = gw * gh
        val fieldR = FloatArray(count)
        val fieldG = FloatArray(count)
        val fieldB = FloatArray(count)
        val valid = ByteArray(count)

        val step = if (cell >= 30) 3 else 2
        val maxSamples = (ceil(cell.toDouble() / step + 1.0).toInt()).let { it * it }
        val scratchR = FloatArray(maxSamples)
        val scratchG = FloatArray(maxSamples)
        val scratchB = FloatArray(maxSamples)

        for (gy in 0 until gh) {
            val y0 = gy * cell
            val y1 = min(h, y0 + cell)
            for (gx in 0 until gw) {
                val x0 = gx * cell
                val x1 = min(w, x0 + cell)
                var samples = 0
                var y = y0
                while (y < y1) {
                    val row = y * w
                    var x = x0
                    while (x < x1) {
                        if (samples >= maxSamples) break
                        val pIdx = row + x
                        scratchR[samples] = image.r(pIdx).toFloat()
                        scratchG[samples] = image.g(pIdx).toFloat()
                        scratchB[samples] = image.b(pIdx).toFloat()
                        samples += 1
                        x += step
                    }
                    y += step
                }
                val cellIndex = gy * gw + gx
                if (samples < 5) continue
                scratchR.sort(0, samples)
                scratchG.sort(0, samples)
                scratchB.sort(0, samples)
                val mid = samples shr 1
                fieldR[cellIndex] = scratchR[mid]
                fieldG[cellIndex] = scratchG[mid]
                fieldB[cellIndex] = scratchB[mid]
                valid[cellIndex] = 1
            }
        }

        val queue = IntArray(count)
        var head = 0
        var tail = 0
        for (i in 0 until count) {
            if (valid[i].toInt() != 0) queue[tail++] = i
        }
        if (tail == 0) {
            var r = 0.0
            var g = 0.0
            var b = 0.0
            var n = 0
            var i = 0
            val total = w * h
            while (i < total) {
                r += image.r(i)
                g += image.g(i)
                b += image.b(i)
                n += 1
                i += 4
            }
            val denom = max(1, n)
            fieldR.fill((r / denom).toFloat())
            fieldG.fill((g / denom).toFloat())
            fieldB.fill((b / denom).toFloat())
            valid.fill(1)
        } else {
            val neighbors = IntArray(4)
            while (head < tail) {
                val index = queue[head++]
                val gx = index % gw
                val gy = (index - gx) / gw
                neighbors[0] = if (gy > 0) index - gw else -1
                neighbors[1] = if (gy < gh - 1) index + gw else -1
                neighbors[2] = if (gx > 0) index - 1 else -1
                neighbors[3] = if (gx < gw - 1) index + 1 else -1
                for (nb in neighbors) {
                    if (nb < 0 || valid[nb].toInt() != 0) continue
                    fieldR[nb] = fieldR[index]
                    fieldG[nb] = fieldG[index]
                    fieldB[nb] = fieldB[index]
                    valid[nb] = 1
                    queue[tail++] = nb
                }
            }
        }

        val filteredR = FloatArray(count)
        val filteredG = FloatArray(count)
        val filteredB = FloatArray(count)
        val winR = FloatArray(25)
        val winG = FloatArray(25)
        val winB = FloatArray(25)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var n = 0
                for (dy in -2..2) {
                    val ny = (gy + dy).coerceIn(0, gh - 1)
                    for (dx in -2..2) {
                        val nx = (gx + dx).coerceIn(0, gw - 1)
                        val idx = ny * gw + nx
                        winR[n] = fieldR[idx]
                        winG[n] = fieldG[idx]
                        winB[n] = fieldB[idx]
                        n += 1
                    }
                }
                winR.sort(0, n)
                winG.sort(0, n)
                winB.sort(0, n)
                val mid = n shr 1
                val idx = gy * gw + gx
                filteredR[idx] = winR[mid]
                filteredG[idx] = winG[mid]
                filteredB[idx] = winB[mid]
            }
        }
        return BackgroundField(cell, gw, gh, filteredR, filteredG, filteredB)
    }

    private fun analyzeForeground(image: RgbaImage, field: BackgroundField): ForegroundAnalysis {
        val w = image.width
        val h = image.height
        val total = w * h
        val score = FloatArray(total)
        val shadowDark = ByteArray(total)
        val edgeGrad = FloatArray(total)
        val cell = field.cell.toDouble()
        val gw = field.gw
        val gh = field.gh

        for (y in 0 until h) {
            val gy = y / cell - 0.5
            val y0Floor = floor(gy).toInt()
            val ty = gy - y0Floor
            val y0 = y0Floor.coerceIn(0, gh - 1)
            val y1 = min(gh - 1, y0 + 1)
            val row = y * w
            for (x in 0 until w) {
                val gx = x / cell - 0.5
                val x0Floor = floor(gx).toInt()
                val tx = gx - x0Floor
                val x0 = x0Floor.coerceIn(0, gw - 1)
                val x1 = min(gw - 1, x0 + 1)
                val i00 = y0 * gw + x0
                val i10 = y0 * gw + x1
                val i01 = y1 * gw + x0
                val i11 = y1 * gw + x1
                val w00 = (1.0 - tx) * (1.0 - ty)
                val w10 = tx * (1.0 - ty)
                val w01 = (1.0 - tx) * ty
                val w11 = tx * ty
                val bgR = field.r[i00] * w00 + field.r[i10] * w10 + field.r[i01] * w01 + field.r[i11] * w11
                val bgG = field.g[i00] * w00 + field.g[i10] * w10 + field.g[i01] * w01 + field.g[i11] * w11
                val bgB = field.b[i00] * w00 + field.b[i10] * w10 + field.b[i01] * w01 + field.b[i11] * w11
                val pIdx = row + x
                val pr = image.r(pIdx).toDouble()
                val pg = image.g(pIdx).toDouble()
                val pb = image.b(pIdx).toDouble()
                val dr = pr - bgR
                val dg = pg - bgG
                val db = pb - bgB
                val rgbScore = sqrt(0.3 * dr * dr + 0.59 * dg * dg + 0.11 * db * db)
                val pixLab = rgbToLab(pr, pg, pb)
                val bgLab = rgbToLab(bgR, bgG, bgB)
                val dl = pixLab[0] - bgLab[0]
                val chromaDiff = hypot(pixLab[1] - bgLab[1], pixLab[2] - bgLab[2])
                val labScore = sqrt(dl * dl + chromaDiff * chromaDiff) * 2.45
                score[pIdx] = max(rgbScore, labScore).toFloat()
                if (dl < -7.0 && chromaDiff < 7.5 && chromaDiff <= (-dl) * 0.28) {
                    shadowDark[pIdx] = 1
                }
            }
        }

        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                val xl = row + x - 2
                val xr = row + x + 2
                val yu = (y - 2) * w + x
                val yd = (y + 2) * w + x
                val gx = abs(image.r(xr) - image.r(xl)) + abs(image.g(xr) - image.g(xl)) + abs(image.b(xr) - image.b(xl))
                val gy = abs(image.r(yd) - image.r(yu)) + abs(image.g(yd) - image.g(yu)) + abs(image.b(yd) - image.b(yu))
                edgeGrad[row + x] = (gx + gy) / 6f
            }
        }

        return ForegroundAnalysis(score, shadowDark, edgeGrad)
    }

    private fun buildCappedOtsuHistogram(
        score: FloatArray,
        shadowDark: ByteArray,
        w: Int,
        h: Int,
        cap: Int
    ): IntArray {
        val histogram = IntArray(SCORE_MAX + 1)
        val maxBin = min(SCORE_MAX, cap)
        val margin = min(4, floor(min(w, h) * 0.04).toInt())
        var kept = 0
        for (y in margin until h - margin) {
            val row = y * w
            for (x in margin until w - margin) {
                val idx = row + x
                if (shadowDark[idx].toInt() != 0) continue
                val value = score[idx]
                val bin = if (value >= maxBin) maxBin else value.toInt().coerceIn(0, maxBin)
                histogram[bin] += 1
                kept += 1
            }
        }
        if (kept < score.size * 0.1) {
            histogram.fill(0)
            for (i in score.indices) {
                val value = score[i]
                val bin = if (value >= maxBin) maxBin else value.toInt().coerceIn(0, maxBin)
                histogram[bin] += 1
            }
        }
        return histogram
    }

    private fun histogramTotal(histogram: IntArray): Int {
        var sum = 0
        for (v in histogram) sum += v
        return max(1, sum)
    }

    private fun otsuThreshold(histogram: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in 0..SCORE_MAX) sum += i.toDouble() * histogram[i]
        var sumBg = 0.0
        var weightBg = 0L
        var best = 0.0
        var threshold = 0
        for (t in 0..SCORE_MAX) {
            weightBg += histogram[t]
            if (weightBg == 0L) continue
            val weightFg = total - weightBg
            if (weightFg <= 0L) break
            sumBg += t.toDouble() * histogram[t]
            val meanBg = sumBg / weightBg
            val meanFg = (sum - sumBg) / weightFg
            val diff = meanBg - meanFg
            val between = weightBg.toDouble() * weightFg.toDouble() * diff * diff
            if (between > best) {
                best = between
                threshold = t
            }
        }
        return threshold
    }

    private fun buildMask(score: FloatArray, w: Int, h: Int, threshold: Double): ByteArray {
        val mask = ByteArray(w * h)
        val t = threshold.toFloat()
        for (i in score.indices) {
            if (score[i] > t) mask[i] = 1
        }
        return mask
    }

    private fun countForeground(mask: ByteArray): Double {
        var count = 0
        for (v in mask) if (v.toInt() != 0) count += 1
        return count.toDouble() / max(1, mask.size)
    }

    private fun pruneShadowsEdgesAndGlare(
        mask: ByteArray,
        score: FloatArray,
        shadowDark: ByteArray,
        edgeGrad: FloatArray,
        w: Int,
        h: Int
    ) {
        val (labels, components) = labelComponents(mask, w, h)
        if (components.isEmpty()) return

        data class CompStat(
            val comp: Component,
            val shadowCount: Int,
            val nonShadowCount: Int,
            val isEdgeArtifact: Boolean,
            val bw: Int,
            val bh: Int,
            val meanGrad: Double,
            val peakScore: Double
        )

        val anchors = mutableListOf<Pair<Double, Double>>()
        val stats = components.map { comp ->
            var shadowCount = 0
            var nonShadowCount = 0
            var borderCount = 0
            var gradSum = 0.0
            var boundaryCount = 0
            var peakScore = 0.0

            for (y in comp.minY..comp.maxY) {
                val row = y * w
                for (x in comp.minX..comp.maxX) {
                    val idx = row + x
                    if (labels[idx] != comp.id) continue
                    val sc = score[idx].toDouble()
                    if (sc > peakScore) peakScore = sc
                    if (shadowDark[idx].toInt() != 0) shadowCount += 1 else nonShadowCount += 1
                    if (x <= 1 || y <= 1 || x >= w - 2 || y >= h - 2) borderCount += 1
                    val onBoundary = x == 0 || x == w - 1 || y == 0 || y == h - 1 ||
                        mask[idx - 1].toInt() == 0 || mask[idx + 1].toInt() == 0 ||
                        mask[idx - w].toInt() == 0 || mask[idx + w].toInt() == 0
                    if (onBoundary) {
                        gradSum += edgeGrad[idx].toDouble()
                        boundaryCount += 1
                    }
                }
            }

            val bw = comp.maxX - comp.minX + 1
            val bh = comp.maxY - comp.minY + 1
            val touchesTop = comp.minY <= 1
            val touchesBottom = comp.maxY >= h - 2
            val touchesLeft = comp.minX <= 1
            val touchesRight = comp.maxX >= w - 2
            val touchesCorner = (touchesTop || touchesBottom) && (touchesLeft || touchesRight)
            val elongatedEdgeStrip = ((touchesTop || touchesBottom) && bw >= bh * 2.6) ||
                ((touchesLeft || touchesRight) && bh >= bw * 2.6)
            val thinBezel = borderCount >= comp.area * 0.3 && (bw >= 24 || bh >= 24)
            val isEdgeArtifact = touchesCorner || elongatedEdgeStrip || thinBezel
            val meanGrad = if (boundaryCount > 0) gradSum / boundaryCount else 0.0
            if (!isEdgeArtifact && nonShadowCount >= 6) {
                anchors.add((comp.sumX / comp.area) to (comp.sumY / comp.area))
            }
            CompStat(comp, shadowCount, nonShadowCount, isEdgeArtifact, bw, bh, meanGrad, peakScore)
        }

        val nearAnchorDist = max(24.0, min(w, h) * 0.16)
        val rejectIds = HashSet<Int>()
        val stripShadowIds = HashSet<Int>()

        for (s in stats) {
            if (s.isEdgeArtifact) {
                rejectIds.add(s.comp.id)
                continue
            }
            val shadowRatio = s.shadowCount.toDouble() / max(1, s.comp.area)
            if (shadowRatio >= 0.72) {
                val cx = s.comp.sumX / s.comp.area
                val cy = s.comp.sumY / s.comp.area
                val aspectRatio = max(s.bw, s.bh).toDouble() / max(1, min(s.bw, s.bh))
                val nearRealPill = anchors.any { (ax, ay) -> hypot(ax - cx, ay - cy) <= nearAnchorDist }
                if (nearRealPill || aspectRatio >= 2.2 || s.meanGrad < 4.5) {
                    rejectIds.add(s.comp.id)
                    continue
                }
            }
            if (s.meanGrad < 7.2 && s.peakScore < 68.0) {
                rejectIds.add(s.comp.id)
                continue
            }
            if (s.nonShadowCount >= 6 && s.shadowCount >= 4) {
                stripShadowIds.add(s.comp.id)
            }
        }

        if (rejectIds.isEmpty() && stripShadowIds.isEmpty()) return
        for (i in mask.indices) {
            val id = labels[i]
            if (id == 0) continue
            if (id in rejectIds) {
                mask[i] = 0
            } else if (id in stripShadowIds && shadowDark[i].toInt() != 0) {
                mask[i] = 0
            }
        }
    }

    private fun extractPillPointsFromMask(
        mask: ByteArray,
        w: Int,
        h: Int,
        minSpacing: Double? = null,
        overrideRadius: Double? = null,
        maxComponentArea: Double? = null
    ): ExtractedMaskResult {
        closePinholes(mask, w, h)
        val (labels, components) = labelComponents(mask, w, h)
        if (components.isEmpty()) return ExtractedMaskResult(emptyList(), 0.0, 0)

        val dist = chamferDistance(mask, w, h)
        for (comp in components) {
            var maxDist = 0f
            for (y in comp.minY..comp.maxY) {
                val row = y * w
                for (x in comp.minX..comp.maxX) {
                    val idx = row + x
                    if (labels[idx] != comp.id) continue
                    val d = dist[idx]
                    if (d > maxDist) maxDist = d
                }
            }
            comp.maxDist = min(maxDist, INF).toDouble()
        }

        val holes = analyzeEnclosedHoles(mask, labels, w, h)
        val pillRadius = if (overrideRadius != null && overrideRadius > 0.0) {
            overrideRadius
        } else {
            estimatePillRadius(components, w, h)
        }
        val minArea = max(7.0, PI * pillRadius * pillRadius * 0.18)
        val minPeakDist = max(1.3, pillRadius * 0.35)
        val maxPeakSpacing = max(2.6, pillRadius * 2.3)
        val minCenterSpacing = if (minSpacing != null && minSpacing > 0.0) {
            max(2.0, minSpacing)
        } else {
            max(3.0, pillRadius * 1.28)
        }
        val minCatchmentArea = max(4.0, PI * pillRadius * pillRadius * 0.2)

        val rawPoints = mutableListOf<Pair<Double, Double>>()

        for (comp in components) {
            if (comp.area < minArea) continue
            if (maxComponentArea != null && comp.area > maxComponentArea) continue
            if (comp.maxDist < max(1.25, pillRadius * 0.42)) continue

            val hole = holes[comp.id]
            if (hole != null && hole.area > 0 && hole.area <= (comp.area + hole.area) * 0.72 && isThinRing(dist, labels, comp, w)) {
                val totalArea = comp.area + hole.area
                rawPoints.add(((comp.sumX + hole.sumX) / totalArea) to ((comp.sumY + hole.sumY) / totalArea))
                continue
            }

            val peaks = findComponentPeaks(
                labels = labels,
                dist = dist,
                w = w,
                component = comp,
                mergeRadius = max(2.0, pillRadius * 1.05),
                maxSpacing = maxPeakSpacing,
                minPeakDist = minPeakDist
            )
            if (peaks.isEmpty()) {
                rawPoints.add((comp.sumX / comp.area) to (comp.sumY / comp.area))
                continue
            }

            class Cluster {
                var area = 0
                var sumX = 0.0
                var sumY = 0.0
            }
            val clusters = Array(peaks.size) { Cluster() }
            for (y in comp.minY..comp.maxY) {
                val row = y * w
                for (x in comp.minX..comp.maxX) {
                    val idx = row + x
                    if (labels[idx] != comp.id) continue
                    var best = 0
                    var bestD2 = Double.POSITIVE_INFINITY
                    for (k in peaks.indices) {
                        val dx = (peaks[k].x - x).toDouble()
                        val dy = (peaks[k].y - y).toDouble()
                        val d2 = dx * dx + dy * dy
                        if (d2 < bestD2) {
                            bestD2 = d2
                            best = k
                        }
                    }
                    clusters[best].area += 1
                    clusters[best].sumX += x
                    clusters[best].sumY += y
                }
            }

            var accepted = clusters.filter { it.area >= minCatchmentArea }
            if (accepted.isEmpty()) {
                rawPoints.add((comp.sumX / comp.area) to (comp.sumY / comp.area))
                continue
            }
            val hardCap = max(1, ceil(comp.area / (PI * pillRadius * pillRadius * 0.45)).toInt())
            if (accepted.size > hardCap) {
                accepted = accepted.sortedByDescending { it.area }.take(hardCap)
            }
            for (cl in accepted) {
                rawPoints.add((cl.sumX / cl.area) to (cl.sumY / cl.area))
            }
        }

        rawPoints.sortWith(compareBy<Pair<Double, Double>> { it.second }.thenBy { it.first })
        val merged = mutableListOf<Pair<Double, Double>>()
        for (pt in rawPoints) {
            val duplicate = merged.any { kept -> hypot(kept.first - pt.first, kept.second - pt.second) < minCenterSpacing }
            if (!duplicate) merged.add(pt)
        }
        val points = merged.mapIndexed { idx, (px, py) ->
            PillPoint(id = idx + 1, x = px.roundToInt(), y = py.roundToInt(), isManual = false)
        }
        return ExtractedMaskResult(points, pillRadius, components.size)
    }

    private fun recoverLowContrastPills(
        score: FloatArray,
        shadowDark: ByteArray,
        edgeGrad: FloatArray,
        width: Int,
        height: Int,
        threshold: Double,
        pillRadius: Double,
        detected: List<PillPoint>,
        minSpacing: Double?
    ): List<Pair<Double, Double>> {
        if (detected.isEmpty() || threshold <= 14.0) return emptyList()
        val mask = buildMask(score, width, height, max(12.0, threshold * 0.58))
        val (labels, components) = labelComponents(mask, width, height)
        val pillArea = PI * pillRadius * pillRadius
        val spacing = if (minSpacing != null && minSpacing > 0.0) max(2.0, minSpacing) else max(3.0, pillRadius * 1.28)
        val recovered = mutableListOf<Pair<Double, Double>>()

        for (comp in components) {
            if (comp.area < max(12.0, pillArea * 0.2) || comp.area > pillArea * 1.7) continue
            if (comp.minX <= 1 || comp.minY <= 1 || comp.maxX >= width - 2 || comp.maxY >= height - 2) continue
            val bw = comp.maxX - comp.minX + 1
            val bh = comp.maxY - comp.minY + 1
            if (max(bw, bh) > min(bw, bh) * 1.75) continue
            if (comp.area < bw * bh * 0.55) continue
            if (detected.any { it.x in comp.minX..comp.maxX && it.y in comp.minY..comp.maxY }) continue

            var shadowCount = 0
            var boundaryGrad = 0.0
            var boundaryLen = 0
            for (y in comp.minY..comp.maxY) {
                for (x in comp.minX..comp.maxX) {
                    val idx = y * width + x
                    if (labels[idx] != comp.id) continue
                    if (shadowDark[idx].toInt() != 0) shadowCount += 1
                    if (mask[idx - 1].toInt() == 0 || mask[idx + 1].toInt() == 0 ||
                        mask[idx - width].toInt() == 0 || mask[idx + width].toInt() == 0
                    ) {
                        boundaryGrad += edgeGrad[idx].toDouble()
                        boundaryLen += 1
                    }
                }
            }
            if (shadowCount > comp.area * 0.25 || boundaryGrad < 7.2 * boundaryLen) continue

            val cx = comp.sumX / comp.area
            val cy = comp.sumY / comp.area
            val nearExisting = detected.any { hypot(it.x - cx, it.y - cy) < spacing } ||
                recovered.any { hypot(it.first - cx, it.second - cy) < spacing }
            if (!nearExisting) recovered.add(cx to cy)
        }
        return recovered
    }

    private fun closePinholes(mask: ByteArray, w: Int, h: Int) {
        val dilated = ByteArray(mask.size)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (mask[idx].toInt() != 0) {
                    dilated[idx] = 1
                    continue
                }
                var hit = false
                for (dy in -1..1) {
                    if (hit) break
                    val ny = y + dy
                    if (ny !in 0 until h) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        if (mask[ny * w + nx].toInt() != 0) {
                            hit = true
                            break
                        }
                    }
                }
                if (hit) dilated[idx] = 1
            }
        }
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (dilated[idx].toInt() == 0) continue
                var keep = true
                for (dy in -1..1) {
                    if (!keep) break
                    val ny = y + dy
                    if (ny !in 0 until h) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        if (dilated[ny * w + nx].toInt() == 0) {
                            keep = false
                            break
                        }
                    }
                }
                if (keep) mask[idx] = 1
            }
        }
    }

    private fun analyzeEnclosedHoles(mask: ByteArray, labels: IntArray, w: Int, h: Int): Map<Int, HoleInfo> {
        val visited = ByteArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0
        fun push(index: Int) {
            if (visited[index].toInt() != 0 || mask[index].toInt() != 0) return
            visited[index] = 1
            queue[tail++] = index
        }
        for (x in 0 until w) {
            push(x)
            push((h - 1) * w + x)
        }
        for (y in 0 until h) {
            push(y * w)
            push(y * w + w - 1)
        }
        while (head < tail) {
            val idx = queue[head++]
            val x = idx % w
            if (x > 0) push(idx - 1)
            if (x < w - 1) push(idx + 1)
            if (idx >= w) push(idx - w)
            if (idx + w < w * h) push(idx + w)
        }

        val holes = HashMap<Int, HoleInfo>()
        val tally = HashMap<Int, Int>()
        val neighbors = IntArray(4)
        for (start in mask.indices) {
            if (mask[start].toInt() != 0 || visited[start].toInt() != 0) continue
            head = 0
            tail = 0
            queue[tail++] = start
            visited[start] = 1
            tally.clear()
            var area = 0
            var sumX = 0.0
            var sumY = 0.0
            while (head < tail) {
                val idx = queue[head++]
                val x = idx % w
                val y = (idx - x) / w
                area += 1
                sumX += x
                sumY += y
                neighbors[0] = if (x > 0) idx - 1 else -1
                neighbors[1] = if (x < w - 1) idx + 1 else -1
                neighbors[2] = if (y > 0) idx - w else -1
                neighbors[3] = if (y < h - 1) idx + w else -1
                for (nb in neighbors) {
                    if (nb < 0) continue
                    if (mask[nb].toInt() != 0) {
                        val lbl = labels[nb]
                        if (lbl > 0) tally[lbl] = (tally[lbl] ?: 0) + 1
                        continue
                    }
                    if (visited[nb].toInt() != 0) continue
                    visited[nb] = 1
                    queue[tail++] = nb
                }
            }
            var owner = 0
            var ownerCount = 0
            for ((lbl, cnt) in tally) {
                if (cnt > ownerCount) {
                    owner = lbl
                    ownerCount = cnt
                }
            }
            if (owner == 0) continue
            val existing = holes[owner]
            if (existing != null) {
                existing.area += area
                existing.sumX += sumX
                existing.sumY += sumY
            } else {
                holes[owner] = HoleInfo(area, sumX, sumY)
            }
        }
        return holes
    }

    private fun isThinRing(dist: FloatArray, labels: IntArray, comp: Component, w: Int): Boolean {
        val values = mutableListOf<Float>()
        for (y in comp.minY..comp.maxY) {
            val row = y * w
            for (x in comp.minX..comp.maxX) {
                val idx = row + x
                if (labels[idx] == comp.id) values.add(dist[idx])
            }
        }
        if (values.size < 24) return false
        values.sort()
        val p50 = values[values.size shr 1]
        val p90 = values[min(values.size - 1, floor(values.size * 0.9).toInt())]
        return p90 > 0.8f && p90 / max(0.6f, p50) < 1.9f
    }

    private fun labelComponents(mask: ByteArray, w: Int, h: Int): Pair<IntArray, List<Component>> {
        val labels = IntArray(w * h)
        val stack = IntArray(w * h)
        val components = mutableListOf<Component>()
        for (start in mask.indices) {
            if (mask[start].toInt() == 0 || labels[start] != 0) continue
            val id = components.size + 1
            var top = 0
            stack[top++] = start
            labels[start] = id
            var area = 0
            var minX = w
            var minY = h
            var maxX = 0
            var maxY = 0
            var sumX = 0.0
            var sumY = 0.0
            while (top > 0) {
                val idx = stack[--top]
                val x = idx % w
                val y = (idx - x) / w
                area += 1
                sumX += x
                sumY += y
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                val left = x > 0
                val right = x < w - 1
                val up = y > 0
                val down = y < h - 1
                for (dy in -1..1) {
                    if ((dy < 0 && !up) || (dy > 0 && !down)) continue
                    val row = idx + dy * w
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        if ((dx < 0 && !left) || (dx > 0 && !right)) continue
                        val nb = row + dx
                        if (labels[nb] != 0 || mask[nb].toInt() == 0) continue
                        labels[nb] = id
                        stack[top++] = nb
                    }
                }
            }
            components.add(Component(id, area, minX, minY, maxX, maxY, sumX, sumY))
        }
        return labels to components
    }

    private fun chamferDistance(mask: ByteArray, w: Int, h: Int): FloatArray {
        val dist = FloatArray(w * h) { i -> if (mask[i].toInt() != 0) INF else 0f }
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (mask[idx].toInt() == 0) continue
                var d = dist[idx]
                if (x > 0) d = min(d, dist[idx - 1] + 1f)
                if (y > 0) {
                    d = min(d, dist[idx - w] + 1f)
                    if (x > 0) d = min(d, dist[idx - w - 1] + SQRT2)
                    if (x < w - 1) d = min(d, dist[idx - w + 1] + SQRT2)
                }
                dist[idx] = d
            }
        }
        for (y in h - 1 downTo 0) {
            val row = y * w
            for (x in w - 1 downTo 0) {
                val idx = row + x
                if (mask[idx].toInt() == 0) continue
                var d = dist[idx]
                if (x < w - 1) d = min(d, dist[idx + 1] + 1f)
                if (y < h - 1) {
                    d = min(d, dist[idx + w] + 1f)
                    if (x < w - 1) d = min(d, dist[idx + w + 1] + SQRT2)
                    if (x > 0) d = min(d, dist[idx + w - 1] + SQRT2)
                }
                dist[idx] = d
            }
        }
        for (i in dist.indices) if (dist[i] > INF) dist[i] = INF
        return dist
    }

    private fun estimatePillRadius(components: List<Component>, w: Int, h: Int): Double {
        val singles = mutableListOf<Pair<Int, Double>>()
        val thicknesses = mutableListOf<Double>()
        var maxSingleArea = 0
        for (comp in components) {
            if (comp.area < 10 || comp.maxDist < 1.8) continue
            val radiusFromArea = sqrt(comp.area / PI)
            val compactness = comp.area / (PI * comp.maxDist * comp.maxDist)
            if (compactness in 0.5..1.7 && radiusFromArea <= min(w, h) / 7.0) {
                singles.add(comp.area to radiusFromArea)
                if (comp.area > maxSingleArea) maxSingleArea = comp.area
            }
            thicknesses.add(comp.maxDist)
        }
        val substantial = singles
            .filter { it.first >= max(20.0, maxSingleArea * 0.42) }
            .map { it.second }
        val minDim = min(w, h).toDouble()
        val upper = minDim / 6.0
        if (substantial.size >= 2) return medianOf(substantial).coerceIn(2.5, upper)
        if (substantial.size == 1) {
            return medianOf(listOf(substantial[0], percentile(thicknesses, 0.9))).coerceIn(2.5, upper)
        }
        if (thicknesses.isNotEmpty()) {
            val guess = percentile(thicknesses, 0.9)
            if (guess >= minDim * 0.015) return guess.coerceIn(2.5, upper)
        }
        return (minDim * 0.025).coerceIn(2.5, upper)
    }

    private fun findComponentPeaks(
        labels: IntArray,
        dist: FloatArray,
        w: Int,
        component: Component,
        mergeRadius: Double,
        maxSpacing: Double,
        minPeakDist: Double
    ): List<Peak> {
        val candidates = mutableListOf<Peak>()
        val height = labels.size / w
        for (y in component.minY..component.maxY) {
            val row = y * w
            for (x in component.minX..component.maxX) {
                val idx = row + x
                if (labels[idx] != component.id) continue
                val d = dist[idx].toDouble()
                if (d < minPeakDist) continue
                var isPeak = true
                for (dy in -1..1) {
                    if (!isPeak) break
                    val ny = y + dy
                    if (ny !in 0 until height) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        if (dist[ny * w + nx].toDouble() > d + 0.01) {
                            isPeak = false
                            break
                        }
                    }
                }
                if (isPeak) candidates.add(Peak(x, y, d))
            }
        }
        candidates.sortByDescending { it.d }
        val kept = mutableListOf<Peak>()
        for (candidate in candidates) {
            var duplicate = false
            for (peak in kept) {
                val sep = hypot((peak.x - candidate.x).toDouble(), (peak.y - candidate.y).toDouble())
                if (sep < mergeRadius) {
                    duplicate = true
                    break
                }
                if (sep <= maxSpacing) {
                    val saddle = lineSaddle(dist, w, candidate, peak)
                    if (saddle >= 0.82 * min(peak.d, candidate.d)) {
                        duplicate = true
                        break
                    }
                }
            }
            if (!duplicate) kept.add(candidate)
        }
        return kept
    }

    private fun lineSaddle(dist: FloatArray, w: Int, a: Peak, b: Peak): Double {
        val dx = (b.x - a.x).toDouble()
        val dy = (b.y - a.y).toDouble()
        val steps = max(1, ceil(hypot(dx, dy)).toInt())
        var saddle = Double.POSITIVE_INFINITY
        for (step in 1 until steps) {
            val t = step.toDouble() / steps
            val x = (a.x + dx * t).roundToInt()
            val y = (a.y + dy * t).roundToInt()
            val value = dist[y * w + x].toDouble()
            if (value < saddle) saddle = value
        }
        return if (saddle.isInfinite()) 0.0 else saddle
    }

    private fun samplePatchMeanRgb(image: RgbaImage, cx: Int, cy: Int, halfSize: Int = 1): DoubleArray {
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var count = 0
        val x0 = (cx - halfSize).coerceIn(0, image.width - 1)
        val x1 = (cx + halfSize).coerceIn(0, image.width - 1)
        val y0 = (cy - halfSize).coerceIn(0, image.height - 1)
        val y1 = (cy + halfSize).coerceIn(0, image.height - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val pIdx = y * image.width + x
                sumR += image.r(pIdx)
                sumG += image.g(pIdx)
                sumB += image.b(pIdx)
                count += 1
            }
        }
        return if (count == 0) doubleArrayOf(0.0, 0.0, 0.0) else doubleArrayOf(sumR / count, sumG / count, sumB / count)
    }

    private fun buildSampleModel(
        image: RgbaImage,
        field: BackgroundField,
        sx: Double,
        sy: Double,
        colorOffset: Double
    ): SampleColorModel {
        val w = image.width
        val h = image.height
        val seedX = sx.roundToInt().coerceIn(0, w - 1)
        val seedY = sy.roundToInt().coerceIn(0, h - 1)
        val seedRgb = samplePatchMeanRgb(image, seedX, seedY, 1)
        val seedLab = rgbToLab(seedRgb[0], seedRgb[1], seedRgb[2])

        val gx = (seedX.toDouble() / field.cell - 0.5).coerceIn(0.0, (field.gw - 1).toDouble())
        val gy = (seedY.toDouble() / field.cell - 0.5).coerceIn(0.0, (field.gh - 1).toDouble())
        val bgIdx = gy.roundToInt() * field.gw + gx.roundToInt()
        val bgRgb = doubleArrayOf(field.r[bgIdx].toDouble(), field.g[bgIdx].toDouble(), field.b[bgIdx].toDouble())
        val bgLab = rgbToLab(bgRgb[0], bgRgb[1], bgRgb[2])
        val bgDeltaRgb = sqrt(
            (seedRgb[0] - bgRgb[0]).pow(2) + (seedRgb[1] - bgRgb[1]).pow(2) + (seedRgb[2] - bgRgb[2]).pow(2)
        )
        val bgDeltaLab = labDistance(seedLab, bgLab)

        val growRgbCap = if (bgDeltaRgb > 14.0) min(26.0, bgDeltaRgb * 0.45) else 18.0
        val growLabCap = if (bgDeltaLab > 7.0) min(13.0, bgDeltaLab * 0.55) else 9.0

        val maxRadius = max(24, (min(w, h) * 0.18).roundToInt())
        val maxPixels = min(8000, (w * h * 0.12).roundToInt())
        val visited = ByteArray(w * h)
        val queueX = IntArray(maxPixels)
        val queueY = IntArray(maxPixels)
        val grown = mutableListOf<Int>()

        var head = 0
        var tail = 0
        visited[seedY * w + seedX] = 1
        queueX[tail] = seedX
        queueY[tail] = seedY
        tail += 1

        val dxArr = intArrayOf(1, -1, 0, 0)
        val dyArr = intArrayOf(0, 0, 1, -1)
        while (head < tail && grown.size < maxPixels) {
            val cx = queueX[head]
            val cy = queueY[head]
            head += 1
            grown.add(cy * w + cx)
            for (k in 0..3) {
                val nx = cx + dxArr[k]
                val ny = cy + dyArr[k]
                if (nx !in 0 until w || ny !in 0 until h) continue
                if (hypot((nx - seedX).toDouble(), (ny - seedY).toDouble()) > maxRadius) continue
                val nIdx = ny * w + nx
                if (visited[nIdx].toInt() != 0) continue
                val r = image.r(nIdx).toDouble()
                val g = image.g(nIdx).toDouble()
                val b = image.b(nIdx).toDouble()
                val rgbDist = sqrt((r - seedRgb[0]).pow(2) + (g - seedRgb[1]).pow(2) + (b - seedRgb[2]).pow(2))
                if (rgbDist > growRgbCap && labDistance(rgbToLab(r, g, b), seedLab) > growLabCap) continue
                visited[nIdx] = 1
                if (tail < maxPixels) {
                    queueX[tail] = nx
                    queueY[tail] = ny
                    tail += 1
                }
            }
        }

        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        val count = max(1, grown.size)
        for (pIdx in grown) {
            sumR += image.r(pIdx)
            sumG += image.g(pIdx)
            sumB += image.b(pIdx)
        }
        val meanRgb = doubleArrayOf(sumR / count, sumG / count, sumB / count)
        val meanLab = rgbToLab(meanRgb[0], meanRgb[1], meanRgb[2])

        val rgbSpreads = mutableListOf<Double>()
        val labSpreads = mutableListOf<Double>()
        for (pIdx in grown) {
            val r = image.r(pIdx).toDouble()
            val g = image.g(pIdx).toDouble()
            val b = image.b(pIdx).toDouble()
            rgbSpreads.add(sqrt((r - meanRgb[0]).pow(2) + (g - meanRgb[1]).pow(2) + (b - meanRgb[2]).pow(2)))
            labSpreads.add(labDistance(rgbToLab(r, g, b), meanLab))
        }
        val p90Rgb = if (rgbSpreads.isNotEmpty()) percentile(rgbSpreads, 0.9) else 12.0
        val p90Lab = if (labSpreads.isNotEmpty()) percentile(labSpreads, 0.9) else 6.0
        val adj = colorOffset.coerceIn(-40.0, 40.0) * 0.35

        var rgbTol = max(18.0, p90Rgb * 2.1 + adj).coerceIn(14.0, 52.0)
        var labTol = max(8.0, p90Lab * 2.1 + adj * 0.45).coerceIn(6.0, 26.0)
        if (bgDeltaRgb > 16.0) rgbTol = min(rgbTol, bgDeltaRgb * 0.62)
        if (bgDeltaLab > 6.5) labTol = min(labTol, bgDeltaLab * 0.65)

        val area = if (grown.size > 16 && grown.size < maxPixels * 0.85) grown.size.toDouble() else PI * 100.0
        val radius = sqrt(area / PI).coerceIn(4.0, min(w, h) * 0.16)
        return SampleColorModel(meanRgb, meanLab, rgbTol, labTol, radius, area)
    }

    private fun interpolateQuad(quad: List<PillGridCorner>, u: Double, v: Double): PillGridCorner {
        val tl = quad[0]
        val tr = quad[1]
        val br = quad[2]
        val bl = quad[3]
        val wTL = (1.0 - u) * (1.0 - v)
        val wTR = u * (1.0 - v)
        val wBR = u * v
        val wBL = (1.0 - u) * v
        return PillGridCorner(
            x = tl.x * wTL + tr.x * wTR + br.x * wBR + bl.x * wBL,
            y = tl.y * wTL + tr.y * wTR + br.y * wBR + bl.y * wBL
        )
    }

    private fun labelForAppearanceCluster(lab: DoubleArray): String {
        val l = lab[0]
        val chroma = hypot(lab[1], lab[2])
        if (chroma < 14.0) {
            if (l >= 82.0) return "浅白药粒"
            if (l <= 45.0) return "深色药粒"
            return "灰褐药粒"
        }
        val hue = atan2(lab[2], lab[1]) * 180.0 / PI
        val normHue = if (hue < 0.0) hue + 360.0 else hue
        return when {
            normHue >= 330.0 || normHue < 25.0 -> "红色药粒"
            normHue < 62.0 -> if (l < 60.0) "棕橙药粒" else "橙色药粒"
            normHue < 110.0 -> "黄色药粒"
            normHue < 180.0 -> "绿色药粒"
            normHue < 265.0 -> "蓝色药粒"
            else -> "紫粉药粒"
        }
    }

    private fun rgbToHex(r: Double, g: Double, b: Double): String =
        "#%02x%02x%02x".format(
            r.roundToInt().coerceIn(0, 255),
            g.roundToInt().coerceIn(0, 255),
            b.roundToInt().coerceIn(0, 255)
        )

    private fun medianOf(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size shr 1
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }

    private fun percentile(values: List<Double>, ratio: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val idx = ((sorted.size - 1) * ratio).roundToInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
