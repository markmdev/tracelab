package com.tracelab.app.session

class Metrics {
    val inputMillis = ArrayList<Double>()
    val inputFrameMillis = ArrayList<Double>()
    val frameMillis = ArrayList<Double>()
    val thermalMillis = ArrayList<Double>()
    var moveEvents = 0
    var longFrames = 0
    var maxFrameMs = 0.0

    fun frame(deltaSeconds: Float) {
        if (deltaSeconds > 0f) {
            val ms = deltaSeconds * 1000.0
            frameMillis += ms
            if (ms > LONG_FRAME_MS) longFrames++
            if (ms > maxFrameMs) maxFrameMs = ms
        }
        if (frameMillis.size > MAX_FRAMES) frameMillis.subList(0, frameMillis.size - MAX_FRAMES).clear()
    }

    fun reset() {
        inputMillis.clear()
        inputFrameMillis.clear()
        frameMillis.clear()
        thermalMillis.clear()
        moveEvents = 0
        longFrames = 0
        maxFrameMs = 0.0
    }

    fun readback(): String {
        val fps = percentile(frameMillis, 0.5)?.let { 1000.0 / it }
        return listOf(
            "moves=$moveEvents",
            "inputP95Ms=${percentile(inputMillis, 0.95)?.let { "%.1f".us(it) }.orEmpty()}",
            "inputSamples=${inputMillis.size}",
            "inputFrameP95Ms=${percentile(inputFrameMillis, 0.95)?.let { "%.1f".us(it) }.orEmpty()}",
            "fpsMedian=${fps?.let { "%.1f".us(it) }.orEmpty()}",
            "frames=${frameMillis.size}",
            "longFrames=$longFrames",
            "maxFrameMs=${"%.0f".us(maxFrameMs)}",
            "thermalP95Ms=${percentile(thermalMillis, 0.95)?.let { "%.0f".us(it) }.orEmpty()}",
            "thermalEdits=${thermalMillis.size}",
        ).joinToString("; ")
    }

    companion object {
        const val MAX_FRAMES = 7200
        const val LONG_FRAME_MS = 100.0

        fun percentile(values: List<Double>, q: Double): Double? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            return sorted[((sorted.size - 1) * q).toInt().coerceIn(0, sorted.size - 1)]
        }
    }
}
