package com.gentlemanjoel.xapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.SystemClock
import android.view.Surface

/** Captures the screen + playback audio into a [ReplayBuffer] using hardware encoders. */
class Recorder(
    private val ctx: Context,
    private val projection: MediaProjection,
    val buffer: ReplayBuffer
) {
    private class VideoPipe(val enc: MediaCodec, val surface: Surface) {
        @Volatile var stopped = false
    }

    private var vd: VirtualDisplay? = null
    private var pipe: VideoPipe? = null
    private var dpi = 320
    @Volatile private var running = false
    private var audioThread: Thread? = null

    fun start(screenW: Int, screenH: Int, densityDpi: Int) {
        running = true
        dpi = densityDpi
        val (w, h) = fit(screenW, screenH)
        val p = newVideoPipe(w, h)
        pipe = p
        vd = projection.createVirtualDisplay(
            "GrabTrim", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, p.surface, null, null
        )
        startDrain(p)
        startAudio()
    }

    /** Called when the captured content changes size (rotation). Buffer restarts. */
    fun resize(screenW: Int, screenH: Int) {
        if (!running) return
        val (w, h) = fit(screenW, screenH)
        val old = pipe
        val p = newVideoPipe(w, h)
        buffer.clear()
        pipe = p
        try {
            vd?.resize(w, h, dpi)
            vd?.surface = p.surface
        } catch (_: Exception) {}
        startDrain(p)
        old?.let { releasePipe(it) }
    }

    fun stop() {
        running = false
        try { vd?.release() } catch (_: Exception) {}
        vd = null
        pipe?.let { releasePipe(it) }
        pipe = null
        audioThread?.interrupt()
        audioThread = null
    }

    private fun fit(w: Int, h: Int): Pair<Int, Int> {
        val longSide = maxOf(w, h)
        val scale = if (longSide > 1600) 1600f / longSide else 1f
        val ew = ((w * scale).toInt() / 2) * 2
        val eh = ((h * scale).toInt() / 2) * 2
        return ew to eh
    }

    private fun newVideoPipe(w: Int, h: Int): VideoPipe {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()
        return VideoPipe(enc, surface)
    }

    private fun releasePipe(p: VideoPipe) {
        p.stopped = true
        Thread {
            try { Thread.sleep(150) } catch (_: Exception) {}
            try { p.enc.stop() } catch (_: Exception) {}
            try { p.enc.release() } catch (_: Exception) {}
            try { p.surface.release() } catch (_: Exception) {}
        }.start()
    }

    private fun startDrain(p: VideoPipe) {
        Thread {
            val info = MediaCodec.BufferInfo()
            try {
                while (!p.stopped) {
                    val i = p.enc.dequeueOutputBuffer(info, 10_000)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        buffer.videoFormat = p.enc.outputFormat
                    } else if (i >= 0) {
                        val buf = p.enc.getOutputBuffer(i)
                        if (buf != null && info.size > 0 &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            val arr = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.get(arr)
                            buffer.add(ReplayBuffer.Sample(arr, info.presentationTimeUs, info.flags, true))
                        }
                        p.enc.releaseOutputBuffer(i, false)
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun startAudio() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        audioThread = Thread {
            val sampleRate = 44100
            var rec: AudioRecord? = null
            var enc: MediaCodec? = null
            try {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val af = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                rec = AudioRecord.Builder()
                    .setAudioFormat(af)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .setBufferSizeInBytes(minBuf * 4)
                    .build()
                if (rec.state != AudioRecord.STATE_INITIALIZED) return@Thread

                val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                rec.startRecording()

                val pcm = ByteArray(4096)
                val info = MediaCodec.BufferInfo()
                var framesWritten = 0L
                var baseUs = -1L
                while (running && !Thread.currentThread().isInterrupted) {
                    val n = rec.read(pcm, 0, pcm.size)
                    if (n <= 0) continue
                    if (baseUs < 0) baseUs = System.nanoTime() / 1000 - (n / 4) * 1_000_000L / sampleRate
                    val inIdx = enc.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val ib = enc.getInputBuffer(inIdx)!!
                        ib.clear()
                        ib.put(pcm, 0, n)
                        val pts = baseUs + framesWritten * 1_000_000L / sampleRate
                        enc.queueInputBuffer(inIdx, 0, n, pts, 0)
                        framesWritten += n / 4
                    }
                    while (true) {
                        val oi = enc.dequeueOutputBuffer(info, 0)
                        if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            buffer.audioFormat = enc.outputFormat
                        } else if (oi >= 0) {
                            val ob = enc.getOutputBuffer(oi)
                            if (ob != null && info.size > 0 &&
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                            ) {
                                val arr = ByteArray(info.size)
                                ob.position(info.offset)
                                ob.limit(info.offset + info.size)
                                ob.get(arr)
                                buffer.add(ReplayBuffer.Sample(arr, info.presentationTimeUs, 0, false))
                            }
                            enc.releaseOutputBuffer(oi, false)
                        } else break
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                try { rec?.release() } catch (_: Exception) {}
                try { enc?.stop() } catch (_: Exception) {}
                try { enc?.release() } catch (_: Exception) {}
            }
        }.also { it.start() }
    }

    @Suppress("unused")
    private fun now() = SystemClock.elapsedRealtime()
}
