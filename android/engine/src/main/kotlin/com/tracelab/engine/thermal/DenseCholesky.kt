package com.tracelab.engine.thermal

import kotlin.math.sqrt

internal class DenseCholesky(private val level: GridLevel) {
    private val nodes: IntArray = IntArray(level.activeCells.size * level.layers).also { nodes ->
        var next = 0
        for (cell in level.activeCells) {
            for (k in 0 until level.layers) nodes[next++] = cell * level.layers + k
        }
    }
    private val size = nodes.size
    private val factor = DoubleArray(size * size)
    private val work = DoubleArray(size)

    init {
        val denseIndex = IntArray(level.nodeCount) { -1 }
        nodes.forEachIndexed { index, node -> denseIndex[node] = index }
        val eastStep = level.layers
        val northStep = level.node(0, 1, 0) - level.node(0, 0, 0)
        for ((row, node) in nodes.withIndex()) {
            factor[row * size + row] = level.diag[node]
            couple(denseIndex, row, node + eastStep, level.gEast[node])
            couple(denseIndex, row, node + northStep, level.gNorth[node])
            couple(denseIndex, row, node + 1, level.gDown[node])
        }
        decompose()
    }

    private fun couple(denseIndex: IntArray, row: Int, neighbourNode: Int, conductance: Double) {
        if (conductance == 0.0) return
        val column = denseIndex[neighbourNode]
        factor[row * size + column] = -conductance
        factor[column * size + row] = -conductance
    }

    private fun decompose() {
        for (j in 0 until size) {
            var pivot = factor[j * size + j]
            for (k in 0 until j) pivot -= factor[j * size + k] * factor[j * size + k]
            check(pivot > 0.0) { "coarse thermal matrix is not positive definite" }
            val diagonal = sqrt(pivot)
            factor[j * size + j] = diagonal
            for (i in j + 1 until size) {
                var sum = factor[i * size + j]
                for (k in 0 until j) sum -= factor[i * size + k] * factor[j * size + k]
                factor[i * size + j] = sum / diagonal
            }
        }
    }

    fun solve(rhs: DoubleArray, solution: DoubleArray) {
        for (i in 0 until size) {
            var sum = rhs[nodes[i]]
            for (k in 0 until i) sum -= factor[i * size + k] * work[k]
            work[i] = sum / factor[i * size + i]
        }
        for (i in size - 1 downTo 0) {
            var sum = work[i]
            for (k in i + 1 until size) sum -= factor[k * size + i] * work[k]
            work[i] = sum / factor[i * size + i]
        }
        for (i in 0 until size) solution[nodes[i]] = work[i]
    }
}
