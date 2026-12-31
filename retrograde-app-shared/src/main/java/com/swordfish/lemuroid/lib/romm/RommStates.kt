package com.swordfish.lemuroid.lib.romm

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * Save states between devices. The Android app and RomM's web player keep just what the emulator core gives;
 * RetroArch packs that in a container of its own, often compressed. Used by both the Android and the Windows app.
 */
object RommStates {
    private val RZIP = byteArrayOf(35, 82, 90, 73, 80, 118, 1, 35)
    private const val MAX_SIZE = 512L * 1024 * 1024

    /** The names the apps give their states: "<game> - TV autosave.state", "- PC slot 2.state" and so on. */
    val NAME = Regex(" - (TV|phone|tablet|PC) (autosave|last spot|slot \\d+)\\.state$")

    /** The core's own state, whatever it came packed in. */
    fun raw(bytes: ByteArray): ByteArray {
        val state = if (bytes.size > 20 && RZIP.indices.all { bytes[it] == RZIP[it] }) unzip(bytes) else bytes
        if (state.size < 16 || String(state, 0, 7, Charsets.US_ASCII) != "RASTATE") return state
        val buffer = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN)
        var at = 8
        while (at + 8 <= state.size) {
            val name = String(state, at, 4, Charsets.US_ASCII)
            val size = buffer.getInt(at + 4)
            at += 8
            require(size >= 0 && size <= state.size - at) { "This save state is damaged" }
            if (name == "MEM ") return state.copyOfRange(at, at + size)
            if (name == "END ") break
            at += (size + 7) and 7.inv()
        }
        error("This save state has no game in it")
    }

    /** RetroArch's compressed files: chunks, each with its size in front. */
    private fun unzip(bytes: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val total = buffer.getLong(12)
        require(total in 1..MAX_SIZE) { "This save state is damaged" }
        val out = ByteArray(total.toInt())
        var done = 0
        var at = 20
        while (done < out.size) {
            require(at + 4 <= bytes.size) { "This save state is incomplete" }
            val size = buffer.getInt(at)
            at += 4
            require(size > 0 && size <= bytes.size - at) { "This save state is incomplete" }
            val inflater = Inflater()
            try {
                inflater.setInput(bytes, at, size)
                while (!inflater.finished() && done < out.size) {
                    val n = inflater.inflate(out, done, out.size - done)
                    require(n > 0 || inflater.finished()) { "This save state is damaged" }
                    done += n
                }
            } finally {
                inflater.end()
            }
            at += size
        }
        return out
    }
}
