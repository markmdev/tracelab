package com.tracelab.app.platform

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.tracelab.app.session.Cue
import java.util.EnumMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

class Tones {
    private val player: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-tones").apply { isDaemon = true } }
    private val tracks = EnumMap<Cue, AudioTrack>(Cue::class.java)
    @Volatile private var broken = false

    fun play(cue: Cue) {
        if (broken) return
        if (player.isShutdown) return
        try {
            player.execute { sound(cue) }
        } catch (e: RejectedExecutionException) {
            Log.w(TAG, "audio cue dropped after shutdown")
        }
    }

    private fun sound(cue: Cue) {
        try {
            val track = tracks.getOrPut(cue) { build(Synth.pcm(cue)) }
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
            track.reloadStaticData()
            track.play()
        } catch (e: Exception) {
            broken = true
            Log.w(TAG, "audio cues off: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun build(pcm: ShortArray): AudioTrack {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Synth.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack did not initialise" }
        track.write(pcm, 0, pcm.size)
        return track
    }

    fun release() {
        player.execute {
            tracks.values.forEach { it.release() }
            tracks.clear()
        }
        player.shutdown()
    }

    private companion object {
        const val TAG = "TRACELAB"
    }
}

object Synth {
    const val RATE = 44_100

    private class Partial(val startMs: Double, val hz: Double, val lengthMs: Double, val gain: Double, val decayMs: Double, val attackMs: Double = 2.0)

    fun pcm(cue: Cue): ShortArray = render(
        when (cue) {
            Cue.CLEAR -> listOf(Partial(0.0, 1318.5, 60.0, 0.34, 18.0), Partial(0.0, 2637.0, 40.0, 0.10, 10.0), Partial(55.0, 1975.5, 110.0, 0.30, 34.0), Partial(55.0, 3951.0, 60.0, 0.06, 14.0))
            Cue.REJECT -> listOf(Partial(0.0, 146.8, 260.0, 0.30, 120.0, 12.0), Partial(0.0, 220.0, 220.0, 0.16, 90.0, 12.0), Partial(0.0, 293.7, 160.0, 0.06, 50.0, 12.0))
            Cue.SAVED -> listOf(Partial(0.0, 987.8, 50.0, 0.26, 16.0), Partial(70.0, 1318.5, 50.0, 0.26, 16.0), Partial(140.0, 1975.5, 140.0, 0.28, 45.0))
        },
    )

    private fun render(partials: List<Partial>): ShortArray {
        val totalMs = partials.maxOf { it.startMs + it.lengthMs } + 10.0
        val out = DoubleArray((totalMs * RATE / 1000).toInt())
        for (p in partials) {
            val first = (p.startMs * RATE / 1000).toInt()
            val n = (p.lengthMs * RATE / 1000).toInt()
            for (k in 0 until min(n, out.size - first)) {
                val tMs = k * 1000.0 / RATE
                val attack = min(1.0, tMs / p.attackMs)
                val release = min(1.0, (p.lengthMs - tMs) / 4.0)
                out[first + k] += p.gain * attack * release * exp(-tMs / p.decayMs) * sin(2 * PI * p.hz * k / RATE)
            }
        }
        return ShortArray(out.size) { i -> (out[i].coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort() }
    }
}
