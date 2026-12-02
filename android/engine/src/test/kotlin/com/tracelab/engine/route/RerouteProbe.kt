package com.tracelab.engine.route

import com.tracelab.engine.Fixtures
import com.tracelab.engine.scenario.Pose
import org.junit.Test

class RerouteProbe {
    @Test
    fun probe() {
        val b = Fixtures.upstream
        val r = Rerouter(b, Fixtures.rules)
        for ((pad, bs) in r.branchesOf(b.footprint("C3"))) for (br in bs) println("BR $pad ${br.layer} w=${br.width} n=${br.chain.size} verts=${br.vertices} anchor=${br.anchorKind} locked=${br.locked}")
        for (y in listOf(88.3, 87.6, 87.0, 86.6, 86.0, 85.0)) for (x in listOf(207.575, 206.5)) for (rot in listOf(0.0, 180.0)) {
            val res = r.reroute("C3", Pose(x, y, rot))
            println("POSE $x $y $rot ok=${res.ok} ms=${"%.0f".format(res.millis)} pads=${res.reroutedPads} dangling=${res.danglingEnds} preserved=${res.partitionsPreserved} fail=${res.failures} viol=${res.violations.map { it.describe() }}")
            res.routes.forEach { println("   ${it.padId} ${it.netName} anchor=${it.anchor} (${it.anchorKind}) old=${"%.2f".format(it.oldLength)} new=${"%.2f".format(it.newLength)} path=${it.path.points}") }
        }
    }
}
