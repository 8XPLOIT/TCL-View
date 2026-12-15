package com.tclview.nemo

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.io.ByteArrayOutputStream

class H264StreamDecoder(surface: Surface) {

    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val buffer = ByteArrayOutputStream()
    private val bufferInfo = MediaCodec.BufferInfo()

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
        codec.configure(format, surface, null, 0)
        codec.start()
    }

    fun feedStreamBytes(chunk: ByteArray) {
        buffer.write(chunk)
        val data = buffer.toByteArray()
        var startIdx = findStartCode(data, 0)
        if (startIdx < 0) return

        var nextIdx = findStartCode(data, startIdx + 4)
        while (nextIdx > startIdx) {
            val nalUnit = data.copyOfRange(startIdx, nextIdx)
            decodeNalUnit(nalUnit)
            startIdx = nextIdx
            nextIdx = findStartCode(data, startIdx + 4)
        }

        buffer.reset()
        if (startIdx < data.size) {
            buffer.write(data, startIdx, data.size - startIdx)
        }
    }

    private fun decodeNalUnit(nalUnit: ByteArray) {
        try {
            val inIndex = codec.dequeueInputBuffer(10000)
            if (inIndex >= 0) {
                val inputBuffer = codec.getInputBuffer(inIndex) ?: return
                inputBuffer.clear()
                inputBuffer.put(nalUnit)
                codec.queueInputBuffer(inIndex, 0, nalUnit.size, System.nanoTime() / 1000, 0)
            }

            var outIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            while (outIndex >= 0) {
                codec.releaseOutputBuffer(outIndex, true)
                outIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun findStartCode(data: ByteArray, offset: Int): Int {
        for (i in offset..data.size - 4) {
            if (data[i] == 0.toByte() &&
                data[i + 1] == 0.toByte() &&
                data[i + 2] == 0.toByte() &&
                data[i + 3] == 1.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    fun release() {
        try {
            codec.stop()
            codec.release()
        } catch (_: Exception) {
        }
    }
}
