package com.otto.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.exp
import kotlin.math.sin

/**
 * Lifelike click sounds (P4.4, D77): the audio click is a REAL click,
 * not a beep — and each click type/feel has its own matching sound.
 *
 * Why not a beep: the P4.3 click was a ToneGenerator pure tone
 * (TONE_PROP_BEEP, 50 ms). A pure tone IS a beep — it has no snap,
 * no body, nothing mechanical about it. Robert's device verdict on
 * the P4.3 checklist was exactly that: the sound is a beep, and it
 * should be a realistic lifelike click. A click is a short noise
 * snap at the front plus a fast-decaying tonal body — a dome switch
 * press-snap and spring-back — so each sound here is synthesized
 * from those two parts, with its own frequency, length, decay and
 * snap mix per feel. No two sounds in the map are the same
 * (HAPTICS.md §3, Arcadia F3).
 *
 * Playback is a cached static AudioTrack per sound on
 * USAGE_ASSISTANCE_SONIFICATION, which routes to STREAM_SYSTEM —
 * so the click stays silent when the phone is silent, exactly like
 * the old ToneGenerator path, and it is NOT gated by the system's
 * Touch-sounds setting (the P4.3 playSoundEffect lesson). Tracks are
 * created lazily on first use and replayed with stop()+play(); a
 * static track replays its written data, so no re-write is needed.
 * Failures are logged, never swallowed (Arcadia F1).
 */

/** One click sound: the synth parameters for one feel. */
enum class ClickSound(
    /** Base frequency of the click body (Hz) — lower is deeper. */
    val freqHz: Double,
    /** Total length of the burst (ms). */
    val durationMs: Int,
    /** Decay time constant (ms) — smaller is sharper. */
    val decayMs: Double,
    /** How much of the opening snap is noise (0..1). */
    val noiseMix: Double,
    /** Peak gain (0..1). */
    val gain: Double,
) {
    /** Talk press: deep, firm — the big call key. */
    TALK_PRESS(1100.0, 16, 4.0, 0.65, 0.9),
    /** Centre press: crisp, mid — distinct from Talk. */
    CENTRE_PRESS(1700.0, 12, 3.0, 0.7, 0.85),
    /** Softkey press: light, quick — small buttons. */
    SOFTKEY_PRESS(2800.0, 7, 1.8, 0.75, 0.7),
    // P4.10 (D97): per-button release tones — the shared RELEASE
    // is gone. Each button's release follows its press pitch order
    // (Talk lowest → Centre → Softkey highest — the empty pill
    // shares Talk's tones now, P107 D17), each
    // fainter and shorter than its press, so the spring-back reads
    // as the same hardware letting go, very faint.
    /** Talk release: the big call key letting go — low, soft. */
    TALK_RELEASE(1400.0, 10, 2.5, 0.65, 0.5),
    /** Centre release: crisp, mid — above Talk, below Empty. */
    CENTRE_RELEASE(1900.0, 8, 2.0, 0.65, 0.45),
    /** Softkey release: light, quick — the highest spring-back. */
    SOFTKEY_RELEASE(3000.0, 5, 1.4, 0.65, 0.4),
    /** Long-press tick: the lightest tick — the first half of the doublet. */
    LONG_TICK(3600.0, 5, 1.2, 0.65, 0.6),
    /** Long-press click: firm, deep — the second half of the doublet. */
    LONG_CLICK(1400.0, 14, 3.5, 0.65, 0.9),
}

object ClickSounds {
    private const val SAMPLE_RATE = 44_100
    // P107 (D17): one-pole low-pass cutoff, Hz — see synthesize().
    private const val FILTER_CUTOFF_HZ = 2500.0

    // P4.5 (D80): the clicks are subtle, not loud — one master gain
    // over the per-feel gains, so the whole set quiets together.
    // 0.45 was chosen by ear against the P4.4 level (too loud on
    // device): the clicks stay audible beside the motor but never
    // louder than the feel they pair with.
    // P4.8 (D91): Robert's P4.6 verdict was "a little too loud" —
    // the clicks must be very, very low and faint, so they read as
    // a physical button, not a sound coming from the speaker. 0.15
    // is a 3x reduction from the P4.5 level (judgment value, for
    // his device verdict on the combined checklist). AUDIO ONLY:
    // the haptic feels are fine as they are and do NOT change.
    // P4.9 (D95): the 0.15 clicks are close but still read as a
    // speaker sound — the fix is TONE, not volume. Every sound in
    // the table moves up in pitch, shorter, faster-decaying, with
    // more noise snap and less tonal body: a physical detent snap
    // is a short high transient, not a sustained sine. The relative
    // order is kept (Talk deepest, Release/LONG_TICK highest) so
    // each feel stays distinct. Gains and MASTER_GAIN do NOT change.
    // P107 (D17): 0.15 -> 0.12 — slightly quieter overall (Robert's ~0.12).
    private const val MASTER_GAIN = 0.12f
    private val tracks = mutableMapOf<ClickSound, AudioTrack?>()
    private val handler = Handler(Looper.getMainLooper())

    /** Play [sound] now. */
    fun play(sound: ClickSound) {
        val track = tracks.getOrPut(sound) { createTrack(sound) } ?: return
        runCatching {
            track.stop()
            track.play()
        }.onFailure {
            Log.w("Otto", "Click sound play failed for $sound: $it")
        }
    }

    /** Build every click track up front (P4.5, D81): the first play
     * of a feel used to pay the synthesis + AudioTrack build cost,
     * which put the sound a beat behind its haptic. Warmed at bind
     * on a background thread; later plays are just stop() + play(),
     * so the sound lands on the feel, not after it. */
    fun prewarm() {
        for (sound in ClickSound.values()) {
            runCatching { tracks.getOrPut(sound) { createTrack(sound) } }
        }
    }

    /** Play [sound] after [delayMs] — the long-press doublet's second beat. */
    fun playDelayed(sound: ClickSound, delayMs: Long) {
        handler.postDelayed({ play(sound) }, delayMs)
    }

    /**
     * P5.23 (D133): the device-level output latency for [sound]'s
     * track, in ms — how long the sound takes to leave the speaker
     * once play() returns. Haptics delays the vibrate by this much
     * (from the moment play() returned) so the physical haptic lands
     * after the sound actually leaves the speaker, instead of ~60 ms
     * before it (Robert's P5.22 re-test: the sound still sounds very
     * slightly later than the haptic). 0 means no latency could be
     * read — no added delay.
     *
     * Fix-2: there is NO public latency API to read directly —
     * AudioTrack.getLatency() and AudioManager.PROPERTY_OUTPUT_LATENCY
     * do not exist in the public API 36 SDK (verified with javap
     * against android.jar; the P5.23 push-1 build guessed both and
     * failed compile). The latency is computed from the two public
     * properties instead: frames-per-buffer / sample-rate, the
     * standard output-latency estimate.
     */
    fun latencyMs(context: Context, sound: ClickSound): Int {
        val audioManager = runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull() ?: return 0
        val framesPerBuffer = audioManager
            .getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: return 0
        val sampleRate = audioManager
            .getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: return 0
        if (framesPerBuffer <= 0 || sampleRate <= 0) return 0
        return (framesPerBuffer * 1000L / sampleRate).toInt()
    }

    private fun createTrack(sound: ClickSound): AudioTrack? {
        val pcm = synthesize(sound)
        return runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size)
                .build()
                .also { track -> track.write(pcm, 0, pcm.size) }
        }.onFailure {
            Log.w("Otto", "Click sound track failed for $sound: $it")
        }.getOrNull()
    }

    /**
     * Synthesize one click: a sine body at [sound].freqHz with an
     * exponential decay, plus a noise snap in the first ~1.5 ms —
     * the mechanical "snap" a pure tone has none of. The noise is
     * deterministic per sound (seeded by ordinal), so the same feel
     * always sounds the same.
     */
    private fun synthesize(sound: ClickSound): ByteArray {
        val frames = (sound.durationMs * SAMPLE_RATE / 1000.0).toInt().coerceAtLeast(1)
        val random = java.util.Random(1234L + sound.ordinal)
        val shorts = ShortArray(frames)
        // P107 (D17): one-pole low-pass — dulls the highs so the click reads as
        // plastic/hardware, not a speaker pop. The noise snap is full-band white
        // noise and is dulled most; the sine bodies (1100–3000 Hz) pass mostly
        // through, the softkey body (2800 Hz) slightly attenuated — desirable.
        // alpha is computed once per call, not per sample (exp per sample
        // would be wasteful); filtered carries the state across the loop.
        val alpha = 1.0 - exp(-2.0 * Math.PI * FILTER_CUTOFF_HZ / SAMPLE_RATE)
        var filtered = 0.0
        for (i in 0 until frames) {
            val tMs = i * 1000.0 / SAMPLE_RATE
            val env = exp(-tMs / sound.decayMs)
            val body = sin(2.0 * Math.PI * sound.freqHz * i / SAMPLE_RATE) * env
            // The snap: noise only in the first ~1.5 ms, decaying fast.
            val snapEnv = if (tMs < 1.5) exp(-tMs / 0.5) else 0.0
            val noise = (random.nextDouble() * 2.0 - 1.0) * snapEnv
            // P4.5 (D80): the master gain — the whole set is subtle.
            val mixed = body * (1.0 - sound.noiseMix * 0.5) + noise * sound.noiseMix
            filtered += alpha * (mixed - filtered)
            val sample = filtered * sound.gain * MASTER_GAIN
            shorts[i] = (sample.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
        }
        val bytes = ByteArray(frames * 2)
        for (i in shorts.indices) {
            bytes[i * 2] = (shorts[i].toInt() and 0xFF).toByte()
            bytes[i * 2 + 1] = ((shorts[i].toInt() shr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
