package com.tracelab.engine.thermal

class ThermalProblem(
    val nx: Int,
    val ny: Int,
    val cellX: Double,
    val cellY: Double,
    val copperThickness: DoubleArray,
    val dielectricThickness: DoubleArray,
    val copperFill: Array<FloatArray>,
    val inside: BooleanArray,
    val viaBarrelArea: FloatArray,
    val power: Array<FloatArray>,
    val ambientC: Double,
    val hTop: Double,
    val hBottom: Double,
    val kCopper: Double = 385.0,
    val kDielectricInPlane: Double = 0.8,
    val kDielectricThrough: Double = 0.3,
) {
    val layers: Int get() = copperThickness.size
    val cellCount: Int get() = nx * ny
    val cellArea: Double get() = cellX * cellY

    init {
        require(nx > 0 && ny > 0) { "grid must be non-empty, got ${nx}x$ny" }
        require(cellX > 0.0 && cellY > 0.0) { "cell size must be positive, got $cellX x $cellY m" }
        require(copperThickness.size >= 2) { "need at least two copper layers, got ${copperThickness.size}" }
        require(copperThickness.all { it > 0.0 }) { "copper thickness must be positive" }
        require(dielectricThickness.size == layers - 1) {
            "need ${layers - 1} dielectric thicknesses for $layers copper layers, got ${dielectricThickness.size}"
        }
        require(dielectricThickness.all { it > 0.0 }) { "dielectric thickness must be positive" }
        require(copperFill.size == layers && copperFill.all { it.size == cellCount }) {
            "copperFill must be $layers layers of $cellCount cells"
        }
        require(inside.size == cellCount) { "inside must have $cellCount cells, got ${inside.size}" }
        require(viaBarrelArea.size == cellCount) { "viaBarrelArea must have $cellCount cells, got ${viaBarrelArea.size}" }
        requirePowerShape(power)
        require(hTop >= 0.0 && hBottom >= 0.0 && hTop + hBottom > 0.0) {
            "at least one surface must convect to ambient (hTop=$hTop, hBottom=$hBottom)"
        }
    }

    fun requirePowerShape(candidate: Array<FloatArray>) {
        require(candidate.size == layers && candidate.all { it.size == cellCount }) {
            "power must be $layers layers of $cellCount cells"
        }
    }

    fun withPower(newPower: Array<FloatArray>): ThermalProblem = ThermalProblem(
        nx, ny, cellX, cellY, copperThickness, dielectricThickness, copperFill, inside, viaBarrelArea,
        newPower, ambientC, hTop, hBottom, kCopper, kDielectricInPlane, kDielectricThrough,
    )
}
