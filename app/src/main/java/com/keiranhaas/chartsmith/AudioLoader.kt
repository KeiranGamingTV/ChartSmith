package com.keiranhaas.chartsmith

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.abs

const val RATE = 44100
const val PEAKS_PER_SECOND = 200

class Stem(val name: String, val pcm: ShortBuffer, val frames: Int, val peaks: FloatArray)

class AudioLoader(context: Context) {
    private val cache = File(context.cacheDir, "pcm")

    fun load(file: AudioFile, cancelled: () -> Boolean): Stem {
        cache.mkdirs()
        val target = cacheFile(file)
        if (!target.exists()) {
            val part = File(cache, target.name + ".part")
            FileOutputStream(part).use { decode(file, it, cancelled) }
            if (!part.renameTo(target)) throw IOException("Could not cache ${file.name}")
        }
        val pcm = RandomAccessFile(target, "r").use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())
                .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        }
        val frames = pcm.limit() / 2
        return Stem(file.name.substringBeforeLast('.').lowercase(), pcm, frames, peaks(pcm, frames))
    }

    fun keepOnly(files: List<AudioFile>) {
        val names = files.map { cacheFile(it).name }.toSet()
        cache.listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
    }

    private fun cacheFile(file: AudioFile): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(file.stamp.toByteArray())
        return File(cache, hash.joinToString("") { "%02x".format(it) } + ".pcm")
    }

    private fun peaks(pcm: ShortBuffer, frames: Int): FloatArray {
        val result = FloatArray((frames.toLong() * PEAKS_PER_SECOND / RATE).toInt() + 1)
        for (frame in 0 until frames) {
            val index = (frame.toLong() * PEAKS_PER_SECOND / RATE).toInt()
            val value = abs(pcm.get(frame * 2) + pcm.get(frame * 2 + 1)) / 65536f
            if (value > result[index]) result[index] = value
        }
        return result
    }

    private fun decode(file: AudioFile, out: FileOutputStream, cancelled: () -> Boolean) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            file.open(extractor)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio in ${file.name}")
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val resampler = Resampler(out)
            resampler.rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            resampler.channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (cancelled()) throw IOException("Cancelled")
                if (!inputDone) {
                    val input = decoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val changed = decoder.outputFormat
                    resampler.rate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    resampler.channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    resampler.floats = changed.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        changed.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (output >= 0) {
                    val data = decoder.getOutputBuffer(output)!!
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    resampler.add(data.order(ByteOrder.nativeOrder()))
                    decoder.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            resampler.flush()
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}

private class Resampler(private val out: FileOutputStream) {
    var rate = RATE
    var channels = 2
    var floats = false
    private val buffer = ByteBuffer.allocate(65536).order(ByteOrder.LITTLE_ENDIAN)
    private var position = 0.0
    private var seen = 0L
    private var lastLeft = 0f
    private var lastRight = 0f

    fun add(data: ByteBuffer) {
        val width = if (floats) 4 else 2
        while (data.remaining() >= width * channels) {
            val start = data.position()
            val left = sample(data, start)
            val right = if (channels > 1) sample(data, start + width) else left
            data.position(start + width * channels)
            while (position <= seen) {
                val t = (position - (seen - 1)).toFloat()
                write(lastLeft + (left - lastLeft) * t)
                write(lastRight + (right - lastRight) * t)
                position += rate.toDouble() / RATE
            }
            lastLeft = left
            lastRight = right
            seen++
        }
    }

    private fun sample(data: ByteBuffer, at: Int) =
        if (floats) data.getFloat(at) * 32767f else data.getShort(at).toFloat()

    private fun write(value: Float) {
        if (!buffer.hasRemaining()) flush()
        buffer.putShort(value.coerceIn(-32768f, 32767f).toInt().toShort())
    }

    fun flush() {
        out.write(buffer.array(), 0, buffer.position())
        buffer.clear()
    }
}