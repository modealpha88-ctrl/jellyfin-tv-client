package org.phoenicx.nova.player

import org.junit.Assert.*
import org.junit.Test

class AudioSyncTest {
    @Test fun rendererChangesOnlyVideoSchedulingAndReadsLiveSettings() {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val type = androidx.media3.exoplayer.Renderer::class.java
        val delegate = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            calls += method.name to args.orEmpty().toList()
            if (method.returnType == Long::class.javaPrimitiveType) 123L else null
        } as androidx.media3.exoplayer.Renderer
        var timing = AudioSync()
        val video = TimedVideoRenderer(delegate, null) { timing }
        video.render(1_000_000L, 42L)
        timing = timing.step(-1)
        video.render(1_000_000L, 43L)
        assertEquals(123L, video.getDurationToProgressUs(1_000_000L, 44L))
        video.resetPosition(2_000_000L, false)
        timing = timing.reset().step(1)
        video.render(2_000_000L, 45L)
        assertEquals(listOf("render", "render", "getDurationToProgressUs", "resetPosition", "render"), calls.map { it.first })
        assertEquals(listOf(1_000_000L, 950_000L, 950_000L, 2_000_000L, 2_050_000L), calls.map { it.second[0] })
        assertEquals(listOf(42L, 43L, 44L, false, 45L), calls.map { it.second[1] })
    }

    @Test fun directionStepsAndLimits() {
        val zero = AudioSync()
        assertEquals(0, zero.ms)
        assertEquals(950_000L, zero.step(-1).videoTime(1_000_000L))
        assertEquals(1_050_000L, zero.step(1).videoTime(1_000_000L))
        for (direction in listOf(-1, 1)) {
            var value = zero
            repeat(110) { value = value.step(direction) }
            assertEquals(direction * 5000, value.ms)
            assertEquals(0, value.reset().ms)
        }
    }

    @Test fun discontinuitiesAndLongPlaybackHaveNoAccumulatedCorrection() {
        val sync = AudioSync(-250)
        for (pos in listOf(0L, 35_000_000, 35_000_000, 12_000_000, 9_000_000_000, 0)) {
            assertEquals(pos - 250_000, sync.videoTime(pos))
            assertEquals(pos, sync.reset().videoTime(pos))
        }
    }

    @Test fun decodedModesExcludeEncodedOutput() {
        assertFalse(AudioSync().useOffload)
        val direct = AudioSync(offload = true)
        assertTrue(direct.useOffload)
        for (config in listOf(direct.copy(stereo = true), direct.copy(software = true), direct.copy(pass = false))) {
            assertFalse(config.useOffload)
            assertFalse(config.encoded)
        }
    }
}
