package com.keiranhaas.chartsmith

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.GetAudio
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.IOException
import java.io.OutputStream
import java.nio.ShortBuffer

const val MP3_KBPS = 320
private const val ENCODER_DELAY = 1105
private const val BLOCK = 4608

object Mp3 {
    fun encode(
        pcm: ShortBuffer,
        frames: Int,
        out: OutputStream,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false }
    ) {
        val lame = Lame()
        val gaud = GetAudio()
        val ga = GainAnalysis()
        val bs = BitStream()
        val presets = Presets()
        val qupvt = QuantizePVT()
        val quantize = Quantize()
        val vbr = VBRTag()
        val version = Version()
        val id3 = ID3Tag()
        val reservoir = Reservoir()
        val takehiro = Takehiro()
        val parse = Parse()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()
        lame.setModules(ga, bs, presets, qupvt, quantize, vbr, version, id3, mpg)
        bs.setModules(ga, mpg, version, vbr)
        id3.setModules(bs, version)
        presets.setModules(lame)
        quantize.setModules(bs, reservoir, qupvt, takehiro)
        qupvt.setModules(takehiro, reservoir, lame.enc.psy)
        reservoir.setModules(bs)
        takehiro.setModules(qupvt)
        vbr.setModules(lame, bs, version)
        gaud.setModules(parse, mpg)
        parse.setModules(version, id3, presets)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        val flags = lame.lame_init()
        flags.num_channels = 2
        flags.in_samplerate = RATE
        flags.brate = MP3_KBPS
        flags.quality = 5
        id3.id3tag_init(flags)
        flags.write_id3tag_automatic = false
        flags.bWriteVbrTag = false
        flags.findReplayGain = false
        if (lame.lame_init_params(flags) < 0) throw IOException("The mp3 encoder rejected its settings")

        val left = IntArray(BLOCK)
        val right = IntArray(BLOCK)
        val buffer = ByteArray(BLOCK * 5 / 4 + 7200)
        var frame = minOf(ENCODER_DELAY, frames)
        try {
            while (frame < frames) {
                if (cancelled()) throw IOException("Cancelled")
                val count = minOf(BLOCK, frames - frame)
                for (i in 0 until count) {
                    left[i] = pcm.get((frame + i) * 2).toInt() shl 16
                    right[i] = pcm.get((frame + i) * 2 + 1).toInt() shl 16
                }
                val size = lame.lame_encode_buffer_int(flags, left, right, count, buffer, 0, buffer.size)
                if (size < 0) throw IOException("The mp3 encoder failed ($size)")
                out.write(buffer, 0, size)
                frame += count
                progress(frame.toFloat() / frames)
            }
            val size = lame.lame_encode_flush(flags, buffer, 0, buffer.size)
            if (size < 0) throw IOException("The mp3 encoder failed ($size)")
            out.write(buffer, 0, size)
        } finally {
            lame.lame_close(flags)
        }
    }
}