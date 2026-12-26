package lyrics.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * The Stereo Enhancer and Headphone sound as the built-in player hears them:
 * what is asked for, for every player there is (a crossfade's second one too),
 * and what the page's meter reads. Set from the settings; safe from any thread.
 */
object FxSound {
    /** What is wanted; null and "off" leave the sound exactly as it is. */
    internal class Want(val state: FxState?, val space: String) {
        val on get() = state != null || space != "off"
    }

    @Volatile internal var want = Want(null, "off")
        private set
    @Volatile private var asked = FxState()
    @Volatile private var askedSpace = "off"

    /** Headphones or earphones are what is heard on: Speakers is held off there. */
    @Volatile var onHeadphones = false
        set(v) { if (field != v) { field = v; push() } }

    /** The meter of the player heard, or null while the enhancer is not at work. */
    @Volatile var meter: (() -> FxMeter)? = null
        internal set

    fun set(state: FxState, space: String) {
        asked = state
        askedSpace = space.takeIf { it in SPACES } ?: "off"
        push()
    }

    private fun push() {
        val s = asked.takeIf { it.on }?.let { if (onHeadphones) it.copy(speakers = 0.0) else it }
        want = Want(s, askedSpace)
    }

    @Volatile private var kept: Hrir? = null
    internal fun hrir(ctx: Context): Hrir? = kept ?: runCatching {
        ctx.resources.openRawResource(R.raw.kemar_crossfeed_48k).use { Hrir.of(it.readBytes()) }
    }.onFailure { android.util.Log.w("MildFx", "no spatial sound: $it") }.getOrNull()?.also { kept = it }
}

/**
 * One stream through the chain. As many frames come out as went in and each in
 * its place, so the player's clock and a gapless join stay exact: the chain's
 * delay is only frames held back until the ones after them are in, or the end.
 */
internal class FxStream(private val rate: Int, private val hrir: () -> Hrir?) {
    private var chain: Chain? = null
    private var mine: FxSound.Want? = null
    /** 0 the song as it is .. 1 the chain, and which way it is going. */
    private var wet = 0.0
    private var goal = 0.0
    private val step = 1.0 / max(1.0, 0.03 * rate)

    private val inL = DoubleArray(BLOCK); private val inR = DoubleArray(BLOCK)
    private var inN = 0
    private val dryL = DoubleArray(LOOK + BLOCK); private val dryR = DoubleArray(LOOK + BLOCK)
    /** Frames still to come out of the chain that were never heard: its first ones, or the replayed. */
    private var skip = 0
    /** What went in lately, for carrying the sound over a gapless join. */
    private var past = FloatArray(0)
    private var pastAt = 0L

    var outL = DoubleArray(4 * BLOCK); private set
    var outR = DoubleArray(4 * BLOCK); private set
    var outN = 0; private set

    /** Whether the song passes untouched, given what is wanted now. */
    fun idle(want: FxSound.Want) = chain == null && !want.on

    fun take() { outN = 0 }

    private fun put(l: Double, r: Double) {
        if (outN == outL.size) { outL = outL.copyOf(outN * 2); outR = outR.copyOf(outN * 2) }
        outL[outN] = l; outR[outN++] = r
    }

    private fun start(want: FxSound.Want, at: Double) {
        chain = Chain(rate, if (want.space == "spatial") hrir() else null).also { it.set(want.state ?: FxState(), want.space, now = true) }
        mine = want; wet = at; goal = 1.0; inN = 0; skip = LOOK
        dryL.fill(0.0); dryR.fill(0.0)
    }

    private fun steer(want: FxSound.Want) {
        if (want === mine) return
        val c = chain
        when {
            c == null -> if (want.on) start(want, 0.0)
            !want.on -> { goal = 0.0; mine = want }
            // The spatial responses are read only once they are asked for.
            want.space == "spatial" && !c.placed -> { goal = 0.0; if (wet <= 0.0) { rest(); start(want, 0.0) } }
            else -> { goal = 1.0; c.set(want.state ?: FxState(), want.space); mine = want }
        }
    }

    fun feed(l: Double, r: Double, want: FxSound.Want) {
        if (chain == null) { if (inN == 0) steer(want); if (chain == null) { put(l, r); return } }
        remember(l, r)
        inL[inN] = l; inR[inN++] = r
        if (inN == BLOCK) { inN = 0; steer(want); run() }
    }

    private fun remember(l: Double, r: Double) {
        if (past.isEmpty()) past = FloatArray(2 * (2.6 * rate).toInt())
        val i = (pastAt * 2 % past.size).toInt()
        past[i] = l.toFloat(); past[i + 1] = r.toFloat()
        pastAt++
    }

    /** A whole block through the chain, mixed with the song as it was at the same frames. */
    private fun run() {
        val c = chain ?: return
        System.arraycopy(dryL, BLOCK, dryL, 0, LOOK); System.arraycopy(dryR, BLOCK, dryR, 0, LOOK)
        System.arraycopy(inL, 0, dryL, LOOK, BLOCK); System.arraycopy(inR, 0, dryR, LOOK, BLOCK)
        c.block(inL, inR)
        for (i in 0 until BLOCK) {
            if (skip > 0) { skip--; continue }
            if (wet < goal) wet = min(goal, wet + step) else if (wet > goal) wet = max(goal, wet - step)
            put(dryL[i] * (1 - wet) + inL[i] * wet, dryR[i] * (1 - wet) + inR[i] * wet)
        }
        if (goal == 0.0 && wet == 0.0) rest()
    }

    /** Off, and faded out: what is held comes out as it is, and the song passes from here. */
    private fun rest() {
        for (i in BLOCK until BLOCK + LOOK) if (skip > 0) skip-- else put(dryL[i], dryR[i])
        for (i in 0 until inN) put(inL[i], inR[i])
        inN = 0; chain = null; mine = null; past = FloatArray(0); pastAt = 0
    }

    /** The end: every frame still held comes out. */
    fun end() {
        if (chain == null) return
        val held = inN + LOOK - skip
        val upTo = outN + held
        while (outN < upTo) {
            for (i in inN until BLOCK) { inL[i] = 0.0; inR[i] = 0.0 }
            inN = 0
            val was = goal
            if (goal == 0.0) goal = wet                     // stay in the chain for the last frames
            run()
            goal = was
        }
        outN = upTo
        inN = 0
    }

    /**
     * Ready for the stream after this one. [joined]: it goes straight on from
     * the last (a gapless join), so the chain goes on as if nothing had been
     * between them -- run again over the last seconds that went in.
     */
    fun flush(joined: Boolean, want: FxSound.Want) {
        outN = 0
        val was = past; val n = min(pastAt, (past.size / 2).toLong()).toInt(); val from = pastAt - n
        val on = chain != null
        chain = null; mine = null; inN = 0; pastAt = 0; past = FloatArray(0)
        if (!on || !want.on) { if (want.on) start(want, 1.0); return }
        start(want, 1.0)
        if (!joined) return
        // A room rings for its whole length; everything else has settled in a fifth of a second.
        val back = if ((want.state?.room ?: "off") == "off") min(n, rate / 5) else n
        skip = LOOK + back
        for (k in 0 until back) {
            val i = ((from + n - back + k) * 2 % was.size).toInt()
            feed(was[i].toDouble(), was[i + 1].toDouble(), want)
        }
        outN = 0
    }

    fun meter(): FxMeter? = chain?.read()
}

/** [FxSound] in the player's own chain, on 16-bit stereo (a mono file is made both sides). */
@UnstableApi
internal class FxProcessor(private val hrir: () -> Hrir?) : BaseAudioProcessor() {
    private var stream: FxStream? = null
    private var rate = 0
    private var ended = false
    private var tail = false

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT || f.channelCount !in 1..2) return AudioProcessor.AudioFormat.NOT_SET
        return AudioProcessor.AudioFormat(f.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun queueInput(input: ByteBuffer) {
        val mono = inputAudioFormat.channelCount == 1
        val frames = input.remaining() / if (mono) 2 else 4
        if (frames == 0) return                         // media3 asks with an empty buffer too
        val s = stream
        val want = FxSound.want
        if (s == null || s.idle(want)) {
            FxSound.meter = FxSound.meter.takeIf { it !== reader }
            val out = replaceOutputBuffer(frames * 4)
            if (!mono) out.put(input) else for (i in 0 until frames) { val v = input.short; out.putShort(v); out.putShort(v) }
            out.flip()
            return
        }
        s.take()
        for (i in 0 until frames) {
            val l = input.short / 32768.0
            s.feed(l, if (mono) l else input.short / 32768.0, want)
        }
        if (FxSound.meter == null) FxSound.meter = reader
        give(s)
    }

    private val reader: () -> FxMeter = { stream?.meter() ?: FxMeter(FloatArray(0), 1f, false, 0f) }

    private fun give(s: FxStream) {
        val out = replaceOutputBuffer(s.outN * 4)
        for (i in 0 until s.outN) { out.putShort(pcm(s.outL[i])); out.putShort(pcm(s.outR[i])) }
        out.flip()
    }

    private fun pcm(v: Double) = Math.rint(v * 32768).coerceIn(-32768.0, 32767.0).toInt().toShort()

    // Said on every round once the step before this one has ended (an MP3's padding is trimmed there).
    override fun onQueueEndOfStream() { if (!ended) { ended = true; tail = true } }

    // What is held comes out once everything before it has been taken.
    override fun getOutput(): ByteBuffer {
        if (tail && super.isEnded()) { tail = false; stream?.let { it.take(); it.end(); give(it) } }
        return super.getOutput()
    }

    override fun isEnded() = super.isEnded() && !tail

    override fun onFlush() {
        val now = inputAudioFormat.sampleRate
        if (stream == null || now != rate) { rate = now; stream = if (now > 0) FxStream(now, hrir) else null; stream?.flush(false, FxSound.want) }
        else stream?.flush(joined = ended, FxSound.want)
        ended = false; tail = false
    }

    override fun onReset() {
        stream = null; rate = 0; ended = false; tail = false
        FxSound.meter = FxSound.meter.takeIf { it !== reader }
    }
}
