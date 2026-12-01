package com.hanul.barorec

import java.io.OutputStream

/**
 * 간단한 GIF89a 인코더. 프레임마다 256색 팔레트(median cut)를 만들고 LZW로 압축한다.
 * 무한 반복으로 저장한다. 픽셀은 ARGB(Int) 배열로 받는다.
 */
class GifEncoder(private val out: OutputStream, private val width: Int, private val height: Int) {

    private var started = false

    /** [delayCs] 1/100초 단위 표시 시간 */
    fun addFrame(argb: IntArray, delayCs: Int) {
        require(argb.size == width * height) { "frame size" }
        if (!started) {
            writeHeader()
            started = true
        }
        val (palette, indices) = Quantizer.quantize(argb)
        // Graphic Control Extension
        out.write(0x21); out.write(0xF9); out.write(4)
        out.write(0x00) // 처리 방법 없음, 투명 없음
        writeShort(delayCs.coerceIn(2, 65535))
        out.write(0); out.write(0)
        // Image Descriptor + 지역 팔레트(256색)
        out.write(0x2C)
        writeShort(0); writeShort(0); writeShort(width); writeShort(height)
        out.write(0x87)
        for (i in 0 until 256) {
            val c = if (i < palette.size) palette[i] else 0
            out.write((c shr 16) and 0xFF)
            out.write((c shr 8) and 0xFF)
            out.write(c and 0xFF)
        }
        LzwEncoder(indices).encode(out)
    }

    fun finish() {
        if (!started) writeHeader()
        out.write(0x3B)
        out.flush()
    }

    private fun writeHeader() {
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(width)
        writeShort(height)
        out.write(0x70) // 전역 팔레트 없음, 색 해상도 8비트
        out.write(0); out.write(0)
        // 무한 반복 (NETSCAPE2.0)
        out.write(0x21); out.write(0xFF); out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3); out.write(1); writeShort(0); out.write(0)
    }

    private fun writeShort(v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }

    /** 15비트(RGB 5-5-5) 히스토그램 기반 median cut 양자화. */
    object Quantizer {

        fun quantize(argb: IntArray): Pair<IntArray, ByteArray> {
            val count = IntArray(32768)
            val sumR = LongArray(32768)
            val sumG = LongArray(32768)
            val sumB = LongArray(32768)
            for (p in argb) {
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
                count[key]++
                sumR[key] += r.toLong(); sumG[key] += g.toLong(); sumB[key] += b.toLong()
            }
            var n = 0
            for (k in 0 until 32768) if (count[k] > 0) n++
            val keys = IntArray(n)
            n = 0
            for (k in 0 until 32768) if (count[k] > 0) keys[n++] = k

            // 상자: keys 배열의 [start, end) 구간
            val starts = ArrayList<Int>()
            val ends = ArrayList<Int>()
            starts += 0; ends += keys.size
            while (starts.size < 256) {
                // 가장 넓은 채널 범위 × 픽셀 수가 큰 상자를 나눈다.
                var best = -1
                var bestScore = 0L
                var bestChannel = 0
                for (b in starts.indices) {
                    if (ends[b] - starts[b] < 2) continue
                    var minR = 31; var maxR = 0; var minG = 31; var maxG = 0; var minB = 31; var maxB = 0
                    var pop = 0L
                    for (i in starts[b] until ends[b]) {
                        val k = keys[i]
                        val r = k shr 10; val g = (k shr 5) and 31; val bl = k and 31
                        if (r < minR) minR = r; if (r > maxR) maxR = r
                        if (g < minG) minG = g; if (g > maxG) maxG = g
                        if (bl < minB) minB = bl; if (bl > maxB) maxB = bl
                        pop += count[k]
                    }
                    val rr = maxR - minR; val gr = maxG - minG; val br = maxB - minB
                    val range = maxOf(rr, gr, br)
                    if (range == 0) continue
                    val score = range.toLong() * pop
                    if (score > bestScore) {
                        bestScore = score
                        best = b
                        bestChannel = when (range) { rr -> 0; gr -> 1; else -> 2 }
                    }
                }
                if (best < 0) break
                val s = starts[best]
                val e = ends[best]
                sortByChannel(keys, s, e, bestChannel)
                // 픽셀 수 기준 중앙에서 나눈다.
                var total = 0L
                for (i in s until e) total += count[keys[i]]
                var acc = 0L
                var mid = s + 1
                for (i in s until e - 1) {
                    acc += count[keys[i]]
                    if (acc * 2 >= total) { mid = i + 1; break }
                    mid = i + 2
                }
                mid = mid.coerceIn(s + 1, e - 1)
                ends[best] = mid
                starts += mid; ends += e
            }

            val palette = IntArray(starts.size)
            val lut = IntArray(32768) { -1 }
            for (b in starts.indices) {
                var r = 0L; var g = 0L; var bl = 0L; var c = 0L
                for (i in starts[b] until ends[b]) {
                    val k = keys[i]
                    r += sumR[k]; g += sumG[k]; bl += sumB[k]; c += count[k]
                    lut[k] = b
                }
                palette[b] = if (c == 0L) 0 else (((r / c).toInt() shl 16) or ((g / c).toInt() shl 8) or (bl / c).toInt())
            }
            val indices = ByteArray(argb.size)
            for (i in argb.indices) {
                val p = argb[i]
                val key = ((((p shr 16) and 0xFF) shr 3) shl 10) or ((((p shr 8) and 0xFF) shr 3) shl 5) or ((p and 0xFF) shr 3)
                indices[i] = lut[key].toByte()
            }
            return palette to indices
        }

        private fun sortByChannel(keys: IntArray, from: Int, to: Int, channel: Int) {
            val shift = when (channel) { 0 -> 10; 1 -> 5; else -> 0 }
            // 채널 값(0..31) 기준 계수 정렬
            val buckets = Array(32) { ArrayList<Int>() }
            for (i in from until to) buckets[(keys[i] shr shift) and 31] += keys[i]
            var i = from
            for (bucket in buckets) for (k in bucket) keys[i++] = k
        }
    }

    /**
     * GIF LZW 압축 (Jef Poskanzer / Kevin Weiner 구현을 옮김). 8비트 색 인덱스.
     */
    private class LzwEncoder(private val pixels: ByteArray) {
        private val EOF = -1
        private val BITS = 12
        private val HSIZE = 5003
        private val masks = intArrayOf(0x0000, 0x0001, 0x0003, 0x0007, 0x000F, 0x001F, 0x003F, 0x007F, 0x00FF,
            0x01FF, 0x03FF, 0x07FF, 0x0FFF, 0x1FFF, 0x3FFF, 0x7FFF, 0xFFFF)
        private val htab = IntArray(HSIZE)
        private val codetab = IntArray(HSIZE)
        private val accum = ByteArray(256)
        private var nBits = 0
        private var maxcode = 0
        private val maxmaxcode = 1 shl BITS
        private var freeEnt = 0
        private var clearFlg = false
        private var gInitBits = 0
        private var clearCode = 0
        private var eofCode = 0
        private var curAccum = 0
        private var curBits = 0
        private var aCount = 0
        private var remaining = 0
        private var curPixel = 0

        private fun maxCode(bits: Int) = (1 shl bits) - 1

        fun encode(os: OutputStream) {
            val initCodeSize = 8
            os.write(initCodeSize)
            remaining = pixels.size
            curPixel = 0
            compress(initCodeSize + 1, os)
            os.write(0)
        }

        private fun nextPixel(): Int {
            if (remaining == 0) return EOF
            remaining--
            return pixels[curPixel++].toInt() and 0xFF
        }

        private fun compress(initBits: Int, os: OutputStream) {
            gInitBits = initBits
            clearFlg = false
            nBits = gInitBits
            maxcode = maxCode(nBits)
            clearCode = 1 shl (initBits - 1)
            eofCode = clearCode + 1
            freeEnt = clearCode + 2
            aCount = 0
            var ent = nextPixel()
            var hshift = 0
            var fcode = HSIZE
            while (fcode < 65536) { hshift++; fcode *= 2 }
            hshift = 8 - hshift
            clHash()
            output(clearCode, os)
            outer@ while (true) {
                val c = nextPixel()
                if (c == EOF) break
                fcode = (c shl BITS) + ent
                var i = (c shl hshift) xor ent
                if (htab[i] == fcode) {
                    ent = codetab[i]
                    continue
                } else if (htab[i] >= 0) {
                    var disp = HSIZE - i
                    if (i == 0) disp = 1
                    do {
                        i -= disp
                        if (i < 0) i += HSIZE
                        if (htab[i] == fcode) {
                            ent = codetab[i]
                            continue@outer
                        }
                    } while (htab[i] >= 0)
                }
                output(ent, os)
                ent = c
                if (freeEnt < maxmaxcode) {
                    codetab[i] = freeEnt++
                    htab[i] = fcode
                } else {
                    clBlock(os)
                }
            }
            output(ent, os)
            output(eofCode, os)
        }

        private fun clBlock(os: OutputStream) {
            clHash()
            freeEnt = clearCode + 2
            clearFlg = true
            output(clearCode, os)
        }

        private fun clHash() = java.util.Arrays.fill(htab, -1)

        private fun output(code: Int, os: OutputStream) {
            curAccum = curAccum and masks[curBits]
            curAccum = if (curBits > 0) curAccum or (code shl curBits) else code
            curBits += nBits
            while (curBits >= 8) {
                charOut((curAccum and 0xFF).toByte(), os)
                curAccum = curAccum ushr 8
                curBits -= 8
            }
            if (freeEnt > maxcode || clearFlg) {
                if (clearFlg) {
                    nBits = gInitBits
                    maxcode = maxCode(nBits)
                    clearFlg = false
                } else {
                    nBits++
                    maxcode = if (nBits == BITS) maxmaxcode else maxCode(nBits)
                }
            }
            if (code == eofCode) {
                while (curBits > 0) {
                    charOut((curAccum and 0xFF).toByte(), os)
                    curAccum = curAccum ushr 8
                    curBits -= 8
                }
                flushChar(os)
            }
        }

        private fun charOut(c: Byte, os: OutputStream) {
            accum[aCount++] = c
            if (aCount >= 254) flushChar(os)
        }

        private fun flushChar(os: OutputStream) {
            if (aCount > 0) {
                os.write(aCount)
                os.write(accum, 0, aCount)
                aCount = 0
            }
        }
    }
}
