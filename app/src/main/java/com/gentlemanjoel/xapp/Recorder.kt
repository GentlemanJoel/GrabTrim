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
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import kotlin.math.abs

/** Captures the screen and playback audio into a [ReplayBuffer] with hardware encoders. */
class Recorder(
    private val ctx: Context,
    private val projection: MediaProjection,
    val buffer: ReplayBuffer
) {
    private class Pipe(
        val enc: MediaCodec, val surface: Surface,
        val w: Int, val h: Int, val gen: Int, val name: String
    ) {
        @Volatile var stopped = false
        val startedAt: Long = SystemClock.elapsedRealtime()
    }

    private val main = Handler(Looper.getMainLooper())
    private var vd: VirtualDisplay? = null
    private var pipe: Pipe? = null
    private var gen = 0
    private var dpi = 320
    private var contentW = 0
    private var contentH = 0
    private var longSide = 1600
    private var restarts = 0
    @Volatile private var audioRec: AudioRecord? = null

    @Volatile var running = false
        private set
    @Volatile var contentVisible = true
    @Volatile var lastError: String? = null
    @Volatile var audioState = "starting"
    val sizeText: String get() = pipe?.let { "${it.w}x${it.h}" } ?: "none"

    /** Frames are kept only while another app is showing. */
    fun gateOpen(): Boolean = contentVisible && !AppState.inFront

    fun start(cw: Int, ch: Int, densityDpi: Int) {
        running = true
        dpi = densityDpi
        contentW = cw
        contentH = ch
        buffer.onNeedKeyFrame = { requestKeyFrame() }
        val p = newPipe()
        pipe = p
        vd = projection.createVirtualDisplay(
            "GrabTrim", p.w, p.h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, p.surface, null, null
        )
        DLog.i("Virtual display created ${p.w}x${p.h} dpi $dpi")
        startDrain(p)
        startAudio()
        main.postDelayed(watchdog, 1000)
    }

    /** The captured screen or app changed size, for example after rotating. */
    fun setContentSize(cw: Int, ch: Int) {
        if (!running || cw <= 0 || ch <= 0) return
        contentW = cw
        contentH = ch
        val (w, h) = fit(cw, ch, longSide)
        val cur = pipe
        if (cur != null && cur.w == w && cur.h == h) {
            DLog.i("Captured content ${cw}x$ch, encoder size unchanged")
            return
        }
        DLog.i("Captured content ${cw}x$ch, switching encoder to ${w}x$h")
        swapPipe()
    }

    fun stop() {
        running = false
        main.removeCallbacks(watchdog)
        try { audioRec?.stop() } catch (_: Exception) {}
        try { vd?.release() } catch (_: Exception) {}
        vd = null
        pipe?.let { releasePipe(it) }
        pipe = null
    }

    fun requestKeyFrame() {
        try {
            pipe?.enc?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            val p = pipe
            if (p != null) {
                if (buffer.videoFramesIn == 0L && now - p.startedAt > 4000 && restarts < 2) {
                    restarts++
                    longSide = if (longSide > 1280) 1280 else 960
                    lastError = "No frames from encoder, retrying smaller"
                    DLog.i("No video frames after 4 s from ${p.name} ${p.w}x${p.h}; retrying with long side $longSide")
                    swapPipe()
                } else {
                    val lastKey = if (buffer.lastKeyAtMs > 0) buffer.lastKeyAtMs else p.startedAt
                    if (now - lastKey > 1500) requestKeyFrame()
                }
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun fit(cw: Int, ch: Int, side: Int): Pair<Int, Int> {
        val long = maxOf(cw, ch).coerceAtLeast(1)
        val scale = minOf(1f, side.toFloat() / long)
        val w = ((cw * scale).toInt() / 16 * 16).coerceAtLeast(16)
        val h = ((ch * scale).toInt() / 16 * 16).coerceAtLeast(16)
        return w to h
    }

    private fun newPipe(): Pipe {
        var lastErr: Exception? = null
        var side = longSide
        while (side >= 960) {
            val (w, h) = fit(contentW, contentH, side)
            var enc: MediaCodec? = null
            try {
                val probe = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
                probe.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(probe)
                val e = if (name != null) MediaCodec.createByCodecName(name)
                else MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                enc = e
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                e.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = e.createInputSurface()
                e.start()
                gen++
                buffer.reset(gen)
                longSide = side
                DLog.i("Encoder ${e.name} started at ${w}x$h for content ${contentW}x$contentH")
                return Pipe(e, surface, w, h, gen, e.name)
            } catch (ex: Exception) {
                lastErr = ex
                DLog.e("Encoder setup failed at ${w}x$h", ex)
                try { enc?.release() } catch (_: Exception) {}
                side = if (side > 1280) 1280 else side - 320
            }
        }
        throw lastErr ?: IllegalStateException("No video encoder")
    }

    private fun swapPipe() {
        val old = pipe
        val p = try {
            newPipe()
        } catch (e: Exception) {
            lastError = "Encoder failed: ${e.javaClass.simpleName}"
            DLog.e("Could not create a new encoder", e)
            return
        }
        old?.stopped = true
        pipe = p
        try {
            vd?.resize(p.w, p.h, dpi)
            vd?.surface = p.surface
        } catch (e: Exception) {
            DLog.e("Virtual display update failed", e)
        }
        startDrain(p)
        old?.let { releasePipe(it) }
    }

    private fun releasePipe(p: Pipe) {
        p.stopped = true
        Thread {
            try { Thread.sleep(200) } catch (_: Exception) {}
            try { p.enc.stop() } catch (_: Exception) {}
            try { p.enc.release() } catch (_: Exception) {}
            try { p.surface.release() } catch (_: Exception) {}
        }.start()
    }

    private fun startDrain(p: Pipe) {
        Thread({
            val info = MediaCodec.BufferInfo()
            var first = true
            try {
                while (!p.stopped) {
                    val i = p.enc.dequeueOutputBuffer(info, 20_000L)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = p.enc.outputFormat
                        buffer.setVideoFormat(f, p.gen)
                        DLog.i("Video format ready: $f")
                    } else if (i >= 0) {
                        val buf = p.enc.getOutputBuffer(i)
                        val config = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        if (buf != null && info.size > 0 && (!config || key)) {
                            val arr = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.get(arr)
                            if (first) {
                                first = false
                                val delta = info.presentationTimeUs - System.nanoTime() / 1000
                                DLog.i("First video frame: key=$key flags=${info.flags} size=${info.size} clock delta ${delta / 1000} ms")
                                if (abs(delta) > 1_000_000L) buffer.clockShiftUs = delta
                            }
                            buffer.offerVideo(arr, info.presentationTimeUs, key, gateOpen(), p.gen)
                        }
                        p.enc.releaseOutputBuffer(i, false)
                    }
                }
            } catch (e: Exception) {
                if (!p.stopped && running) {
                    lastError = "Encoder stopped (${e.javaClass.simpleName})"
                    DLog.e("Video encoder error", e)
                    main.post {
                        if (running && pipe === p && restarts < 3) {
                            restarts++
                            swapPipe()
                        }
                    }
                }
            }
        }, "grab-video").start()
    }

    private fun startAudio() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioState = "off (no permission)"
            DLog.i("Audio off: RECORD_AUDIO not granted")
            return
        }
        Thread({ runAudio() }, "grab-audio").start()
    }

    private fun runAudio() {
        val rate = 48000
        var rec: AudioRecord? = null
        var enc: MediaCodec? = null
        try {
            val b = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            try {
                b.excludeUid(Process.myUid())
            } catch (e: Exception) {
                DLog.i("Could not exclude own audio: ${e.message}")
            }
            val cfg = b.build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setAudioPlaybackCaptureConfig(cfg)
                .setBufferSizeInBytes(maxOf(minBuf * 4, 32 * 1024))
                .build()
            rec = r
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                audioState = "off (could not open)"
                DLog.i("Audio capture could not initialize")
                return
            }
            audioRec = r
            val aac = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc = e
            e.configure(aac, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            e.start()
            r.startRecording()
            if (!running) return
            audioState = "on"
            DLog.i("Audio capture started at $rate Hz")
            val pcm = ByteArray(4096)
            val info = MediaCodec.BufferInfo()
            var frames = 0L
            var baseUs = -1L
            while (running) {
                val n = r.read(pcm, 0, pcm.size)
                if (n < 0) {
                    DLog.i("Audio read returned $n")
                    break
                }
                if (n == 0) {
                    Thread.sleep(5)
                    continue
                }
                val nowUs = System.nanoTime() / 1000
                val chunkFrames = n / 4
                val wallStart = nowUs - chunkFrames * 1_000_000L / rate
                if (baseUs < 0) baseUs = wallStart
                var pts = baseUs + frames * 1_000_000L / rate
                if (wallStart - pts > 250_000L) {
                    baseUs += wallStart - pts
                    pts = wallStart
                }
                frames += chunkFrames
                val inIdx = e.dequeueInputBuffer(20_000L)
                if (inIdx >= 0) {
                    val ib = e.getInputBuffer(inIdx)
                    var len = 0
                    if (ib != null) {
                        ib.clear()
                        len = minOf(n, ib.remaining())
                        ib.put(pcm, 0, len)
                    }
                    e.queueInputBuffer(inIdx, 0, len, pts, 0)
                }
                while (true) {
                    val o = e.dequeueOutputBuffer(info, 0L)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        buffer.audioFormat = e.outputFormat
                    } else if (o >= 0) {
                        val ob = e.getOutputBuffer(o)
                        if (ob != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val arr = ByteArray(info.size)
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            ob.get(arr)
                            buffer.offerAudio(arr, info.presentationTimeUs)
                        }
                        e.releaseOutputBuffer(o, false)
                    } else {
                        break
                    }
                }
            }
        } catch (ex: Exception) {
            if (running) {
                audioState = "error"
                DLog.e("Audio capture failed", ex)
            }
        } finally {
            audioRec = null
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
            try { enc?.stop() } catch (_: Exception) {}
            try { enc?.release() } catch (_: Exception) {}
        }
    }
}
