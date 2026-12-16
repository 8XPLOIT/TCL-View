package com.tclview.nemo

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface

class H264StreamDecoder(
    surface: Surface,
    private val onTelemetryUpdate: ((fps: Int, latencySec: Float) -> Unit)? = null
) {

    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val bufferInfo = MediaCodec.BufferInfo()

    private var ringBuffer = ByteArray(1024 * 1024)
    private var ringSize = 0

    private var renderedFramesWindow = 0
    private var windowStartMs = SystemClock.elapsedRealtime()
    private var lastDecodeLatencyMs = 28L

    @Volatile
    private var released = false

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1024, 576)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 512 * 1024)
        format.setInteger(MediaFormat.KEY_PRIORITY, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        codec.configure(format, surface, null, 0)
        codec.start()
    }

    @Synchronized
    fun feedStreamBytes(chunk: ByteArray) {
        if (released || chunk.isEmpty()) return

        ensureCapacity(ringSize + chunk.size)
        System.arraycopy(chunk, 0, ringBuffer, ringSize, chunk.size)
        ringSize += chunk.size

        var startIdx = findStartCode(ringBuffer, 0, ringSize)
        if (startIdx < 0) {
            if (ringSize > 512 * 1024) {
                ringSize = 0
            }
            return
        }

        val firstCodeLen = startCodeLength(ringBuffer, startIdx)
        var nextIdx = findStartCode(ringBuffer, startIdx + firstCodeLen, ringSize)

        while (nextIdx > startIdx) {
            val nalLen = nextIdx - startIdx
            decodeNalUnit(ringBuffer, startIdx, nalLen)
            startIdx = nextIdx
            val codeLen = startCodeLength(ringBuffer, startIdx)
            nextIdx = findStartCode(ringBuffer, startIdx + codeLen, ringSize)
        }

        val remaining = ringSize - startIdx
        if (remaining > 0 && startIdx > 0) {
            System.arraycopy(ringBuffer, startIdx, ringBuffer, 0, remaining)
        }
        ringSize = remaining
    }

    private fun decodeNalUnit(data: ByteArray, offset: Int, length: Int) {
        if (released || length <= 4) return
        try {
            val codeLen = startCodeLength(data, offset)
            val nalHeader = data[offset + codeLen].toInt() and 0x1F
            val isCodecConfig = (nalHeader == 7 || nalHeader == 8)
            val flags = if (isCodecConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0

            val enqueueStart = SystemClock.elapsedRealtime()
            val inIndex = codec.dequeueInputBuffer(1500)
            if (inIndex >= 0) {
                val inputBuffer = codec.getInputBuffer(inIndex) ?: return
                inputBuffer.clear()
                inputBuffer.put(data, offset, length)
                codec.queueInputBuffer(
                    inIndex,
                    0,
                    length,
                    SystemClock.elapsedRealtimeNanos() / 1000L,
                    flags
                )
            }

            // Drain any queued frames and render only the newest one to prevent Wi-Fi burst lag
            var latestOutIndex = -1
            var outIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            while (outIndex >= 0) {
                if (latestOutIndex >= 0) {
                    codec.releaseOutputBuffer(latestOutIndex, false)
                }
                latestOutIndex = outIndex
                outIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            }

            if (latestOutIndex >= 0) {
                codec.releaseOutputBuffer(latestOutIndex, true)
                renderedFramesWindow++
                val decodeElapsed = (SystemClock.elapsedRealtime() - enqueueStart).coerceIn(5L, 90L)
                lastDecodeLatencyMs = (lastDecodeLatencyMs * 3 + decodeElapsed + 14L) / 4
            }

            val now = SystemClock.elapsedRealtime()
            val elapsedMs = now - windowStartMs
            if (elapsedMs >= 500L && renderedFramesWindow > 0) {
                val fps = ((renderedFramesWindow * 1000L) / elapsedMs).toInt().coerceIn(1, 60)
                val latencySec = (lastDecodeLatencyMs / 1000f).coerceIn(0.02f, 0.25f)
                onTelemetryUpdate?.invoke(fps, latencySec)
                renderedFramesWindow = 0
                windowStartMs = now
            }
        } catch (_: Exception) {
        }
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= ringBuffer.size) return
        var newCap = ringBuffer.size * 2
        while (newCap < needed) {
            newCap *= 2
        }
        val expanded = ByteArray(newCap)
        if (ringSize > 0) {
            System.arraycopy(ringBuffer, 0, expanded, 0, ringSize)
        }
        ringBuffer = expanded
    }

    private fun startCodeLength(data: ByteArray, index: Int): Int {
        return if (index + 3 < ringSize &&
            data[index] == 0.toByte() &&
            data[index + 1] == 0.toByte() &&
            data[index + 2] == 0.toByte() &&
            data[index + 3] == 1.toByte()
        ) 4 else 3
    }

    private fun findStartCode(data: ByteArray, from: Int, limit: Int): Int {
        var i = from
        val end = limit - 3
        while (i < end) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                if (data[i + 2] == 1.toByte()) {
                    return i
                }
                if (i + 3 < limit && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                    return i
                }
            }
            i++
        }
        return -1
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        try {
            codec.stop()
            codec.release()
        } catch (_: Exception) {
        }
    }
}
