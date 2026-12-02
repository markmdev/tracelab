package com.tracelab.engine.thermal

internal class GridLevel(val nx: Int, val ny: Int, val layers: Int, activeMask: BooleanArray) {
    private val paddedX = nx + 2
    val nodeCount = paddedX * (ny + 2) * layers
    private val rowStride = paddedX * layers

    val activeCells: IntArray = IntArray(activeMask.count { it }).also { cells ->
        var next = 0
        for (j in 0 until ny) {
            for (i in 0 until nx) {
                if (activeMask[i + j * nx]) cells[next++] = paddedCell(i, j)
            }
        }
    }

    private val coarsePaddedX = (nx + 1) / 2 + 2
    private val coarseNodeBase = IntArray(activeCells.size) { index ->
        val cell = activeCells[index]
        val i = cell % paddedX - 1
        val j = cell / paddedX - 1
        ((i / 2 + 1) + (j / 2 + 1) * coarsePaddedX) * layers
    }

    val gEast = DoubleArray(nodeCount)
    val gNorth = DoubleArray(nodeCount)
    val gDown = DoubleArray(nodeCount)
    val sink = DoubleArray(nodeCount)
    val diag = DoubleArray(nodeCount)
    private val columnPivotInverse = DoubleArray(nodeCount)
    private val columnUpperFactor = DoubleArray(nodeCount)

    val x = DoubleArray(nodeCount)
    val b = DoubleArray(nodeCount)
    private val r = DoubleArray(nodeCount)

    fun paddedCell(i: Int, j: Int): Int = (i + 1) + (j + 1) * paddedX

    fun node(i: Int, j: Int, layer: Int): Int = paddedCell(i, j) * layers + layer

    fun finishAssembly() {
        for (cell in activeCells) {
            val base = cell * layers
            for (k in 0 until layers) {
                val n = base + k
                diag[n] = gEast[n] + gEast[n - layers] + gNorth[n] + gNorth[n - rowStride] +
                    gDown[n] + gDown[n - 1] + sink[n]
                val coupling = gDown[n - 1]
                val pivot = if (k == 0) diag[n] else diag[n] - coupling * coupling * columnPivotInverse[n - 1]
                columnPivotInverse[n] = 1.0 / pivot
                columnUpperFactor[n] = gDown[n] / pivot
            }
        }
    }

    fun coarsen(): GridLevel {
        val coarseNx = (nx + 1) / 2
        val coarseNy = (ny + 1) / 2
        val coarseMask = BooleanArray(coarseNx * coarseNy)
        forEachActive { i, j -> coarseMask[i / 2 + (j / 2) * coarseNx] = true }
        val coarse = GridLevel(coarseNx, coarseNy, layers, coarseMask)
        forEachActive { i, j ->
            val fineBase = paddedCell(i, j) * layers
            val coarseBase = coarse.paddedCell(i / 2, j / 2) * layers
            val eastCrossesAggregate = i % 2 == 1
            val northCrossesAggregate = j % 2 == 1
            for (k in 0 until layers) {
                val f = fineBase + k
                val c = coarseBase + k
                coarse.sink[c] += sink[f]
                coarse.gDown[c] += gDown[f]
                if (eastCrossesAggregate) coarse.gEast[c] += gEast[f]
                if (northCrossesAggregate) coarse.gNorth[c] += gNorth[f]
            }
        }
        coarse.finishAssembly()
        return coarse
    }

    fun restrictResidualTo(coarse: GridLevel) {
        val coarseRhs = coarse.b
        coarseRhs.fill(0.0)
        for (index in activeCells.indices) {
            val fineBase = activeCells[index] * layers
            val coarseBase = coarseNodeBase[index]
            for (k in 0 until layers) coarseRhs[coarseBase + k] += r[fineBase + k]
        }
    }

    fun prolongCorrectionFrom(coarse: GridLevel, target: DoubleArray) {
        val correction = coarse.x
        for (index in activeCells.indices) {
            val fineBase = activeCells[index] * layers
            val coarseBase = coarseNodeBase[index]
            for (k in 0 until layers) target[fineBase + k] += correction[coarseBase + k]
        }
    }

    fun applyOperator(source: DoubleArray, out: DoubleArray) {
        val l = layers
        val rs = rowStride
        for (cell in activeCells) {
            val base = cell * l
            for (n in base until base + l) {
                out[n] = diag[n] * source[n] -
                    gEast[n] * source[n + l] - gEast[n - l] * source[n - l] -
                    gNorth[n] * source[n + rs] - gNorth[n - rs] * source[n - rs] -
                    gDown[n] * source[n + 1] - gDown[n - 1] * source[n - 1]
            }
        }
    }

    fun computeResidual(rhs: DoubleArray, solution: DoubleArray, out: DoubleArray) {
        applyOperator(solution, out)
        for (cell in activeCells) {
            val base = cell * layers
            for (n in base until base + layers) out[n] = rhs[n] - out[n]
        }
    }

    fun smoothedResidual(rhs: DoubleArray, solution: DoubleArray) = computeResidual(rhs, solution, r)

    fun forwardColumnSweep(rhs: DoubleArray, solution: DoubleArray) {
        for (cell in activeCells) relaxColumn(cell, rhs, solution)
    }

    fun backwardColumnSweep(rhs: DoubleArray, solution: DoubleArray) {
        for (index in activeCells.indices.reversed()) relaxColumn(activeCells[index], rhs, solution)
    }

    private fun relaxColumn(cell: Int, rhs: DoubleArray, solution: DoubleArray) {
        val l = layers
        val rs = rowStride
        val base = cell * l
        var carried = 0.0
        for (n in base until base + l) {
            val load = rhs[n] +
                gEast[n] * solution[n + l] + gEast[n - l] * solution[n - l] +
                gNorth[n] * solution[n + rs] + gNorth[n - rs] * solution[n - rs]
            carried = (load + gDown[n - 1] * carried) * columnPivotInverse[n]
            solution[n] = carried
        }
        for (n in base + l - 2 downTo base) solution[n] += columnUpperFactor[n] * solution[n + 1]
    }

    private inline fun forEachActive(action: (i: Int, j: Int) -> Unit) {
        for (cell in activeCells) action(cell % paddedX - 1, cell / paddedX - 1)
    }
}
