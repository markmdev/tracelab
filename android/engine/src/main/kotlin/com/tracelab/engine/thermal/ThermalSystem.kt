package com.tracelab.engine.thermal

class ThermalSystem(problem: ThermalProblem) {
    val nx: Int = problem.nx
    val ny: Int = problem.ny
    val layers: Int = problem.layers
    val ambientC: Double = problem.ambientC
    private val inside: BooleanArray = problem.inside.copyOf()

    private val levels: List<GridLevel> = buildHierarchy(assembleFineLevel(problem))
    private val fine: GridLevel = levels.first()
    private val coarsestSolver = DenseCholesky(levels.last())

    internal val rhs = DoubleArray(fine.nodeCount)
    internal val rise = DoubleArray(fine.nodeCount)
    internal val residual = DoubleArray(fine.nodeCount)
    internal val preconditioned = DoubleArray(fine.nodeCount)
    internal val direction = DoubleArray(fine.nodeCount)
    internal val operatorTimesDirection = DoubleArray(fine.nodeCount)

    val multigridLevels: Int get() = levels.size

    internal fun loadPower(power: Array<FloatArray>) {
        require(power.size == layers && power.all { it.size == nx * ny }) {
            "power must be $layers layers of ${nx * ny} cells"
        }
        for (j in 0 until ny) {
            for (i in 0 until nx) {
                val cell = i + j * nx
                for (k in 0 until layers) {
                    val watts = power[k][cell]
                    if (inside[cell]) {
                        rhs[fine.node(i, j, k)] = watts.toDouble()
                    } else {
                        require(watts == 0f) { "power $watts W deposited on masked cell ($i, $j) of layer $k" }
                    }
                }
            }
        }
    }

    internal fun loadWarmStart(previous: ThermalSolution) {
        require(previous.temperatureC.size == layers && previous.temperatureC.all { it.size == nx * ny }) {
            "warm start must come from a $layers-layer ${nx}x$ny solution"
        }
        forEachInsideNode { node, cell, k -> rise[node] = previous.temperatureC[k][cell] - ambientC }
    }

    internal fun applyOperator(source: DoubleArray, out: DoubleArray) = fine.applyOperator(source, out)

    internal fun computeResidual(solution: DoubleArray, out: DoubleArray) = fine.computeResidual(rhs, solution, out)

    internal fun precondition(input: DoubleArray, output: DoubleArray) = vCycle(0, input, output)

    internal fun convectedPower(solution: DoubleArray): Double {
        var total = 0.0
        for (n in solution.indices) total += fine.sink[n] * solution[n]
        return total
    }

    internal fun temperatures(solution: DoubleArray): Array<DoubleArray> {
        val temperatures = Array(layers) { DoubleArray(nx * ny) { Double.NaN } }
        forEachInsideNode { node, cell, k -> temperatures[k][cell] = ambientC + solution[node] }
        return temperatures
    }

    private fun vCycle(levelIndex: Int, input: DoubleArray, output: DoubleArray) {
        val level = levels[levelIndex]
        if (levelIndex == levels.size - 1) {
            coarsestSolver.solve(input, output)
            return
        }
        val coarse = levels[levelIndex + 1]
        output.fill(0.0)
        level.forwardColumnSweep(input, output)
        level.smoothedResidual(input, output)
        level.restrictResidualTo(coarse)
        vCycle(levelIndex + 1, coarse.b, coarse.x)
        level.prolongCorrectionFrom(coarse, output)
        level.backwardColumnSweep(input, output)
    }

    private inline fun forEachInsideNode(action: (node: Int, cell: Int, layer: Int) -> Unit) {
        for (j in 0 until ny) {
            for (i in 0 until nx) {
                val cell = i + j * nx
                if (!inside[cell]) continue
                for (k in 0 until layers) action(fine.node(i, j, k), cell, k)
            }
        }
    }

    private companion object {
        const val COARSEST_MAX_SIDE = 4

        fun buildHierarchy(fine: GridLevel): List<GridLevel> {
            val levels = mutableListOf(fine)
            while (levels.last().let { it.nx > COARSEST_MAX_SIDE || it.ny > COARSEST_MAX_SIDE }) {
                levels += levels.last().coarsen()
            }
            return levels
        }

        fun assembleFineLevel(problem: ThermalProblem): GridLevel {
            val nx = problem.nx
            val ny = problem.ny
            val layers = problem.layers
            val level = GridLevel(nx, ny, layers, problem.inside)
            val area = problem.cellArea
            val eastShape = problem.cellY / problem.cellX
            val northShape = problem.cellX / problem.cellY
            val sheetConductance = Array(layers) { k -> sheetConductances(problem, k) }
            for (j in 0 until ny) {
                for (i in 0 until nx) {
                    val cell = i + j * nx
                    if (!problem.inside[cell]) continue
                    for (k in 0 until layers) {
                        val n = level.node(i, j, k)
                        val sheet = sheetConductance[k]
                        if (i + 1 < nx && problem.inside[cell + 1]) {
                            level.gEast[n] = harmonicMean(sheet[cell], sheet[cell + 1]) * eastShape
                        }
                        if (j + 1 < ny && problem.inside[cell + nx]) {
                            level.gNorth[n] = harmonicMean(sheet[cell], sheet[cell + nx]) * northShape
                        }
                        if (k + 1 < layers) {
                            val dielectric = problem.dielectricThickness[k]
                            level.gDown[n] = (problem.kDielectricThrough * area +
                                problem.kCopper * problem.viaBarrelArea[cell]) / dielectric
                        }
                    }
                    level.sink[level.node(i, j, 0)] += problem.hTop * area
                    level.sink[level.node(i, j, layers - 1)] += problem.hBottom * area
                }
            }
            level.finishAssembly()
            return level
        }

        fun sheetConductances(problem: ThermalProblem, layer: Int): DoubleArray {
            val dielectricAbove = if (layer > 0) problem.dielectricThickness[layer - 1] else 0.0
            val dielectricBelow = if (layer < problem.layers - 1) problem.dielectricThickness[layer] else 0.0
            val dielectricSheet = problem.kDielectricInPlane * 0.5 * (dielectricAbove + dielectricBelow)
            val copperSheet = problem.kCopper * problem.copperThickness[layer]
            val fill = problem.copperFill[layer]
            return DoubleArray(problem.cellCount) { cell -> copperSheet * fill[cell] + dielectricSheet }
        }

        fun harmonicMean(a: Double, b: Double): Double = 2.0 * a * b / (a + b)
    }
}
