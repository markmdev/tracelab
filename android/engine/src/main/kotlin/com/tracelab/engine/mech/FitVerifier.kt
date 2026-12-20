package com.tracelab.engine.mech

enum class FitStatus(val label: String) {
    CLASH("Clash"),
    TOUCHING("Touching"),
    AT_RISK("Below margin after tolerances"),
    CLEAR("Clear"),
    UNKNOWN("Height unknown"),
    UNCOVERED("Under lid opening"),
}

data class FitResult(
    val ref: String,
    val status: FitStatus,
    val governing: Solid?,
    val nominalMargin: Double?,
    val worstCaseMargin: Double?,
    val zStack: Double?,
    val lateralGapToNearestRib: Double?,
    val bodyTop: Double?,
)

class FitVerifier(private val enclosure: Enclosure, private val tolerances: ToleranceStack = ToleranceStack(), val requiredMargin: Double = REQUIRED_MARGIN) {
    private val lidBvh = SolidBvh(enclosure.lid)
    private val baseBvh = SolidBvh(enclosure.base)

    fun planLimit(body: BodyProxy) = tolerances.xyStack(body.planTolerance)

    fun zTolerances(body: BodyProxy): List<Pair<String, Double>> = body.height?.let(tolerances::lines).orEmpty()

    fun check(body: BodyProxy): FitResult {
        val xyTol = planLimit(body)
        val probe = body.plan.inflated(xyTol)
        val bvh = if (body.bottomSide) baseBvh else lidBvh
        val overlapping = bvh.query(probe.bounds).filter { Planar.distance(body.plan, it.plan) < xyTol }
        val ribGap = enclosure.lid.filter { it.kind == SolidKind.LID_RIB }.minOfOrNull { Planar.distance(body.plan, it.plan) }
        val h = body.height
        if (overlapping.isEmpty()) return FitResult(body.ref, FitStatus.UNCOVERED, null, null, null, null, ribGap, h?.let { enclosure.boardTop + it.nominal })
        if (h == null) return FitResult(body.ref, FitStatus.UNKNOWN, overlapping.minByOrNull { it.zMin }, null, null, null, ribGap, null)
        val stack = tolerances.zStack(h)
        val margins = overlapping.map { s ->
            s to if (body.bottomSide) (-h.nominal) - s.zMax else s.zMin - (enclosure.boardTop + h.nominal)
        }
        val (gov, nominal) = margins.minBy { it.second }
        val worst = nominal - stack
        val status = when {
            nominal < -TOUCH_EPS -> FitStatus.CLASH
            nominal <= TOUCH_EPS -> FitStatus.TOUCHING
            worst < requiredMargin -> FitStatus.AT_RISK
            else -> FitStatus.CLEAR
        }
        return FitResult(body.ref, status, gov, nominal, worst, stack, ribGap, if (body.bottomSide) -h.nominal else enclosure.boardTop + h.nominal)
    }

    fun checkAll(bodies: List<BodyProxy>): List<FitResult> = bodies.map(::check)

    fun passes(result: FitResult) = result.status == FitStatus.CLEAR || result.status == FitStatus.UNCOVERED

    fun summarize(results: List<FitResult>): Map<FitStatus, Int> = FitStatus.values().associateWith { s -> results.count { it.status == s } }

    companion object {
        const val REQUIRED_MARGIN = 0.30
        const val TOUCH_EPS = 0.005
    }
}
