package com.otto.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.provider.Settings
import android.util.Log

/**
 * Haptics (P4.1, D17/D37/D38, HAPTICS.md): only the dock buttons give
 * a physical feel — Talk, centre, empty button, softkeys — each with
 * its own distinct press and a lighter release. The rail, the drawer
 * and the picker stay silent: the dock is the hardware, the rest is
 * glass. Two exceptions, both haptic-only and both outside the dock:
 * the drag-latch tick (P4.7, D90) and the alphabet-slider
 * letter-switch tick (P4.15, D108).
 *
 * One Haptics object, one play(effect) entry point; every button calls
 * it — no button vibrates directly, so the toggle and the system
 * setting are checked in exactly one place. No haptics in the Rust
 * core: the core returns which button was pressed; the shell decides
 * what it feels like.
 *
 * Rules from HAPTICS.md §3, kept here as code:
 * - No two press rows are identical (Arcadia F3): Talk 0.70 click,
 *   Centre 0.66 click, Empty 0.60 tick unset / 0.64 click set,
 *   Softkey 0.62 tick — all distinct.
 * - No envelope in the map — the envelope is retired. A click is a
 *   sharp spike: fast rise, short, fast decay.
 * - Release fires only on full release, never while sliding between
 *   buttons (Poing alpha.27) — the caller drives it from the press
 *   gesture's awaitRelease, not from a press-state boolean.
 * - Release is never louder than half its press, never below 0.15
 *   (Arcadia v0.3.2 floor): Talk 0.50 / Centre maxOf(0.66×0.50,
 *   0.15)=0.33 / Empty maxOf(press×0.50, 0.15) / Softkey 0.50.
 * - The click fires exactly as the button visually dips; the release
 *   tick as it springs back.
 * - A haptic that fails is LOGGED, never swallowed (Arcadia F1 — the
 *   missing-haptics root cause was the manifest, and the failure was
 *   swallowed silently). VIBRATE is declared from P0, gate 1 asserts it.
 *
 * The audio click (D38) is OFF by default, toggleable in Settings →
 * Haptics → Audio click; it stays silent when the phone is (the
 * click goes out on STREAM_SYSTEM, whose volume is zero in silent
 * mode) and never fires when haptics are off. P4.4 (D77): the click
 * is a REAL click, not a beep — each feel has its own matching sound
 * (ClickSounds), and the sound pairs with EVERY feel now: press,
 * release, long-press tick and long-press click each get their own.
 * P4.3 paired the sound with the press only and the release and
 * long-press were motor-only; that rule is superseded — a feel with
 * no matching sound is a feel half-told.
 *
 * P4.3: the click was a ToneGenerator pure tone, NOT AudioManager
 * .playSoundEffect(FX_KEY_CLICK). The framework gates playSoundEffect
 * on the system's Touch-sounds setting (Settings.System
 * .SOUND_EFFECTS_ENABLED) — when Touch sounds are off, the call
 * returns silently and nothing plays, so Otto's own toggle could
 * never make it work (device-proven: the click never played on
 * Robert's phone). ToneGenerator on STREAM_SYSTEM respects silent
 * mode and ignores the Touch-sounds toggle — but a pure tone IS a
 * beep, and Robert's P4.3 device verdict was exactly that: the
 * sound is a beep, it should be a realistic lifelike click. P4.4
 * replaces the ToneGenerator with ClickSounds: synthesized clicks
 * (noise snap + fast-decaying body) on STREAM_SYSTEM via AudioTrack,
 * so the silent-mode and Touch-sounds behaviour is unchanged and
 * the sound is a click at last. ToneGenerator is gone entirely.
 *
 * Two-stage press and the Android 16 envelope click
 * (BasicEnvelopeBuilder) are candidates to be proven on device
 * against the plain click before either is adopted — neither is in
 * this build.
 */
enum class HapticEffect(
    val primitive: Int,
    val scale: Float,
    /** The matching click sound for this feel (D77 — one per feel). */
    val clickSound: ClickSound,
) {
    TALK_PRESS(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.70f, ClickSound.TALK_PRESS),
    CENTRE_PRESS(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.66f, ClickSound.CENTRE_PRESS),
    EMPTY_PRESS_UNSET(VibrationEffect.Composition.PRIMITIVE_TICK, 0.60f, ClickSound.EMPTY_PRESS_UNSET),
    EMPTY_PRESS_SET(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.64f, ClickSound.EMPTY_PRESS_SET),
    SOFTKEY_PRESS(VibrationEffect.Composition.PRIMITIVE_TICK, 0.62f, ClickSound.SOFTKEY_PRESS),
    TALK_RELEASE(VibrationEffect.Composition.PRIMITIVE_TICK, 0.50f, ClickSound.TALK_RELEASE),
    CENTRE_RELEASE(VibrationEffect.Composition.PRIMITIVE_TICK, 0.33f, ClickSound.CENTRE_RELEASE),
    EMPTY_RELEASE_UNSET(VibrationEffect.Composition.PRIMITIVE_TICK, 0.30f, ClickSound.EMPTY_RELEASE_UNSET),
    EMPTY_RELEASE_SET(VibrationEffect.Composition.PRIMITIVE_TICK, 0.32f, ClickSound.EMPTY_RELEASE_SET),
    SOFTKEY_RELEASE(VibrationEffect.Composition.PRIMITIVE_TICK, 0.50f, ClickSound.SOFTKEY_RELEASE),
}

object Haptics {
    private var appContext: Context? = null

    // P5.23 (D133): the vibrate delay runs on the main looper, so a
    // delayed vibrate still fires on the thread the vibrator expects.
    private val handler = Handler(Looper.getMainLooper())

    /** Bind once, from MainActivity.onCreate — the application context only. */
    fun bind(context: Context) {
        appContext = context.applicationContext
        // P4.5 (D81): prewarm the click tracks on a background
        // thread, so the first play of each feel does not pay the
        // track-build cost — a first-use build is what put the
        // sound a beat behind the motor.
        Thread({ ClickSounds.prewarm() }, "otto-click-prewarm").start()
    }

    /** The toggle (D17, default ON) AND the system haptics setting both
     * gate every effect: OFF means no haptic anywhere, including the
     * Settings previews, and if the phone has haptics off system-wide
     * Otto stays silent even with its toggle on. One settings read
     * per play (P5.10, item 7 — see playGates). */
    private fun enabled(context: Context): Boolean = playGates(context).hapticsOn

    /**
     * P5.10 (item 7, haptics sound-sync): the gates for one play —
     * the haptics toggle, the audio click toggle, and the system
     * haptics setting — decided together from a SINGLE
     * SettingsStore.all() read. The P5.9 code read the store twice
     * per press (once in enabled(), once in audioClickOn()) and
     * fired the click after the vibrate, so the sound lagged the
     * motor by a beat. play() and playLongPress() read these gates
     * once, fire the click first, then vibrate. The remaining
     * AudioTrack output latency is device-level; the device verdict
     * settles it.
     */
    private data class PlayGates(val hapticsOn: Boolean, val clickOn: Boolean)

    private fun playGates(context: Context): PlayGates {
        val state = SettingsStore(context).all()
        val systemOn = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1,
            ) == 1
        }.getOrDefault(true)
        return PlayGates(hapticsOn = state.hapticsOn && systemOn, clickOn = state.audioClick)
    }

    /**
     * The single entry point: play [effect]. Fires the feel's own
     * matching click sound first (D77: every feel has one, press
     * and release alike) — P5.10 (item 7): the click fires BEFORE
     * the vibrate, so the sound lands on the feel instead of a beat
     * behind it — then vibrates the effect's primitive at its scale
     * (composition API, Android 10+ — the minSdk is 29, so no pre-10
     * fallback is needed).
     *
     * P4.3: the click is attempted INDEPENDENTLY of the vibrator —
     * a missing vibrator used to return early, before the click
     * code, so a phone without a vibrator never clicked either.
     *
     * P5.20 (D133): [touchDownMs] is the press's touch-down time
     * (uptimeMillis) when the caller measured it — only the
     * diagnostics test button passes one. When it is present, the
     * click-fire and vibrate-fire call times are recorded with it
     * into HapticsSyncTrace, so the screen can show the gaps live.
     * Ordinary callers pass nothing and nothing is recorded.
     *
     * P5.23 (D133 fix): the vibrate is DELAYED by the device audio
     * output latency. Robert's P5.22 re-test: the sound still sounds
     * very slightly later than the haptic, even though Otto asks for
     * the click first and the vibrate ~60 ms later — play() returns
     * after ~60 ms of stream-open cost, but the sound still has the
     * device output latency to travel, so it lands after the motor.
     * The vibrate now fires at (play returned) + latency, read from
     * ClickSounds.latencyMs — computed from the AudioManager
     * frames-per-buffer / sample-rate properties — never a
     * guessed constant. No click, no delay: haptic-only paths
     * (drag latch, letter switch) vibrate at once. The trace
     * records the ACTUAL vibrate-fire time, so the click-to-vibrate
     * gap on the diagnostics screen now shows the delay.
     */
    fun play(effect: HapticEffect, touchDownMs: Long? = null, forceClick: Boolean = false) {
        val context = appContext ?: return
        val gates = playGates(context)
        if (!gates.hapticsOn) return
        // P5.10 (item 7): the click fires before the vibrate — the
        // P5.9 code vibrated first and read the setting after, so
        // the sound started a beat behind the motor. Both decisions
        // are made up front from one settings read; vibrate and click
        // then fire back to back, and the click tracks are prewarmed
        // at bind, so the sound lands on the feel, not after it.
        // P5.20 (D133): the click-fire time is the moment Otto ASKS
        // for the click — the call time, not when the sound leaves
        // the speaker (AudioTrack output latency is device-level).
        // P5.22: the diagnostics test forces the click (forceClick)
        // even when the toggle is off, so the trace can measure it.
        var clickAt: Long? = null
        var audioLatencyMs = 0
        if (gates.clickOn || forceClick) {
            clickAt = SystemClock.uptimeMillis()
            ClickSounds.play(effect.clickSound)
            // P5.23 (D133): the moment play() returned, plus the
            // device output latency, is when the sound leaves the
            // speaker — the vibrate waits for that moment.
            val playReturnedAt = SystemClock.uptimeMillis()
            audioLatencyMs = ClickSounds.latencyMs(context, effect.clickSound)
            val vibrateAtTarget = playReturnedAt + audioLatencyMs
            val vibrateDelayMs = (vibrateAtTarget - SystemClock.uptimeMillis()).coerceAtLeast(0)
            vibrateDelayed(context, effect, vibrateDelayMs, touchDownMs, clickAt, audioLatencyMs)
            return
        }
        vibrateDelayed(context, effect, 0, touchDownMs, clickAt, audioLatencyMs)
    }

    /**
     * P5.23 (D133): the vibrate half of play(), delayed by
     * [delayMs] on the main looper. The composition and the
     * vibrator are resolved up front; the fire (and the trace
     * record, with the ACTUAL fire time) happens in the delayed
     * runnable, so a 0 delay behaves exactly like the old
     * immediate vibrate.
     */
    private fun vibrateDelayed(
        context: Context,
        effect: HapticEffect,
        delayMs: Long,
        touchDownMs: Long?,
        clickAt: Long?,
        audioLatencyMs: Int,
    ) {
        val composition = VibrationEffect.startComposition()
            .addPrimitive(effect.primitive, effect.scale)
            .compose()
        val vibrator = runCatching {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        }.getOrNull()
        // Fix-2: the explicit () -> Unit — the lambda's last expression
        // is an if whose branches return Result and Unit, so the
        // inferred type is () -> Serializable and postDelayed rejects
        // it (P5.23 fix-1 CI failure).
        val fireVibrate: () -> Unit = {
            var vibrateAt: Long? = null
            if (vibrator == null || !vibrator.hasVibrator()) {
                Log.w("Otto", "Haptics: no vibrator available for $effect")
            } else {
                // P5.20 (D133): the vibrate-fire time is the moment
                // Otto ASKS for the vibrate — the call time, not
                // when the motor physically moves (there is no
                // callback for that).
                vibrateAt = SystemClock.uptimeMillis()
                runCatching { vibrator.vibrate(composition) }.onFailure {
                    Log.w("Otto", "Haptics: vibrate failed for $effect: $it")
                }
            }
            if (touchDownMs != null) {
                HapticsSyncTrace.record(
                    context,
                    HapticsSyncSample(touchDownMs, clickAt, vibrateAt, effect, audioLatencyMs),
                )
            }
        }
        if (delayMs > 0) handler.postDelayed(fireVibrate, delayMs) else fireVibrate()
    }

    /**
     * P4.7 (D90): the drag-latch tick — a short, light tick when a
     * pinned item latches onto the finger at the start of a drag.
     * Its OWN feel, distinct from every dock feel: a single
     * PRIMITIVE_TICK at 0.40f — no dock tick uses that scale (dock
     * ticks are 0.30/0.32/0.33/0.45/0.50/0.60/0.62, and the
     * long-press doublet is a tick at 0.45 + a click at 0.85).
     * It is haptic-only: no click sound — the latch tick is not a
     * dock feel, so it takes no ClickSound (D77's
     * one-sound-per-feel rule covers the dock feels; the click
     * sounds themselves are D91's business, a later build, and are
     * not touched here). Gated by the same toggle + system setting
     * as every other haptic. The first haptic outside the dock
     * (D37 exception).
     */
    fun playDragLatch() {
        val context = appContext ?: return
        if (!enabled(context)) return
        val composition = VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.40f)
            .compose()
        val vibrator = runCatching {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        }.getOrNull()
        if (vibrator == null || !vibrator.hasVibrator()) {
            Log.w("Otto", "Haptics: no vibrator available for drag latch")
        } else {
            runCatching { vibrator.vibrate(composition) }.onFailure {
                Log.w("Otto", "Haptics: vibrate failed for drag latch: $it")
            }
        }
    }

    /**
     * P4.15 (D108): the letter-switch tick — a very light, very faint
     * tick as the letters switch while sliding the drawer alphabet
     * slider. Its OWN feel, distinct from every dock feel and from
     * the latch tick: a single PRIMITIVE_TICK at 0.35f (P5.10: raised
     * from 0.25f — Robert: "just ever so slightly stronger", still
     * very faint, still below the 0.40f latch and every dock tick) —
     * no dock
     * feel and no latch tick uses that scale (the latch is 0.40f;
     * dock ticks are 0.30/0.32/0.33/0.45/0.50/0.60/0.62). It is
     * haptic-only: no click sound, by Robert's word. Gated by the
     * same toggle + system setting as every other haptic. The
     * second haptic outside the dock (D37 exception, after D90).
     * The caller dedups: it fires once per letter switch, not on
     * every drag event for one letter.
     */
    fun playLetterSwitch() {
        val context = appContext ?: return
        if (!enabled(context)) return
        val composition = VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f)
            .compose()
        val vibrator = runCatching {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        }.getOrNull()
        if (vibrator == null || !vibrator.hasVibrator()) {
            Log.w("Otto", "Haptics: no vibrator available for letter switch")
        } else {
            runCatching { vibrator.vibrate(composition) }.onFailure {
                Log.w("Otto", "Haptics: vibrate failed for letter switch: $it")
            }
        }
    }

    /**
     * The long-press double tick (D37 — a dock action): a light tick
     * then a sharp click, 40 ms apart. Two identical ticks read as
     * one plain buzz; the tick-click doublet reads as a mechanical
     * detent — the dome-switch press-snap plus the spring-back
     * (HAPTICS.md §1). No release tick after it (HAPTICS.md §3).
     * P4.4 (D77): the doublet's two beats each get their own
     * matching click sound, 40 ms apart like the motor beats.
     */
    fun playLongPress() {
        val context = appContext ?: return
        val gates = playGates(context)
        if (!gates.hapticsOn) return
        // P5.10 (item 7): same as play() — the audio decision is made
        // before anything fires, and the first click fires BEFORE the
        // vibrate, so the doublet's first tick lands on the motor's
        // first tick. (The P4.4 code read the setting after the
        // vibrate call, so the sound lagged the feel.)
        // P5.23 (D133): the motor doublet waits for the sound the
        // same way play() does — the delay is measured from the
        // first click's play() return, and the second click stays
        // scheduled 40 ms after the first, so the doublet stays in
        // step: both beats shift together by the latency.
        var vibrateDelayMs = 0L
        if (gates.clickOn) {
            ClickSounds.play(ClickSound.LONG_TICK)
            val playReturnedAt = SystemClock.uptimeMillis()
            val audioLatencyMs = ClickSounds.latencyMs(context, ClickSound.LONG_TICK)
            vibrateDelayMs = (playReturnedAt + audioLatencyMs - SystemClock.uptimeMillis()).coerceAtLeast(0)
            ClickSounds.playDelayed(ClickSound.LONG_CLICK, 40)
        }
        val composition = VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f)
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, 40)
            .compose()
        val vibrator = runCatching {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        }.getOrNull()
        // Fix-2: the explicit () -> Unit — the lambda's last expression
        // is an if whose branches return Result and Unit, so the
        // inferred type is () -> Serializable and postDelayed rejects
        // it (P5.23 fix-1 CI failure).
        val fireVibrate: () -> Unit = {
            if (vibrator == null || !vibrator.hasVibrator()) {
                Log.w("Otto", "Haptics: no vibrator available for long-press")
            } else {
                runCatching { vibrator.vibrate(composition) }.onFailure {
                    Log.w("Otto", "Haptics: vibrate failed for long-press: $it")
                }
            }
        }
        if (vibrateDelayMs > 0) handler.postDelayed(fireVibrate, vibrateDelayMs) else fireVibrate()
        // The clicks are attempted independently of the vibrator (the
        // P4.3 rule — the old early return meant a phone without a
        // vibrator never clicked either), and the second beat stays
        // scheduled on the same 40 ms spacing as the motor's second
        // primitive, so the doublet stays in step.
    }
}
