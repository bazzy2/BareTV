package com.bazzy.baretv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * cinematic-inspired organic soundscape & UI feedback engine:
 * - Continuous, ultra-soft, non-intrusive ambient pad in both flows AND main menu
 * - Organic "liquid-air sweep" (like gliding a hand through water/air) synced to text glides
 * - Subtle cinematic-style D-pad navigation, confirm, back, and staggered card reveal cues
 * All sounds pre-rendered to SoundPool (<10ms latency, 0% CPU during animation).
 */
object AmbientSoundPlayer {
    private const val SAMPLE_RATE = 24000
    private const val PAD_DURATION_SEC = 6
    private const val PAD_SAMPLES = SAMPLE_RATE * PAD_DURATION_SEC
    private const val PAD_FLOW_VOL = 0.18f
    private const val PAD_MENU_VOL = 0.14f

    var enabled: Boolean = true
    private var initialized = false
    private var padPcm: ShortArray? = null
    private var padTrack: AudioTrack? = null
    private var currentPadVol = 0f

    private var soundPool: SoundPool? = null
    private var sfxTitleReveal = 0
    private var sfxLiquidGlide = 0
    private var sfxNavMove = 0
    private var sfxConfirm = 0
    private var sfxBack = 0
    private val sfxCardTicks = IntArray(4)

    private var lastNavTimeMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var fadeRunnable: Runnable? = null

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val sp = SoundPool.Builder()
            .setMaxStreams(8)
            .setAudioAttributes(attrs)
            .build()
        soundPool = sp

        Thread {
            padPcm = synthAmbientPad()
            val dir = File(appCtx.cacheDir, "baretv_sfx_v1").apply { mkdirs() }

            sfxTitleReveal = loadSfx(sp, dir, "reveal_v7.wav", normalizePcm(synthLiquidReveal(1.10, 1.0f), 0.34f))
            sfxLiquidGlide = loadSfx(sp, dir, "glide_v7.wav", normalizePcm(synthLiquidPush(1.05, 1.0f), 0.30f))
            sfxNavMove = loadSfx(sp, dir, "nav_v7.wav", normalizePcm(synthSoftLiquidTap(0.085, 1.0f), 0.38f))
            sfxConfirm = loadSfx(sp, dir, "confirm_v7.wav", normalizePcm(synthWarmConfirm(0.32, 1.0f), 0.42f))
            sfxBack = loadSfx(sp, dir, "back_v7.wav", normalizePcm(synthSoftBack(0.18, 1.0f), 0.36f))

            val notes = doubleArrayOf(329.63, 392.0, 493.88, 587.33)
            for (i in notes.indices) {
                sfxCardTicks[i] = loadSfx(sp, dir, "tick_v7_$i.wav", normalizePcm(synthWaterDropChime(notes[i], 0.30, 1.0f), 0.32f))
            }
        }.start()
    }

    private fun loadSfx(sp: SoundPool, dir: File, name: String, pcm: ShortArray): Int {
        val file = File(dir, name)
        if (!file.exists() || file.length() < 100L) {
            writeWav(file, pcm, SAMPLE_RATE, 2)
        }
        return sp.load(file.absolutePath, 1)
    }

    /** Keeps HDMI audio awake silently during initial black pause so cues fire at 0ms latency */
    fun primeSilentPipeline() {
        if (!enabled) return
        ensurePadRunning(0.002f, 80L)
    }

    fun startAmbientForFlow() {
        if (!enabled) return
        ensurePadRunning(PAD_FLOW_VOL, 1200L)
    }

    fun transitionAmbientToMenu() {
        if (!enabled) return
        ensurePadRunning(PAD_MENU_VOL, 900L)
    }

    private fun ensurePadRunning(targetVol: Float, fadeMs: Long) {
        val existing = padTrack
        if (existing != null && existing.playState == AudioTrack.PLAYSTATE_PLAYING) {
            animatePadVolume(existing, currentPadVol, targetVol, fadeMs, stopAfter = false)
            return
        }
        val data = padPcm
        if (data != null) {
            createAndPlayPad(data, targetVol, fadeMs)
        } else {
            Thread {
                val built = synthAmbientPad().also { padPcm = it }
                mainHandler.post { createAndPlayPad(built, targetVol, fadeMs) }
            }.start()
        }
    }

    private fun createAndPlayPad(data: ShortArray, targetVol: Float, fadeMs: Long) {
        stopPadImmediately()
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(data.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(data, 0, data.size)
            track.setLoopPoints(0, data.size / 2, -1)
            currentPadVol = 0.005f
            track.setVolume(currentPadVol)
            track.play()
            padTrack = track
            animatePadVolume(track, currentPadVol, targetVol, fadeMs, stopAfter = false)
        } catch (_: Exception) {
        }
    }

    fun playTitleRevealCue() {
        if (enabled && sfxTitleReveal != 0) soundPool?.play(sfxTitleReveal, 1f, 1f, 2, 0, 1f)
    }

    fun playGlideTransitionCue() {
        if (enabled && sfxLiquidGlide != 0) soundPool?.play(sfxLiquidGlide, 1f, 1f, 2, 0, 1f)
    }

    fun playNavMove() {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (now - lastNavTimeMs < 55L) return
        lastNavTimeMs = now
        if (sfxNavMove != 0) soundPool?.play(sfxNavMove, 1.0f, 1.0f, 1, 0, 1f)
    }

    fun playCardRevealTick(index: Int) {
        if (!enabled) return
        val id = sfxCardTicks[index.coerceIn(0, sfxCardTicks.lastIndex)]
        if (id != 0) soundPool?.play(id, 0.95f, 0.95f, 1, 0, 1f)
    }

    fun playConfirmCue() {
        if (enabled && sfxConfirm != 0) soundPool?.play(sfxConfirm, 1f, 1f, 2, 0, 1f)
    }

    fun playBackCue() {
        if (enabled && sfxBack != 0) soundPool?.play(sfxBack, 0.9f, 0.9f, 1, 0, 1f)
    }

    fun fadeOutAndStop() {
        val track = padTrack ?: return
        animatePadVolume(track, currentPadVol, 0f, 450L, stopAfter = true)
    }

    fun stopImmediately() {
        stopPadImmediately()
    }

    private fun stopPadImmediately() {
        fadeRunnable?.let { mainHandler.removeCallbacks(it) }
        fadeRunnable = null
        currentPadVol = 0f
        val t = padTrack
        padTrack = null
        if (t != null) {
            try {
                t.setVolume(0f)
                t.stop()
                t.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun animatePadVolume(
        track: AudioTrack,
        from: Float,
        to: Float,
        durationMs: Long,
        stopAfter: Boolean
    ) {
        fadeRunnable?.let { mainHandler.removeCallbacks(it) }
        val startMs = System.currentTimeMillis()
        val r = object : Runnable {
            override fun run() {
                if (padTrack !== track) return
                val elapsed = System.currentTimeMillis() - startMs
                val progress = (elapsed.toFloat() / durationMs).coerceIn(0f, 1f)
                val eased = progress * progress * (3f - 2f * progress)
                val vol = from + (to - from) * eased
                currentPadVol = vol
                try {
                    track.setVolume(vol)
                } catch (_: Exception) {
                    return
                }
                if (progress < 1f) {
                    mainHandler.postDelayed(this, 30L)
                } else if (stopAfter) {
                    stopPadImmediately()
                }
            }
        }
        fadeRunnable = r
        mainHandler.post(r)
    }

    private fun normalizePcm(pcm: ShortArray, targetPeakRatio: Float): ShortArray {
        var maxAbs = 1
        for (s in pcm) {
            val a = kotlin.math.abs(s.toInt())
            if (a > maxAbs) maxAbs = a
        }
        val scale = (32767f * targetPeakRatio) / maxAbs.toFloat()
        val out = ShortArray(pcm.size)
        for (i in pcm.indices) {
            out[i] = (pcm[i] * scale).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun writeWav(file: File, pcm: ShortArray, sampleRate: Int, channels: Int) {
        val byteRate = sampleRate * channels * 2
        val dataSize = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort((channels * 2).toShort())
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataSize)

        val pcmBytes = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) pcmBytes.putShort(s)

        FileOutputStream(file).use { fos ->
            fos.write(header.array())
            fos.write(pcmBytes.array())
        }
    }

    /** Ultra-soft warm cinematic-style ambient pad (seamless 6-second loop) */
    private fun synthAmbientPad(): ShortArray {
        val stereo = ShortArray(PAD_SAMPLES * 2)
        val freqsL = doubleArrayOf(98.0, 147.0, 196.0, 247.0, 294.0) // Gmaj9 warm deep chord
        val freqsR = doubleArrayOf(98.0, 147.33, 196.33, 247.33, 294.33)
        val amps = doubleArrayOf(0.30, 0.19, 0.15, 0.11, 0.08)
        val twoPi = 2.0 * PI
        for (i in 0 until PAD_SAMPLES) {
            val t = i.toDouble() / SAMPLE_RATE
            val breathL = 0.74 + 0.26 * sin(twoPi * (t / PAD_DURATION_SEC))
            val breathR = 0.74 + 0.26 * cos(twoPi * (t / PAD_DURATION_SEC))
            var l = 0.0
            var r = 0.0
            for (k in freqsL.indices) {
                l += sin(twoPi * freqsL[k] * t) * amps[k]
                r += sin(twoPi * freqsR[k] * t) * amps[k]
            }
            stereo[i * 2] = (l * breathL * 15500.0).toInt().coerceIn(-32767, 32767).toShort()
            stereo[i * 2 + 1] = (r * breathR * 15500.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        return stereo
    }

    /** Soft water/air bloom synced with title fade-in */
    private fun synthLiquidReveal(sec: Double, gain: Float): ShortArray {
        val n = (SAMPLE_RATE * sec).toInt()
        val out = ShortArray(n * 2)
        val rng = Random(42)
        var lp = 0.0
        var bp = 0.0
        var phase = 0.0
        val twoPi = 2.0 * PI
        for (i in 0 until n) {
            val norm = i.toDouble() / n
            val env = sin(PI * norm) * exp(-1.8 * norm)
            // Soft resonant water-air filter rising gently
            val cutoff = 220.0 + 620.0 * sin(PI * norm)
            val f = (2.0 * sin(PI * cutoff / SAMPLE_RATE)).coerceIn(0.01, 0.5)
            val q = 0.35
            val noise = rng.nextDouble() * 2.0 - 1.0
            val hp = noise - lp - q * bp
            bp += f * hp
            lp += f * bp

            // Warm harmonic undertone
            val freq = 196.0 + 98.0 * norm
            phase += twoPi * freq / SAMPLE_RATE
            val tone = sin(phase) * 0.5 + sin(phase * 1.5) * 0.25

            val sig = (bp * 0.55 + tone * 0.45) * env * gain * 26000.0
            val s = sig.toInt().coerceIn(-32767, 32767).toShort()
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }

    /** Silky, ultra-smooth organic water-glide swoosh synced to upward text glide */
    private fun synthLiquidPush(sec: Double, gain: Float): ShortArray {
        val n = (SAMPLE_RATE * sec).toInt()
        val out = ShortArray(n * 2)
        val rng = Random(108)
        var lpL = 0.0
        var bpL = 0.0
        var lpR = 0.0
        var bpR = 0.0
        var smoothL = 0.0
        var smoothR = 0.0
        var phase = 0.0
        val twoPi = 2.0 * PI

        for (i in 0 until n) {
            val norm = i.toDouble() / n
            val env = sin(PI * norm).let { it * it } * exp(-1.1 * norm)
            val sweep = sin(PI * norm)
            val cutoffL = 130.0 + 620.0 * sweep * sweep
            val cutoffR = 145.0 + 660.0 * sweep * sweep

            val fL = (2.0 * sin(PI * cutoffL / SAMPLE_RATE)).coerceIn(0.01, 0.35)
            val fR = (2.0 * sin(PI * cutoffR / SAMPLE_RATE)).coerceIn(0.01, 0.35)
            val q = 0.55 // silkier, less harsh resonance

            val nL = rng.nextDouble() * 2.0 - 1.0
            val nR = rng.nextDouble() * 2.0 - 1.0

            val hpL = nL - lpL - q * bpL
            bpL += fL * hpL
            lpL += fL * bpL

            val hpR = nR - lpR - q * bpR
            bpR += fR * hpR
            lpR += fR * bpR

            // Extra gentle 1-pole low-pass smoothing to remove any graininess
            smoothL += 0.18 * (lpL - smoothL)
            smoothR += 0.18 * (lpR - smoothR)

            val pitch = 145.0 + 185.0 * (norm * norm * (3.0 - 2.0 * norm))
            phase += twoPi * pitch / SAMPLE_RATE
            val sub = sin(phase) * 0.42

            val sL = ((smoothL * 0.58 + sub) * env * gain * 24000.0).toInt().coerceIn(-32767, 32767).toShort()
            val sR = ((smoothR * 0.58 + sub) * env * gain * 24000.0).toInt().coerceIn(-32767, 32767).toShort()
            out[i * 2] = sL
            out[i * 2 + 1] = sR
        }
        return out
    }

    /** cinematic-style ultra-soft liquid tap when moving between cards with D-pad */
    private fun synthSoftLiquidTap(sec: Double, gain: Float): ShortArray {
        val n = (SAMPLE_RATE * sec).toInt()
        val out = ShortArray(n * 2)
        val rng = Random(7)
        var lp = 0.0
        var bp = 0.0
        var phase = 0.0
        val twoPi = 2.0 * PI
        for (i in 0 until n) {
            val norm = i.toDouble() / n
            val attack = (norm / 0.12).coerceAtMost(1.0)
            val env = attack * exp(-6.5 * norm)
            // Soft water-drop pitch bend (290Hz -> 470Hz)
            val freq = 290.0 + 180.0 * norm
            phase += twoPi * freq / SAMPLE_RATE
            val drop = sin(phase) * 0.75

            // Tiny breathy air texture
            val f = (2.0 * sin(PI * (500.0 + 400.0 * norm) / SAMPLE_RATE)).coerceIn(0.01, 0.45)
            val noise = rng.nextDouble() * 2.0 - 1.0
            val hp = noise - lp - 0.4 * bp
            bp += f * hp
            lp += f * bp

            val s = ((drop + bp * 0.28) * env * gain * 22000.0).toInt().coerceIn(-32767, 32767).toShort()
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }

    /** Soft ascending water-drop chime for staggered Flow 2 cards */
    private fun synthWaterDropChime(freq: Double, sec: Double, gain: Float): ShortArray {
        val n = (SAMPLE_RATE * sec).toInt()
        val out = ShortArray(n * 2)
        val twoPi = 2.0 * PI
        var phase = 0.0
        for (i in 0 until n) {
            val norm = i.toDouble() / n
            val attack = (norm / 0.06).coerceAtMost(1.0)
            val env = attack * exp(-6.0 * norm)
            // Subtle upward liquid bend
            val fNow = freq * (0.92 + 0.08 * (norm / 0.25).coerceAtMost(1.0))
            phase += twoPi * fNow / SAMPLE_RATE
            val sig = sin(phase) * 0.8 + sin(phase * 2.0) * 0.15
            val s = (sig * env * gain * 23000.0).toInt().coerceIn(-32767, 32767).toShort()
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }

    /** Warm two-tone cinematic confirm tone */
    private fun synthWarmConfirm(sec: Double, gain: Float): ShortArray {
        val n = (SAMPLE_RATE * sec).toInt()
        val out = ShortArray(n * 2)
        val twoPi = 2.0 * PI
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            val norm = t / sec
            val attack = (norm / 0.06).coerceAtMost(1.0)
            val env = attack * exp(-5.2 * norm)
            val sig = sin(twoPi * 392.0 * t) * 0.55 + sin(twoPi * 587.33 * t) * 0.40
            val s = (sig * env * gain * 24000.0).toInt().coerceIn(-32767, 32767).toShort()
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }

    /** Soft downward liquid back sound */
    private fun synthSoftBack(sec: Double, gain: Float): ShortArray {
        val n = (SAMPLE_RATE * sec).toInt()
        val out = ShortArray(n * 2)
        val twoPi = 2.0 * PI
        var phase = 0.0
        for (i in 0 until n) {
            val norm = i.toDouble() / n
            val env = sin(PI * norm) * exp(-3.8 * norm)
            val freq = 340.0 - 130.0 * norm
            phase += twoPi * freq / SAMPLE_RATE
            val s = (sin(phase) * env * gain * 22000.0).toInt().coerceIn(-32767, 32767).toShort()
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }
}
