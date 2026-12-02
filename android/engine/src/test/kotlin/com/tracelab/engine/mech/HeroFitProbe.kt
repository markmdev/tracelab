package com.tracelab.engine.mech

import com.tracelab.engine.Fixtures
import com.tracelab.engine.scenario.HeroScenario
import org.junit.Test

class HeroFitProbe {
    @Test
    fun printBaseline() {
        for (v in HeroScenario.VARIANTS) {
            val s = HeroScenario(Fixtures.upstream, Fixtures.rules, v)
            val fv = FitVerifier(s.enclosure)
            for (r in fv.checkAll(s.bodies())) println("${v.id} ${r.ref} ${r.status} gov=${r.governing?.id} nom=${r.nominalMargin} wc=${r.worstCaseMargin} rib=${r.lateralGapToNearestRib}")
        }
    }
}
