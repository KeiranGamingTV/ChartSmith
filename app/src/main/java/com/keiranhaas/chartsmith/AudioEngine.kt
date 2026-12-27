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

class Tones(val starts: LongArray = LongArray(0), val ends: LongArray = LongArray(0), val hz: DoubleArray = DoubleArray(0))

class AudioEngine {
    @Volatile var tones = Tones()
    private var beepTrack: AudioTrack? = null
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
        val voice = tones
        if (voice.starts.isNotEmpty()) {
            var index = voice.starts.binarySearch(position)
            index = if (index >= 0) index else -index - 2
            if (index < 0) index = 0
            val fade = RATE / 200f
            while (index < voice.starts.size && voice.starts[index] < position + count) {
                val first = voice.starts[index]
                val last = voice.ends[index]
                for (frame in maxOf(first, position) until minOf(last, position + count)) {
                    val level = minOf(1f, minOf(frame - first, last - frame).toFloat() / fade)
                    val value = (sin(2 * PI * voice.hz[index] * frame / RATE) * 7000 * level).toFloat()
                    val i = (frame - position).toInt()
                    mix[i * 2] += value
                    mix[i * 2 + 1] += value
                }
                index++
            }
        }
        for (i in 0 until count * 2) {
            samples[i] = mix[i].coerceIn(-32768f, 32767f).toInt().toShort()
        }
    }

    fun beep(hz: Double) {
        val frames = RATE * 3 / 10
        val edge = RATE / 100f
        val data = ShortArray(frames) { i ->
            val level = minOf(1f, minOf(i, frames - i).toFloat() / edge)
            (sin(2 * PI * hz * i / RATE) * 9000 * level).toInt().toShort()
        }
        beepTrack?.release()
        val out = AudioTrack.Builder()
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
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(data.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        out.write(data, 0, data.size)
        out.play()
        beepTrack = out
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
        beepTrack?.release()
        beepTrack = null
    }
}