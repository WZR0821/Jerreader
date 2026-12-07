package com.jerreader.shared.learning

import com.jerreader.shared.translation.canonicallyComposed

/** What the encounter rules need to know about one stored encounter. */
data class EncounterStamp(
    val id: String,
    val bookId: String? = null,
    val firstSeenAtMs: Long = 0,
    val lastSeenAtMs: Long = 0
)

/** 2.7.0 encounter rules (docs/SPEC_2.7.0.md 2.1), pinned by `shared/parity/word_encounter.json`. */
object WordEncounterRules {
    const val CAP = 30

    /** SHA-256 hex of `lookupKey|bookId|pageIndex|sentence`; the sentence is NFC with every white space removed. */
    fun key(lookupKey: String, bookId: String?, pageIndex: Int?, sentence: String?): String {
        val squeezed = canonicallyComposed(sentence.orEmpty()).filterNot { it.isWhitespace() }
        val raw = "$lookupKey|${bookId.orEmpty()}|${pageIndex?.toString().orEmpty()}|$squeezed"
        return Sha256.hex(raw.encodeToByteArray())
    }

    /**
     * Ids to keep, sorted ascending: at most [cap]; the first encounter (smallest (firstSeenAt, id)) always
     * stays, and of the rest the smallest (lastSeenAt, firstSeenAt, id) go first.
     */
    fun kept(encounters: List<EncounterStamp>, cap: Int = CAP): List<String> {
        if (encounters.size <= cap) return encounters.map { it.id }.sorted()
        val first = encounters.minWithOrNull(compareBy<EncounterStamp> { it.firstSeenAtMs }.thenBy { it.id }) ?: return emptyList()
        val rest = encounters.filter { it.id != first.id }.sortedWith(recency).takeLast((cap - 1).coerceAtLeast(0))
        return ((if (cap >= 1) listOf(first) else emptyList()) + rest).map { it.id }.sorted()
    }

    /** Ids to delete after adding one: the ones [kept] drops. */
    fun pruned(encounters: List<EncounterStamp>, cap: Int = CAP): List<String> {
        val keep = kept(encounters, cap).toSet()
        return encounters.map { it.id }.filter { it !in keep }
    }

    /**
     * The encounter a review card shows (spec 7.1.8): the word's encounters, only those of [bookId] when it
     * has any there, by (firstSeenAt, id); the one at index [answers] mod count.
     */
    fun rotate(encounters: List<EncounterStamp>, bookId: String?, answers: Int): EncounterStamp? {
        val pool = bookId?.let { id -> encounters.filter { it.bookId == id } }?.takeIf { it.isNotEmpty() } ?: encounters
        if (pool.isEmpty()) return null
        val ordered = pool.sortedWith(compareBy<EncounterStamp> { it.firstSeenAtMs }.thenBy { it.id })
        return ordered[answers.coerceAtLeast(0) % ordered.size]
    }

    /** The encounter to show for a word: in [bookId] if any, else all; the greatest (lastSeenAt, id). */
    fun best(encounters: List<EncounterStamp>, bookId: String? = null): EncounterStamp? {
        val pool = bookId?.let { id -> encounters.filter { it.bookId == id } }?.takeIf { it.isNotEmpty() } ?: encounters
        return pool.maxWithOrNull(compareBy<EncounterStamp> { it.lastSeenAtMs }.thenBy { it.id })
    }

    fun belongs(bookId: String, legacySourceBookId: String?, encounterBookIds: Collection<String?>): Boolean =
        legacySourceBookId == bookId || encounterBookIds.any { it == bookId }

    private val recency = compareBy<EncounterStamp> { it.lastSeenAtMs }.thenBy { it.firstSeenAtMs }.thenBy { it.id }
}

/** Plain SHA-256, so the key is the same on every target without a platform digest. */
internal object Sha256 {
    private val k = intArrayOf(
        0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
        -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
        -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
        -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0xbf1ca7b, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e
    )

    fun hex(message: ByteArray): String {
        val h = intArrayOf(
            0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19
        )
        val bitLength = message.size.toLong() * 8
        val paddedSize = ((message.size + 9 + 63) / 64) * 64
        val data = ByteArray(paddedSize)
        message.copyInto(data)
        data[message.size] = 0x80.toByte()
        for (i in 0 until 8) data[paddedSize - 1 - i] = (bitLength ushr (8 * i)).toByte()
        val w = IntArray(64)
        for (block in 0 until paddedSize / 64) {
            for (t in 0 until 16) {
                val o = block * 64 + t * 4
                w[t] = ((data[o].toInt() and 0xff) shl 24) or ((data[o + 1].toInt() and 0xff) shl 16) or
                    ((data[o + 2].toInt() and 0xff) shl 8) or (data[o + 3].toInt() and 0xff)
            }
            for (t in 16 until 64) {
                val s0 = w[t - 15].rotr(7) xor w[t - 15].rotr(18) xor (w[t - 15] ushr 3)
                val s1 = w[t - 2].rotr(17) xor w[t - 2].rotr(19) xor (w[t - 2] ushr 10)
                w[t] = w[t - 16] + s0 + w[t - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
            var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (t in 0 until 64) {
                val s1 = e.rotr(6) xor e.rotr(11) xor e.rotr(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + k[t] + w[t]
                val s0 = a.rotr(2) xor a.rotr(13) xor a.rotr(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        val digits = "0123456789abcdef"
        val out = StringBuilder(64)
        for (word in h) for (shift in 28 downTo 0 step 4) out.append(digits[(word ushr shift) and 0xf])
        return out.toString()
    }

    private fun Int.rotr(n: Int) = (this ushr n) or (this shl (32 - n))
}
