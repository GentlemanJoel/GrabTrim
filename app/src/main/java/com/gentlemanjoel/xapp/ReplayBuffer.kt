package com.gentlemanjoel.xapp

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** In-memory ring of encoded audio/video samples. Newest samples win; old ones are dropped. */
class ReplayBuffer(private val windowUs: Long = 75_000_000L) {
    class Sample(val data: ByteArray, val ptsUs: Long, val flags: Int, val video: Boolean)

    private val lock = Any()
    private val samples = ArrayDeque<Sample>()
    @Volatile var videoFormat: MediaFormat? = null
    @Volatile var audioFormat: MediaFormat? = null

    fun add(s: Sample) {
        synchronized(lock) {
            samples.addLast(s)
            val newest = s.ptsUs
            while (samples.isNotEmpty() && newest - samples.first().ptsUs > windowUs) samples.removeFirst()
        }
    }

    fun clear() = synchronized(lock) { samples.clear() }

    /**
     * Writes the last [seconds] seconds to [out]. The clip starts at the last video keyframe at or
     * before the cutoff, so it can be a little longer than asked. [endCutUs] is trimmed off the end.
     */
    fun save(seconds: Int, out: File, endCutUs: Long = 400_000L): Boolean {
        val snap: List<Sample> = synchronized(lock) { samples.toList() }
        val vFormat = videoFormat ?: return false
        if (snap.isEmpty()) return false
        val endUs = snap.maxOf { it.ptsUs } - endCutUs
        val cutoff = endUs - seconds * 1_000_000L
        val keys = snap.filter { it.video && (it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 }
        if (keys.isEmpty()) return false
        val startUs = keys.lastOrNull { it.ptsUs <= cutoff }?.ptsUs ?: keys.minOf { it.ptsUs }
        val chosen = snap.filter { it.ptsUs in startUs..endUs }.sortedBy { it.ptsUs }
        if (chosen.none { it.video }) return false

        out.parentFile?.mkdirs()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val aFormat = audioFormat
        val vTrack = muxer.addTrack(vFormat)
        val aTrack = if (aFormat != null && chosen.any { !it.video }) muxer.addTrack(aFormat) else -1
        muxer.start()
        val info = MediaCodec.BufferInfo()
        try {
            for (s in chosen) {
                if (!s.video && aTrack < 0) continue
                info.set(0, s.data.size, s.ptsUs - startUs, s.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(if (s.video) vTrack else aTrack, ByteBuffer.wrap(s.data), info)
            }
        } finally {
            try { muxer.stop() } catch (_: Exception) {}
            muxer.release()
        }
        return true
    }
}
