package com.keiranhaas.chartsmith

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.PlaybackParams
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

private const val CHUNK = 1024

class Clicks(val frames: LongArray = LongArray(0), val kinds: IntArray = IntArray(0))

class AudioEngine {
    @Volatile var stems: List<Stem> = emptyList()
    @Volatile var clicks = Clicks()
    @Volatile var loop: LongRange? = null

    private val sounds = listOf(1760.0, 1175.0, 2640.0).map { pitch ->
        FloatArray(RATE / 70) {
            (sin(2 * PI * pitch * it / RATE) * exp(-it / (RATE * 0.003)) * 14000).toFloat()
        }
    }
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private var speed = 1f
    @Volatile private var written = 0L
    private val segments = ArrayList<Pair<Long, Long>>()

    fun play(from: Long, speed: Float) {
        stop()
        val minimum = AudioTrack.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val output = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minimum * 2, RATE))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        output.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
        this.speed = speed
        written = 0
        synchronized(segments) {
            segments.clear()
            segments.add(0L to from)
        }
        track = output
        running = true
        output.play()
        thread = Thread { feed(output, from) }.also { it.start() }
    }

    private fun feed(output: AudioTrack, from: Long) {
        var position = from
        var total = 0L
        val mix = FloatArray(CHUNK * 2)
        val samples = ShortArray(CHUNK * 2)
        while (running) {
            val range = loop
            var count = CHUNK
            if (range != null) {
                if (position > range.last) {
                    position = range.first
                    synchronized(segments) { segments.add(total to position) }
                }
                count = minOf(CHUNK.toLong(), range.last - position + 1).toInt().coerceAtLeast(1)
            }
            render(mix, samples, position, count)
            val result = output.write(samples, 0, count * 2)
            if (result <= 0) break
            position += result / 2
            total += result / 2
            written = total
        }
    }

    private fun render(mix: FloatArray, samples: ShortArray, position: Long, count: Int) {
        mix.fill(0f)
        for (stem in stems) {
            val start = maxOf(0L, -position).toInt()
            val end = minOf(count.toLong(), stem.frames - position).toInt()
            for (i in start until end) {
                val source = (position + i).toInt() * 2
                mix[i * 2] += stem.pcm.get(source).toFloat()
                mix[i * 2 + 1] += stem.pcm.get(source + 1).toFloat()
            }
        }
        val current = clicks
        val length = sounds[0].size
        var index = current.frames.binarySearch(position - length)
        if (index < 0) index = -index - 1
        while (index < current.frames.size && current.frames[index] < position + count) {
            val sound = sounds[current.kinds[index]]
            val offset = (current.frames[index] - position).toInt()
            for (i in maxOf(0, offset) until minOf(count, offset + length)) {
                mix[i * 2] += sound[i - offset]
                mix[i * 2 + 1] += sound[i - offset]
            }
            index++
        }
        for (i in 0 until count * 2) {
            samples[i] = mix[i].coerceIn(-32768f, 32767f).toInt().toShort()
        }
    }

    fun position(): Long {
        val output = track ?: return 0
        var head = output.playbackHeadPosition.toLong() and 0xffffffffL
        val stamp = AudioTimestamp()
        if (output.getTimestamp(stamp)) {
            val elapsed = (System.nanoTime() - stamp.nanoTime) / 1e9 * RATE * speed
            if (elapsed >= 0 && elapsed < RATE / 2) head = stamp.framePosition + elapsed.toLong()
        }
        head = head.coerceIn(0, maxOf(written, 0))
        synchronized(segments) {
            val (start, song) = segments.last { it.first <= head }
            return song + head - start
        }
    }

    fun stop() {
        running = false
        track?.pause()
        thread?.join(500)
        track?.flush()
        track?.release()
        track = null
        thread = null
    }
}