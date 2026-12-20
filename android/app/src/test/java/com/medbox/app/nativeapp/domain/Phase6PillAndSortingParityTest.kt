package com.medbox.app.nativeapp.domain

import com.medbox.app.nativeapp.domain.pills.CloudPillCounterClient
import com.medbox.app.nativeapp.domain.pills.CloudPillResponse
import com.medbox.app.nativeapp.domain.pills.PillCountEngineUsed
import com.medbox.app.nativeapp.domain.pills.PillCountMode
import com.medbox.app.nativeapp.domain.pills.PillCounterOrchestrator
import com.medbox.app.nativeapp.domain.pills.PillDetectionEngine
import com.medbox.app.nativeapp.domain.pills.PillPoint
import com.medbox.app.nativeapp.domain.pills.RgbaImage
import com.medbox.app.nativeapp.domain.sorting.SortDraftStore
import com.medbox.app.nativeapp.domain.sorting.SortWizardDraft
import com.medbox.app.nativeapp.platform.tts.NativeTtsController
import com.medbox.app.nativeapp.platform.tts.SortSpeechSlotEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

class Phase6PillAndSortingParityTest {

    private fun createImage(
        width: Int,
        height: Int,
        bg: (x: Int, y: Int) -> Triple<Int, Int, Int>
    ): RgbaImage {
        val buf = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b) = bg(x, y)
                val off = (y * width + x) * 4
                buf[off] = r.coerceIn(0, 255).toByte()
                buf[off + 1] = g.coerceIn(0, 255).toByte()
                buf[off + 2] = b.coerceIn(0, 255).toByte()
                buf[off + 3] = 255.toByte()
            }
        }
        return RgbaImage(width, height, buf)
    }

    private fun drawEllipse(
        image: RgbaImage,
        cx: Double,
        cy: Double,
        rx: Double,
        ry: Double,
        r: Int,
        g: Int,
        b: Int,
        alpha: Double = 1.0,
        softness: Double = 0.8
    ) {
        val minX = max(0, floor(cx - rx - softness - 1).toInt())
        val maxX = min(image.width - 1, ceil(cx + rx + softness + 1).toInt())
        val minY = max(0, floor(cy - ry - softness - 1).toInt())
        val maxY = min(image.height - 1, ceil(cy + ry + softness + 1).toInt())
        val minRad = min(rx, ry)
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val nx = (x + 0.5 - cx) / rx
                val ny = (y + 0.5 - cy) / ry
                val d = sqrt(nx * nx + ny * ny)
                val cov = ((1.0 - d) * (minRad / softness) + 0.5).coerceIn(0.0, 1.0)
                if (cov <= 0.0) continue
                val blend = cov * alpha
                val off = (y * image.width + x) * 4
                val oldR = image.rgba[off].toInt() and 0xFF
                val oldG = image.rgba[off + 1].toInt() and 0xFF
                val oldB = image.rgba[off + 2].toInt() and 0xFF
                image.rgba[off] = (oldR * (1 - blend) + r * blend).roundToInt().coerceIn(0, 255).toByte()
                image.rgba[off + 1] = (oldG * (1 - blend) + g * blend).roundToInt().coerceIn(0, 255).toByte()
                image.rgba[off + 2] = (oldB * (1 - blend) + b * blend).roundToInt().coerceIn(0, 255).toByte()
            }
        }
    }

    private fun assertCentersMatched(points: List<PillPoint>, expected: List<Pair<Double, Double>>, tolerance: Double = 5.0) {
        for ((ex, ey) in expected) {
            assertTrue(
                "Missing expected pill center ($ex, $ey) in $points",
                points.any { hypot(it.x - ex, it.y - ey) <= tolerance }
            )
        }
    }

    @Test
    fun countsDarkPillsOnBrightTrayAccurately() {
        val img = createImage(260, 200) { _, _ -> Triple(246, 244, 238) }
        val centers = listOf(
            40.0 to 40.0, 100.0 to 42.0, 160.0 to 38.0, 220.0 to 44.0,
            60.0 to 110.0, 130.0 to 112.0, 200.0 to 108.0, 90.0 to 165.0
        )
        centers.forEach { (cx, cy) -> drawEllipse(img, cx, cy, 9.0, 9.0, 38, 66, 148) }
        val res = PillDetectionEngine.detectPills(img)
        assertEquals(centers.size, res.points.size)
        assertCentersMatched(res.points, centers)
    }

    @Test
    fun handlesLightingGradientAndRejectsCastShadowSoftGlareAndEdgeBezel() {
        val width = 320
        val height = 240
        val img = createImage(width, height) { x, y ->
            // Dark edge bezel along top border + smooth desk gradient
            if (y < 4) Triple(12, 12, 14)
            else {
                val base = (120 + (x.toDouble() / width) * 65).roundToInt()
                Triple(base, base + 4, base + 8)
            }
        }
        // Soft low-gradient desk specular glare blob (should NOT be counted as a pill)
        drawEllipse(img, 255.0, 185.0, 26.0, 20.0, 205, 208, 210, alpha = 0.45, softness = 14.0)

        val centers = listOf(75.0 to 70.0, 165.0 to 72.0, 245.0 to 76.0, 110.0 to 165.0, 195.0 to 168.0)
        for ((cx, cy) in centers) {
            // Side cast dark shadow offset right-down
            drawEllipse(img, cx + 8.0, cy + 5.0, 10.0, 9.0, 65, 68, 70, alpha = 0.75, softness = 2.5)
            // White tablet on top
            drawEllipse(img, cx, cy, 10.0, 10.0, 248, 248, 246)
        }

        val res = PillDetectionEngine.detectPills(img)
        assertEquals(centers.size, res.points.size)
        assertCentersMatched(res.points, centers, tolerance = 6.0)
    }

    @Test
    fun blisterGridDistinguishesFilledCapsulesFromCrushedEmptyCavities() {
        val img = createImage(300, 160) { _, _ -> Triple(188, 190, 194) } // metallic silver foil
        val rows = 2
        val cols = 5
        val filledIndices = setOf(0, 1, 2, 4, 5, 7, 9) // 7 filled, 3 empty
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val idx = r * cols + c
                val cx = 24.0 + (c + 0.5) / cols * 252.0
                val cy = 12.8 + (r + 0.5) / rows * 134.4
                if (idx in filledIndices) {
                    drawEllipse(img, cx, cy, 15.0, 15.0, 232, 92, 54) // bright orange capsule
                } else {
                    drawEllipse(img, cx, cy, 14.0, 14.0, 96, 98, 100) // dark empty cavity
                }
            }
        }
        val (grid, points) = PillDetectionEngine.evaluateBlisterGrid(img, rows = rows, cols = cols)
        assertEquals(10, grid.cells.size)
        assertEquals(filledIndices.size, points.size)
        for (i in 0 until 10) {
            assertEquals("Cell $i mismatch", i in filledIndices, grid.cells[i])
        }
    }

    @Test
    fun appearanceClusteringSeparatesMixedColoredPills() {
        val img = createImage(260, 160) { _, _ -> Triple(40, 44, 48) }
        val redCenters = listOf(50.0 to 50.0, 110.0 to 50.0, 170.0 to 50.0)
        val whiteCenters = listOf(60.0 to 120.0, 140.0 to 120.0)
        redCenters.forEach { (x, y) -> drawEllipse(img, x, y, 10.0, 10.0, 215, 45, 45) }
        whiteCenters.forEach { (x, y) -> drawEllipse(img, x, y, 10.0, 10.0, 245, 245, 242) }

        val detected = PillDetectionEngine.detectPills(img)
        assertEquals(5, detected.points.size)
        val clusters = PillDetectionEngine.clusterPillAppearances(img, detected.points)
        assertEquals(2, clusters.size)
        assertEquals(3, clusters[0].count)
        assertEquals(2, clusters[1].count)
    }

    @Test
    fun cloudEmpty200ResponseFallsBackToLocalInsteadOfBlindlyReturningZero() = runTest {
        val img = createImage(240, 180) { _, _ -> Triple(240, 240, 236) }
        val centers = listOf(50.0 to 60.0, 120.0 to 60.0, 190.0 to 60.0, 85.0 to 130.0, 160.0 to 130.0)
        centers.forEach { (x, y) -> drawEllipse(img, x, y, 10.0, 10.0, 35, 95, 160) }

        val emptyCloud = object : CloudPillCounterClient {
            override suspend fun countPills(jpegDataUrl: String, mode: PillCountMode, width: Int, height: Int) =
                CloudPillResponse.Success(emptyList())
        }
        val orchestrator = PillCounterOrchestrator(emptyCloud)
        val outcome = orchestrator.detect(img, jpegDataUrl = "data:image/jpeg;base64,AAAA", allowCloud = true)

        assertEquals(PillCountEngineUsed.HeuristicLocal, outcome.engine)
        assertEquals(5, outcome.count)
        assertNotNull(outcome.degradedReason)

        // Blank image where BOTH cloud and local detect 0 returns 0 cleanly
        val blankImg = createImage(120, 120) { _, _ -> Triple(235, 235, 235) }
        val blankOutcome = orchestrator.detect(blankImg, jpegDataUrl = "data:image/jpeg;base64,AAAA", allowCloud = true)
        assertEquals(0, blankOutcome.count)
    }

    @Test
    fun ttsSpeechBuildersAndSortDraftStoreMaintainParityAndDateIsolation() {
        val normalSpeech = NativeTtsController.buildSortCardSpeechText(
            medName = "二甲双胍",
            entries = listOf(
                SortSpeechSlotEntry("evening", "1片"),
                SortSpeechSlotEntry("morning", "1片")
            )
        )
        assertEquals("二甲双胍，早上 1片，晚上 1片", normalSpeech)
        assertEquals("布洛芬，已过期，请勿分装", NativeTtsController.buildSortCardSpeechText("布洛芬", emptyList(), expired = true))
        assertEquals("优思明，今天停药，不用分", NativeTtsController.buildSortCardSpeechText("优思明", emptyList(), isRestDay = true))
        assertEquals("3 盒药都分好了", NativeTtsController.buildSortSummarySpeechText(3))

        val tmpFile = File.createTempFile("sort_draft_test", ".json")
        try {
            val store = SortDraftStore(tmpFile)
            store.save(SortWizardDraft(localDate = "2026-12-20", currentMedIndex = 1, checkedOccurrenceIds = setOf("occ1")))
            val loaded = store.loadForDate("2026-12-20")
            assertNotNull(loaded)
            assertEquals(1, loaded?.currentMedIndex)
            assertTrue("occ1" in loaded!!.checkedOccurrenceIds)
            assertNull(store.loadForDate("2026-12-21"))
            store.clear()
            assertNull(store.loadForDate("2026-12-20"))
        } finally {
            tmpFile.delete()
        }
    }
}
