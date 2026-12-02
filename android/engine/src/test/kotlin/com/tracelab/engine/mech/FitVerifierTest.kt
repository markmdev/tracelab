package com.tracelab.engine.mech

import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FitVerifierTest {
    private val opening = Rect(70.0, 5.0, 90.0, 20.0)

    private fun enclosure(ribWidth: Double = 2.0) = Enclosure(
        outline = Rect(0.0, 0.0, 100.0, 60.0),
        boardThickness = 1.6,
        mountingHoles = listOf(Vec2(5.0, 55.0)),
        variant = LidVariant("T", "test rib", ribCenterY = 30.0, ribWidth = ribWidth, ribBottomAboveBoard = 4.6, ribStartX = 10.0),
        rfWindow = null,
        lidOpenings = listOf(opening),
        size = EnclosureSize(internalHeight = 12.5, partingAboveBoard = 6.0, bossRadius = 3.0),
    )

    private val verifier = FitVerifier(enclosure())

    private fun box(cx: Double, cy: Double, half: Double = 2.0, angle: Double = 0.0) = Footprint2D.Box(Vec2(cx, cy), Vec2(half, half), angle)

    private fun body(plan: Footprint2D, h: Double?, plus: Double = 0.0, bottom: Boolean = false, planTol: Double = 0.20) =
        BodyProxy("U", plan, h?.let { PackageHeight(it, plus, "test") }, bottom, planTol)

    private fun check(b: BodyProxy, v: FitVerifier = verifier) = v.check(b)

    @Test
    fun tallBodyUnderRibClashesWithSignedMargins() {
        val r = check(body(box(50.0, 30.0), 5.8))
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(SolidKind.LID_RIB, r.governing!!.kind)
        assertEquals(-1.2, r.nominalMargin!!, 1e-9)
        assertEquals(-1.56, r.worstCaseMargin!!, 1e-9)
    }

    @Test
    fun bodyFlushWithRibIsTouching() = assertEquals(FitStatus.TOUCHING, check(body(box(50.0, 30.0), 4.6)).status)

    @Test
    fun bodyInsideTouchEpsilonIsTouching() = assertEquals(FitStatus.TOUCHING, check(body(box(50.0, 30.0), 4.604)).status)

    @Test
    fun bodyJustPastTouchEpsilonClashes() = assertEquals(FitStatus.CLASH, check(body(box(50.0, 30.0), 4.606)).status)

    @Test
    fun positiveNominalBelowWorstCaseRequirementIsAtRisk() {
        val r = check(body(box(50.0, 30.0), 4.2))
        assertEquals(FitStatus.AT_RISK, r.status)
        assertEquals(0.04, r.worstCaseMargin!!, 1e-9)
    }

    @Test
    fun worstCaseJustAboveRequirementIsClear() = assertEquals(FitStatus.CLEAR, check(body(box(50.0, 30.0), 3.939)).status)

    @Test
    fun worstCaseJustBelowRequirementIsAtRisk() = assertEquals(FitStatus.AT_RISK, check(body(box(50.0, 30.0), 3.941)).status)

    @Test
    fun packagePlusTolerancePushesClearBodyIntoRisk() {
        assertEquals(FitStatus.CLEAR, check(body(box(50.0, 30.0), 3.8)).status)
        assertEquals(FitStatus.AT_RISK, check(body(box(50.0, 30.0), 3.8, plus = 0.2)).status)
    }

    @Test
    fun planGapInsideXyToleranceStillCountsAsUnderRib() {
        val r = check(body(box(50.0, 33.3), 5.8))
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(0.3, r.lateralGapToNearestRib!!, 1e-9)
    }

    @Test
    fun planGapBeyondXyToleranceEscapesRib() {
        val r = check(body(box(50.0, 33.5), 5.8))
        assertEquals(FitStatus.CLEAR, r.status)
        assertEquals(SolidKind.LID_PLATE, r.governing!!.kind)
        assertEquals(6.7, r.nominalMargin!!, 1e-9)
    }

    @Test
    fun largerPlanToleranceWidensReach() = assertEquals(FitStatus.CLASH, check(body(box(50.0, 33.5), 5.8, planTol = 0.30)).status)

    @Test
    fun thinRibStillCatchesBodyBeneathIt() {
        val thin = FitVerifier(enclosure(ribWidth = 0.2))
        val r = check(body(box(50.0, 30.0), 5.8), thin)
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(SolidKind.LID_RIB, r.governing!!.kind)
    }

    @Test
    fun thinRibMissesBodyOutsideTolerance() {
        val thin = FitVerifier(enclosure(ribWidth = 0.2))
        val r = check(body(box(50.0, 30.1 + 0.46 + 2.0), 5.8), thin)
        assertEquals(FitStatus.CLEAR, r.status)
        assertNotEquals(SolidKind.LID_RIB, r.governing!!.kind)
    }

    @Test
    fun unknownHeightUnderLidIsUnknownNotClear() {
        val r = check(body(box(50.0, 30.0), null))
        assertEquals(FitStatus.UNKNOWN, r.status)
        assertNull(r.nominalMargin)
    }

    @Test
    fun bodyUnderLidOpeningIsUncoveredEvenWhenTall() = assertEquals(FitStatus.UNCOVERED, check(body(box(80.0, 12.0), 20.0)).status)

    @Test
    fun bodyStraddlingOpeningEdgeIsStillCovered() {
        val r = check(body(box(70.0, 12.0), 13.0))
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(-0.5, r.nominalMargin!!, 1e-9)
    }

    @Test
    fun tallBodyUnderPlateClashesWithCeiling() {
        val r = check(body(box(50.0, 45.0), 12.6))
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(SolidKind.LID_PLATE, r.governing!!.kind)
        assertEquals(-0.1, r.nominalMargin!!, 1e-9)
    }

    @Test
    fun bottomSideBodyTallerThanStandoffClashesWithFloor() {
        val r = check(body(box(50.0, 45.0), 6.0, bottom = true))
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(SolidKind.BASE_FLOOR, r.governing!!.kind)
        assertEquals(-1.0, r.nominalMargin!!, 1e-9)
    }

    @Test
    fun bottomSideShortBodyIsClear() {
        val r = check(body(box(50.0, 45.0), 2.0, bottom = true))
        assertEquals(FitStatus.CLEAR, r.status)
        assertEquals(2.64, r.worstCaseMargin!!, 1e-9)
    }

    @Test
    fun bottomSideBodyIgnoresLidRibOverhead() {
        val r = check(body(box(50.0, 30.0), 2.0, bottom = true))
        assertEquals(FitStatus.CLEAR, r.status)
        assertEquals(SolidKind.BASE_FLOOR, r.governing!!.kind)
    }

    @Test
    fun cylinderNearBoxCornerUsesEuclideanGap() {
        val r = check(body(Footprint2D.Circle(Vec2(9.6, 31.4), 0.1), 5.8))
        assertEquals(FitStatus.CLEAR, r.status)
        assertNotEquals(SolidKind.LID_RIB, r.governing!!.kind)
    }

    @Test
    fun cylinderReachingBoxCornerWithinToleranceIsUnderRib() {
        val r = check(body(Footprint2D.Circle(Vec2(9.6, 31.4), 0.2), 5.8))
        assertEquals(FitStatus.CLASH, r.status)
        assertEquals(SolidKind.LID_RIB, r.governing!!.kind)
    }

    @Test
    fun rotatedBoxWhoseBoundsReachRibButShapeDoesNotIsClear() {
        val diamond = box(10.0 - 1.2, 31.0 + 1.2, half = 1.0, angle = 45.0)
        val r = check(body(diamond, 5.8))
        assertEquals(FitStatus.CLEAR, r.status)
        assertEquals(0.986 / Math.sqrt(2.0), r.lateralGapToNearestRib!!, 1e-3)
    }

    @Test
    fun rotatedBoxReachingRibCornerClashes() {
        val diamond = box(10.0 - 0.7, 31.0 + 0.7, half = 1.0, angle = 45.0)
        assertEquals(FitStatus.CLASH, check(body(diamond, 5.8)).status)
    }
}
