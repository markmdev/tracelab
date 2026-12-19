package com.tracelab.engine.pipeline

import com.tracelab.engine.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class FitSectionsTest {
    @Test
    fun thePublishedSectionGeometryIsWhatTheEngineDerivesFromTheBoards() {
        val published = File(Fixtures.boardsDir.parentFile, "bench/fit-sections.json").readText()
        assertEquals(published, FitSections.write(Fixtures.boardsDir))
    }
}
