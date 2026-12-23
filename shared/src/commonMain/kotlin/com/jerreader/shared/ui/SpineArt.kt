package com.jerreader.shared.ui

import kotlin.math.pow

data class SpineArt(val base: Int, val band: Int, val ink: Int, val pages: Int) {
    companion object {
        val palette = listOf(0x35605b, 0x894d40, 0x354867, 0x61507b, 0xbda46c, 0x405849,
            0x9c5661, 0x536779, 0xb16847, 0x536356, 0x543d44, 0x587c7e)

        fun epubPages(bytes: Long) = (bytes / 2400 + if (bytes % 2400 > 0) 1 else 0)
            .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

        fun size(kind: String, pages: Int, shelf: Double): Pair<Double, Double> {
            val h = when (kind) {
                "pdf" -> 156
                "comic" -> 152
                else -> 141 + 3 * (pages % 6)
            }
            return (13 + 0.056 * pages).coerceIn(22.0, 46.0) * shelf / 156 to h * shelf / 156
        }

        fun contrast(first: Int, second: Int): Double {
            fun luma(rgb: Int): Double {
                fun linear(shift: Int): Double {
                    val v = (rgb ushr shift and 255) / 255.0
                    return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
                }
                return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0) + 0.05
            }
            val a = luma(first)
            val b = luma(second)
            return maxOf(a, b) / minOf(a, b)
        }

        fun from(fingerprint: String, pixels: IntArray = intArrayOf(), pages: Int = 200): SpineArt {
            val bins = mutableMapOf<Int, IntArray>()
            for (pixel in pixels) {
                val r = pixel ushr 16 and 255
                val g = pixel ushr 8 and 255
                val b = pixel and 255
                if (maxOf(r, g, b) <= 24 || minOf(r, g, b) >= 232) continue
                val key = ((r shr 5) shl 6) or ((g shr 5) shl 3) or (b shr 5)
                val bin = bins.getOrPut(key) { IntArray(4) }
                bin[0]++
                bin[1] += r
                bin[2] += g
                bin[3] += b
            }
            val colors = bins.keys.sortedWith(compareByDescending<Int> { bins.getValue(it)[0] }.thenBy { it })
                .take(2).map {
                    val v = bins.getValue(it)
                    (v[1] / v[0] shl 16) or (v[2] / v[0] shl 8) or (v[3] / v[0])
                }
            val index = fingerprint.encodeToByteArray().fold(0) { h, v -> (31 * h + (v.toInt() and 255)) % palette.size }
            var tone = colors.firstOrNull() ?: palette[index]
            val ivory = 0xfff8e6
            val inkBlack = 0x14161a
            val label = if (contrast(tone, ivory) >= contrast(tone, inkBlack)) ivory else inkBlack
            val step = if (label == ivory) -1 else 1
            fun adjusted(shift: Int) = ((tone ushr shift and 255) + step).coerceIn(0, 255) shl shift
            while (contrast(tone, label) < 4.5) tone = adjusted(16) or adjusted(8) or adjusted(0)
            return SpineArt(tone, colors.getOrNull(1) ?: tone, label, pages.coerceAtLeast(1))
        }
    }
}
