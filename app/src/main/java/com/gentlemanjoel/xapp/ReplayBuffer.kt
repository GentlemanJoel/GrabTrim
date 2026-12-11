package com.gentlemanjoel.xapp

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer

/**
 * In-memory ring of encoded video and audio samples (the replay buffer).
 * Samples are only kept while the gate is open (another app on screen). When the gate reopens,
 * recording resumes at the next keyframe and the time gap is closed up, so clips never freeze.
 */
class ReplayBuffer(private val windowUs: Long = 70_000_000L) {
    class Sample(val data: ByteArray, val ptsUs: Long, val key: Boolean, val seq: Long)
    class Result(val ok: Boolean, val message: String, val durationMs: Long = 0L)
    private class Snap(
        val video: List<Sample>, val audio: List<Sample>,
        val vf: MediaFormat?, val af: MediaFormat?, val offset: Long
    )

    private val lock = Any()
    private val video = ArrayDeque<Sample>()
    private val audio = ArrayDeque<Sample>()
    private var seq = 0L
    private var gen = 0
    private var videoFormat: MediaFormat? = null
    @Volatile var audioFormat: MediaFormat? = null

    private var gateWasOpen = true
    private var awaitingKey = true
    private var gapOffsetUs = 0L
    private var lastRealVideoUs = -1L
    private var lastVideoPts = Long.MIN_VALUE
    private var lastAudioPts = Long.MIN_VALUE

    /** Added to audio and tap times when the audio clock and the video clock differ. */
    @Volatile var clockShiftUs = 0L
    var onNeedKeyFrame: (() -> Unit)? = null

    @Volatile var videoFramesIn = 0L
        private set
    @Volatile var keyFramesIn = 0L
        private set
    @Volatile var audioChunksIn = 0L
        private set
    @Volatile var lastVideoAtMs = 0L
        private set
    @Volatile var lastKeyAtMs = 0L
        private set

    /** Starts a fresh buffer for a new encoder. Samples from older encoders are ignored. */
    fun reset(newGen: Int) {
        synchronized(lock) {
            gen = newGen
            video.clear()
            audio.clear()
            videoFormat = null
            awaitingKey = true
            lastRealVideoUs = -1L
            lastVideoPts = Long.MIN_VALUE
            lastAudioPts = Long.MIN_VALUE
        }
    }

    fun clearAll() {
        synchronized(lock) {
            video.clear()
            audio.clear()
            awaitingKey = true
            lastRealVideoUs = -1L
            lastVideoPts = Long.MIN_VALUE
            lastAudioPts = Long.MIN_VALUE
        }
    }

    fun setVideoFormat(f: MediaFormat, fromGen: Int) {
        synchronized(lock) { if (fromGen == gen) videoFormat = f }
    }

    fun offerVideo(data: ByteArray, realPtsUs: Long, key: Boolean, gateOpen: Boolean, fromGen: Int) {
        var askKey = false
        synchronized(lock) {
            if (fromGen != gen) return@synchronized
            videoFramesIn++
            val nowMs = SystemClock.elapsedRealtime()
            lastVideoAtMs = nowMs
            if (key) {
                keyFramesIn++
                lastKeyAtMs = nowMs
            }
            if (!gateOpen) {
                gateWasOpen = false
                return@synchronized
            }
            if (!gateWasOpen) {
                gateWasOpen = true
                awaitingKey = true
                askKey = !key
            }
            if (awaitingKey) {
                if (!key) return@synchronized
                awaitingKey = false
                if (lastRealVideoUs >= 0 && realPtsUs - lastRealVideoUs > 100_000L) {
                    gapOffsetUs += realPtsUs - lastRealVideoUs - 33_333L
                }
            }
            val pts = realPtsUs - gapOffsetUs
            if (pts <= lastVideoPts) return@synchronized
            lastVideoPts = pts
            lastRealVideoUs = realPtsUs
            video.addLast(Sample(data, pts, key, seq++))
            while (video.size > 1 && pts - video.first().ptsUs > windowUs) video.removeFirst()
            while (video.size > 1 && !video.first().key) video.removeFirst()
        }
        if (askKey) onNeedKeyFrame?.invoke()
    }

    fun offerAudio(data: ByteArray, realPtsUs: Long) {
        synchronized(lock) {
            audioChunksIn++
            if (!gateWasOpen || awaitingKey) return@synchronized
            val pts = realPtsUs + clockShiftUs - gapOffsetUs
            if (pts <= lastAudioPts) return@synchronized
            lastAudioPts = pts
            audio.addLast(Sample(data, pts, false, seq++))
            while (audio.size > 1 && pts - audio.first().ptsUs > windowUs) audio.removeFirst()
        }
    }

    fun bufferedMs(): Long = synchronized(lock) {
        if (video.size < 2) 0L else (video.last().ptsUs - video.first().ptsUs) / 1000
    }

    /**
     * Writes up to [seconds] seconds that end where GRAB was first touched ([pressRealUs]).
     * The clip starts on a keyframe, so it can be slightly longer than asked.
     */
    fun save(seconds: Int, pressRealUs: Long, out: File): Result {
        val s = synchronized(lock) { Snap(video.toList(), audio.toList(), videoFormat, audioFormat, gapOffsetUs) }
        val vf = s.vf
        if (vf == null || s.video.size < 2) {
            return Result(
                false,
                if (videoFramesIn == 0L) "No video frames yet" else "Buffer is empty, play the video for a few seconds"
            )
        }
        val newest = s.video.last().ptsUs
        val pressPts = pressRealUs + clockShiftUs - s.offset - 150_000L
        val endPts = minOf(newest, pressPts).coerceAtLeast(s.video.first().ptsUs)
        val target = endPts - seconds * 1_000_000L
        val keys = s.video.filter { it.key && it.ptsUs < endPts }
        if (keys.isEmpty()) return Result(false, "No keyframe yet, try again in a second")
        val start = (keys.lastOrNull { it.ptsUs <= target } ?: keys.first()).ptsUs
        val vSel = s.video.filter { it.ptsUs in start..endPts }
        val af = s.af
        val aSel = if (af == null) emptyList() else s.audio.filter { it.ptsUs in start..endPts }
        if (vSel.size < 2) return Result(false, "Clip too short, try again")

        out.parentFile?.mkdirs()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val vt = muxer.addTrack(vf)
            val at = if (af != null && aSel.isNotEmpty()) muxer.addTrack(af) else -1
            muxer.start()
            val info = MediaCodec.BufferInfo()
            var i = 0
            var j = 0
            while (i < vSel.size || (at >= 0 && j < aSel.size)) {
                val useVideo = at < 0 || j >= aSel.size || (i < vSel.size && vSel[i].seq <= aSel[j].seq)
                val smp = if (useVideo) vSel[i++] else aSel[j++]
                info.set(0, smp.data.size, smp.ptsUs - start, if (smp.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(if (useVideo) vt else at, ByteBuffer.wrap(smp.data), info)
            }
            muxer.stop()
            return Result(true, "ok", (endPts - start) / 1000)
        } catch (e: Exception) {
            DLog.e("Saving clip failed", e)
            out.delete()
            return Result(false, "Save failed: ${e.javaClass.simpleName}")
        } finally {
            try { muxer.release() } catch (_: Exception) {}
        }
    }
}
