package com.gentlemanjoel.xapp

import android.graphics.Bitmap
import java.io.OutputStream

/** Small GIF89a writer: fixed 252-colour palette with ordered dithering, looping. */
class GifEncoder(private val out: OutputStream, private val w: Int, private val h: Int, private val fps: Int) {
    private var wroteHeader = false
    private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    private fun header() {
        out.write("GIF89a".toByteArray())
        writeShort(w); writeShort(h)
        out.write(0xF7) // global table, 256 colours
        out.write(0); out.write(0)
        for (i in 0 until 256) {
            if (i < 252) {
                val r = i / 42; val g = (i / 6) % 7; val b = i % 6
                out.write(r * 255 / 5); out.write(g * 255 / 6); out.write(b * 255 / 5)
            } else { out.write(0); out.write(0); out.write(0) }
        }
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        wroteHeader = true
    }

    private fun writeShort(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }

    fun addFrame(bmp: Bitmap) {
        if (!wroteHeader) header()
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val idx = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = px[y * w + x]
                val t = (bayer[(y and 3) * 4 + (x and 3)] - 8) * 2
                val r = (((c shr 16) and 0xFF) + t).coerceIn(0, 255)
                val g = (((c shr 8) and 0xFF) + t).coerceIn(0, 255)
                val b = ((c and 0xFF) + t).coerceIn(0, 255)
                val ri = (r * 5 + 127) / 255
                val gi = (g * 6 + 127) / 255
                val bi = (b * 5 + 127) / 255
                idx[y * w + x] = (ri * 42 + gi * 6 + bi).toByte()
            }
        }
        val delay = Math.round(100f / fps)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x00))
        writeShort(delay)
        out.write(0); out.write(0)
        out.write(0x2C)
        writeShort(0); writeShort(0); writeShort(w); writeShort(h)
        out.write(0)
        out.write(8)
        lzw(idx)
    }

    fun finish() {
        if (!wroteHeader) header()
        out.write(0x3B)
        out.flush()
    }

    // ---- LZW (adapted from the classic GIF compressor) ----
    private val hsize = 5003
    private val hkeys = IntArray(hsize)
    private val hvals = IntArray(hsize)
    private var nBits = 9
    private var maxCode = 511
    private var freeEnt = 258
    private var clearFlg = false
    private var curAccum = 0
    private var curBits = 0
    private val block = ByteArray(256)
    private var blockLen = 0

    private fun lzw(pix: ByteArray) {
        val clearCode = 256
        val eofCode = 257
        nBits = 9; maxCode = 511; freeEnt = 258; clearFlg = false
        curAccum = 0; curBits = 0; blockLen = 0
        java.util.Arrays.fill(hkeys, -1)
        emit(clearCode, clearCode, eofCode)
        var ent = pix[0].toInt() and 0xFF
        for (i in 1 until pix.size) {
            val c = pix[i].toInt() and 0xFF
            val key = (ent shl 8) or c
            var hi = (key * 31 and 0x7FFFFFFF) % hsize
            var found = false
            while (hkeys[hi] != -1) {
                if (hkeys[hi] == key) { ent = hvals[hi]; found = true; break }
                hi = (hi + 1) % hsize
            }
            if (found) continue
            emit(ent, clearCode, eofCode)
            ent = c
            if (freeEnt < 4096) {
                hkeys[hi] = key; hvals[hi] = freeEnt++
            } else {
                java.util.Arrays.fill(hkeys, -1)
                freeEnt = clearCode + 2
                clearFlg = true
                emit(clearCode, clearCode, eofCode)
            }
        }
        emit(ent, clearCode, eofCode)
        emit(eofCode, clearCode, eofCode)
        if (curBits > 0) addByte(curAccum and 0xFF)
        flushBlock()
        out.write(0)
    }

    private fun emit(code: Int, clearCode: Int, eofCode: Int) {
        curAccum = curAccum or (code shl curBits)
        curBits += nBits
        while (curBits >= 8) {
            addByte(curAccum and 0xFF)
            curAccum = curAccum ushr 8
            curBits -= 8
        }
        if (freeEnt > maxCode || clearFlg) {
            if (clearFlg) {
                nBits = 9; maxCode = 511; clearFlg = false
            } else {
                nBits++
                maxCode = if (nBits == 12) 4096 else (1 shl nBits) - 1
            }
        }
        if (code == eofCode) {
            while (curBits > 0) {
                addByte(curAccum and 0xFF)
                curAccum = curAccum ushr 8
                curBits -= 8
            }
            curBits = 0
        }
    }

    private fun addByte(b: Int) {
        block[blockLen++] = b.toByte()
        if (blockLen >= 254) flushBlock()
    }

    private fun flushBlock() {
        if (blockLen > 0) {
            out.write(blockLen)
            out.write(block, 0, blockLen)
            blockLen = 0
        }
    }
}
