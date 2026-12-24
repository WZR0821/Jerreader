package com.jerreader.shared.lexical

/**
 * Tap-word segmentation (2.10.0 R3 batch 3a): which unit a tap on a character selects when the
 * translation window sends 【词】 to the model. A line-by-line port of the reference
 * implementation `prework/tap-seg/segment.py` (ALGORITHM.md; the [C] [B] [J1]... marks in the
 * comments are that document's section numbers). Both platforms must give the same units on every
 * case of shared/parity/tap_word_units.json (tap_word_units_reference.json is the Python output).
 *
 * Everything is counted in Unicode scalars (code points), never UTF-16 units; offsets are converted
 * at the entry and the exit only. Characters are compared by code point, so nothing here depends on
 * the platform's string equality. NFKC is injected (java.text.Normalizer on Android and the JVM tests),
 * used only for dictionary keys and the English article/abbreviation test, never for the text itself.
 */
data class TapWordUnit(val start: Int, val end: Int, val isFunction: Boolean)

/**
 * `shared/data/ja_lexicon.tsv`: headword to the set of its parts of speech (JMdict `p` tags, one bit
 * each), built once and kept in memory. Both the map keys and the lookup keys are NFKC.
 */
class TapWordLexicon(
    private val map: Map<String, Long>,
    private val tagBits: Map<String, Int>,
    private val nfkc: (String) -> String
) {
    val size: Int get() = map.size

    /** The bit set for these tag names; a tag the data never uses contributes nothing. */
    fun mask(vararg tags: String): Long {
        var m = 0L
        for (tag in tags) tagBits[tag]?.let { m = m or (1L shl it) }
        return m
    }

    /** The POS bits of [key] (NFKC first), 0 when the key is not a headword. */
    fun lookup(key: String): Long = map[nfkc(key)] ?: 0L

    companion object {
        /** Parses the file: `#` lines are comments, every other line is `key TAB pos,pos`. */
        fun parse(text: String, nfkc: (String) -> String): TapWordLexicon {
            val map = HashMap<String, Long>(65536)
            val bits = HashMap<String, Int>()
            var start = 0
            val n = text.length
            while (start < n) {
                var end = text.indexOf('\n', start)
                if (end < 0) end = n
                if (end > start && text[start] != '#') {
                    val tab = text.indexOf('\t', start)
                    if (tab in (start + 1) until end) {
                        val key = text.substring(start, tab)
                        var mask = 0L
                        var p = tab + 1
                        while (p <= end) {
                            var q = text.indexOf(',', p)
                            if (q < 0 || q > end) q = end
                            if (q > p) {
                                val tag = text.substring(p, q)
                                var bit = bits[tag]
                                if (bit == null) {
                                    bit = bits.size
                                    check(bit < 63) { "more than 63 part-of-speech tags in ja_lexicon.tsv" }
                                    bits[tag] = bit
                                }
                                mask = mask or (1L shl bit)
                            }
                            p = q + 1
                        }
                        map[key] = (map[key] ?: 0L) or mask
                    }
                }
                start = end + 1
            }
            return TapWordLexicon(map, bits, nfkc)
        }

        /** `zh_words.txt`: one word per line. */
        fun parseWords(text: String): Set<String> {
            val out = HashSet<String>(131072)
            var start = 0
            val n = text.length
            while (start < n) {
                var end = text.indexOf('\n', start)
                if (end < 0) end = n
                if (end > start) {
                    val line = text.substring(start, end)
                    if (line.isNotBlank()) out.add(line)
                }
                start = end + 1
            }
            return out
        }
    }
}

class TapWordSegmenter(
    private val lexicon: TapWordLexicon,
    private val zhWords: Set<String>,
    private val nfkc: (String) -> String
) {
    /** Offsets are UTF-16; null when the tap is on white space (or out of range). Only the tapped sentence is segmented. */
    fun unitAt(text: String, language: String, at: Int): TapWordUnit? {
        val t = Txt(text)
        val i = t.scalarAt(at)
        if (i < 0) return null
        val (a, b) = sentenceBounds(t, i)
        for (u in segment(t, language, a, b)) {
            if (u.a <= i && i < u.b) return TapWordUnit(t.off[u.a], t.off[u.b], u.func)
        }
        return null
    }

    /** Whether the Japanese table has [word] whole. */
    fun isJapaneseHeadword(word: String): Boolean = lexicon.lookup(word) != 0L

    /** All units of [text] (sentence by sentence), in UTF-16 offsets. */
    fun units(text: String, language: String): List<TapWordUnit> {
        val t = Txt(text)
        val out = ArrayList<TapWordUnit>()
        var a = 0
        while (a < t.n) {
            val b = sentenceBounds(t, a).second
            for (u in segment(t, language, a, b)) out.add(TapWordUnit(t.off[u.a], t.off[u.b], u.func))
            a = b
        }
        return out
    }

    // ------------------------------------------------------------ text, [C], [B]

    private class Txt(val s: String) {
        val n: Int
        val cps: IntArray
        val off: IntArray
        val cl: IntArray

        init {
            var count = 0
            var x = 0
            while (x < s.length) {
                x += if (s[x].isHighSurrogate() && x + 1 < s.length && s[x + 1].isLowSurrogate()) 2 else 1
                count++
            }
            n = count
            cps = IntArray(count)
            off = IntArray(count + 1)
            cl = IntArray(count)
            x = 0
            var k = 0
            while (x < s.length) {
                val c = s[x]
                val cp: Int
                val len: Int
                if (c.isHighSurrogate() && x + 1 < s.length && s[x + 1].isLowSurrogate()) {
                    cp = 0x10000 + ((c.code - 0xD800) shl 10) + (s[x + 1].code - 0xDC00)
                    len = 2
                } else {
                    cp = c.code
                    len = 1
                }
                cps[k] = cp
                off[k] = x
                cl[k] = classOf(cp)
                x += len
                k++
            }
            off[count] = s.length
        }

        fun sub(i: Int, j: Int): String = s.substring(off[i], off[j])

        /** The scalar holding UTF-16 offset [at], or -1. */
        fun scalarAt(at: Int): Int {
            if (at < 0 || at >= s.length) return -1
            var lo = 0
            var hi = n - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (off[mid + 1] <= at) lo = mid + 1 else if (off[mid] > at) hi = mid - 1 else return mid
            }
            return -1
        }

        fun matches(j: Int, surf: IntArray): Boolean {
            if (j + surf.size > n) return false
            for (x in surf.indices) if (cps[j + x] != surf[x]) return false
            return true
        }
    }

    private class Seg(var a: Int, var b: Int, val func: Boolean, var kind: Kind, var pos: Long = 0L)

    private enum class Kind { NOUN, WORD, SYM, KATA, NUM, FUNC, PREFIX, KANA }

    private fun sentenceBounds(t: Txt, i: Int): Pair<Int, Int> {
        var a = i
        while (a > 0 && !isTerminator(t.cps[a - 1])) a--
        var b = i
        while (b < t.n && !isTerminator(t.cps[b])) b++
        if (b < t.n) b++
        return a to b
    }

    private fun isTerminator(cp: Int): Boolean = when (cp) {
        0x3002, 0xFF01, 0xFF1F, 0x21, 0x3F, 0x0A, 0x0D, 0x2028, 0x2029 -> true
        else -> false
    }

    /** [C2] a P/M scalar plus the marks glued to it; a ZWJ also glues the scalar after it. */
    private fun symbolEnd(t: Txt, i: Int, b: Int): Int {
        var j = i + 1
        while (j < b && t.cl[j] == M) {
            if (t.cps[j] == 0x200D && j + 1 < b) j += 2 else j += 1
        }
        return j
    }

    private fun segment(t: Txt, lang: String, a: Int, b: Int): List<Seg> = when (lang) {
        "ja" -> jaSegment(t, a, b)
        "zh" -> zhSegment(t, a, b)
        else -> enSegment(t, a, b)
    }

    // ------------------------------------------------------------ Japanese

    private val nounish = lexicon.mask(
        "n", "pn", "adv", "adv-to", "adj-no", "adj-na", "adj-pn", "adj-t", "adj-f", "num", "ctr", "suf",
        "n-suf", "n-pref", "pref", "int", "conj", "exp", "unc", "vs"
    )
    private val posAdjNa = lexicon.mask("adj-na")
    private val posVs = lexicon.mask("vs")
    private val posExp = lexicon.mask("exp")
    private val posAdjI = lexicon.mask("adj-i")
    private val posV1 = lexicon.mask("v1", "v1-s", "vk")
    private val posRuVerb = lexicon.mask("v1", "v1-s", "vk", "vs-i")
    private val posV5RI = lexicon.mask("v5r-i")
    private val posTimeLike = lexicon.mask("adv", "pn", "adj-pn")
    private val posCounter = lexicon.mask("ctr", "n-suf", "suf")
    private val v5Pos: Map<Char, Long> = mapOf(
        'う' to lexicon.mask("v5u", "v5u-s"), 'く' to lexicon.mask("v5k", "v5k-s"), 'ぐ' to lexicon.mask("v5g"),
        'す' to lexicon.mask("v5s"), 'つ' to lexicon.mask("v5t"), 'ぬ' to lexicon.mask("v5n"),
        'ぶ' to lexicon.mask("v5b"), 'む' to lexicon.mask("v5m"),
        'る' to lexicon.mask("v5r", "v5r-i", "v5aru")
    )
    private class OnBin(val u: Char, val pos: Long, val state: St)
    private val onbin: Map<Char, List<OnBin>> = mapOf(
        'っ' to listOf(
            OnBin('う', lexicon.mask("v5u", "v5u-s"), St.ONT), OnBin('つ', lexicon.mask("v5t"), St.ONT),
            OnBin('る', lexicon.mask("v5r", "v5r-i", "v5aru"), St.ONT), OnBin('く', lexicon.mask("v5k-s"), St.ONT)
        ),
        'い' to listOf(
            OnBin('く', lexicon.mask("v5k"), St.ONT), OnBin('ぐ', lexicon.mask("v5g"), St.OND),
            OnBin('る', lexicon.mask("v5aru"), St.V5I)
        ),
        'ん' to listOf(
            OnBin('ぬ', lexicon.mask("v5n"), St.OND), OnBin('ぶ', lexicon.mask("v5b"), St.OND),
            OnBin('む', lexicon.mask("v5m"), St.OND)
        ),
        'し' to listOf(OnBin('す', lexicon.mask("v5s"), St.ONT))
    )

    private fun jaFunctionLen(t: Txt, i: Int, b: Int): Int {
        for (w in JA_FUNCTION) {
            if (i + w.size <= b && t.matches(i, w)) return w.size
        }
        return 0
    }

    /** [J5] tileable: p = scalars [i, j) is a concatenation of function words (には = に + は). */
    private fun tileable(t: Txt, i: Int, j: Int): Boolean {
        val len = j - i
        val ok = BooleanArray(len + 1)
        ok[0] = true
        for (e in 1..len) {
            for (w in JA_FUNCTION) {
                if (w.size <= e && ok[e - w.size] && t.matches(i + e - w.size, w)) {
                    ok[e] = true
                    break
                }
            }
        }
        return ok[len]
    }

    private fun chainEnd(t: Txt, state: St, j: Int, b: Int, steps: Int = 0): Int {
        var best = if (ACCEPTING[state.ordinal]) j else -1
        if (steps >= MAX_CHAIN_STEPS) return best
        for (tr in TRANSITIONS[state.ordinal]) {
            val k = j + tr.surf.size
            if (k <= b && t.matches(j, tr.surf)) {
                val e = chainEnd(t, tr.next, k, b, steps + 1)
                if (e > best) best = e
            }
        }
        return best
    }

    /** [J3b] p = A + f + R, A ending in kanji and a dictionary word, f a case/binding particle. */
    private fun particleInside(t: Txt, i: Int, hj: Int): Boolean {
        for (x in 1 until (hj - i)) {
            val cp = t.cps[i + x]
            if (isInnerParticle(cp) && t.cl[i + x - 1] == K && (lexicon.lookup(t.sub(i, i + x)) and nounish) != 0L) return true
        }
        return false
    }

    private fun isInnerParticle(cp: Int): Boolean = when (cp) {
        'は'.code, 'が'.code, 'を'.code, 'に'.code, 'で'.code, 'と'.code, 'も'.code, 'へ'.code -> true
        else -> false
    }

    private class HeadState(val state: St, val key: String)

    /** [J3] every interpretation of the head string p = scalars [i, hj), in the fixed order. */
    private fun headStates(t: Txt, i: Int, hj: Int): List<HeadState> {
        val out = ArrayList<HeadState>(4)
        val p = t.sub(i, hj)
        val pos = lexicon.lookup(p)
        val lastCp = t.cps[hj - 1]
        val last = if (lastCp <= 0xFFFF) lastCp.toChar() else '\u0000'
        if ((pos and nounish) != 0L) {
            out.add(HeadState(St.N, p))
            if ((pos and posAdjNa) != 0L) out.add(HeadState(St.NA, p))
            if ((pos and posVs) != 0L) out.add(HeadState(St.VS, p))
        }
        val lastV5 = v5Pos[last]
        if (lastV5 != null && (pos and lastV5) != 0L) out.add(HeadState(St.DICT, p))
        if (last == 'る' && (pos and posRuVerb) != 0L) out.add(HeadState(St.DICT, p))
        if (last == 'い' && (pos and posAdjI) != 0L) out.add(HeadState(St.AID, p))
        if ((lexicon.lookup(p + "る") and posV1) != 0L) out.add(HeadState(St.V1, p + "る"))
        if ((lexicon.lookup(p + "い") and posAdjI) != 0L) out.add(HeadState(St.AI, p + "い"))
        if (hj - i >= 2 && t.cl[hj - 1] == H) {
            val stem = t.sub(i, hj - 1)
            for (u in ROW_ORDER) {
                val row = ROWS.getValue(u)
                if (last == row[0] || last == row[1] || last == row[3] || last == row[4]) {
                    val key = stem + u
                    val keyPos = lexicon.lookup(key)
                    if ((keyPos and v5Pos.getValue(u)) != 0L) {
                        if (last == row[0] && !(u == 'る' && (keyPos and posV5RI) != 0L)) out.add(HeadState(St.V5A, key))
                        else if (last == row[1]) out.add(HeadState(St.V5I, key))
                        else if (last == row[3]) out.add(HeadState(St.V5E, key))
                        else if (last == row[4]) out.add(HeadState(St.V5O, key))
                    }
                }
            }
            for (o in onbin[last].orEmpty()) {
                val key = stem + o.u
                if ((lexicon.lookup(key) and o.pos) != 0L) out.add(HeadState(o.state, key))
            }
        }
        return out
    }

    private class Content(val end: Int, val kind: Kind, val pos: Long)

    /** [J3] best content candidate at i, or null. */
    private fun jaContent(t: Txt, i: Int, b: Int, hiraStart: Boolean): Content? {
        var bestEnd = 0
        var bestLen = 0
        var bestOrder = 0
        var bestKind = Kind.WORD
        var bestPos = 0L
        var have = false
        var j = i
        while (j < b && j - i < MAX_HEAD && (t.cl[j] == K || t.cl[j] == H)) j++
        for (hj in j downTo i + 1) {
            val states = headStates(t, i, hj)
            var tileCache = -1
            for ((order, hs) in states.withIndex()) {
                val st = hs.state
                if (st == St.N && hiraStart) {
                    if (tileCache < 0) tileCache = if (tileable(t, i, hj)) 1 else 0
                    if (tileCache == 1) continue
                }
                if ((st == St.N || st == St.NA || st == St.VS || (lexicon.lookup(hs.key) and posExp) != 0L) &&
                    particleInside(t, i, hj)
                ) continue
                val e = chainEnd(t, st, hj, b)
                if (e < 0) continue
                val kind = if (st == St.N && e == hj) Kind.NOUN else Kind.WORD
                val candLen = hj - i
                val candOrder = -order
                if (!have || beats(e, candLen, candOrder, bestEnd, bestLen, bestOrder)) {
                    have = true
                    bestEnd = e; bestLen = candLen; bestOrder = candOrder; bestKind = kind
                    bestPos = if (kind == Kind.NOUN) lexicon.lookup(t.sub(i, hj)) else 0L
                }
            }
        }
        if (hiraStart) { // [J3c] kana する / くる / 敬語動詞: fixed tables
            for ((order, st) in listOf(St.SURU, St.KURU, St.KEIGO).withIndex()) {
                val e = chainEnd(t, st, i, b)
                if (e > i && (!have || beats(e, 0, -order, bestEnd, bestLen, bestOrder))) {
                    have = true
                    bestEnd = e; bestLen = 0; bestOrder = -order; bestKind = Kind.WORD; bestPos = 0L
                }
            }
        }
        return if (have) Content(bestEnd, bestKind, bestPos) else null
    }

    /** Tuple comparison (end, headLen, -order): strictly greater replaces. */
    private fun beats(e: Int, l: Int, o: Int, be: Int, bl: Int, bo: Int): Boolean =
        if (e != be) e > be else if (l != bl) l > bl else o > bo

    /** [J6] numeral (+ counter) at i: (numeral end, unit end). */
    private fun jaNumber(t: Txt, i: Int, b: Int): Pair<Int, Int> {
        var j = i
        if (t.cl[i] == D) {
            while (j < b && (t.cl[j] == D ||
                    (j > i && (t.cps[j] == 0x2C || t.cps[j] == 0x2E || t.cps[j] == 0xFF0C || t.cps[j] == 0xFF0E) &&
                        j + 1 < b && t.cl[j + 1] == D))
            ) j++
        } else {
            while (j < b && isKanjiNum(t.cps[j])) j++
        }
        for (n in intArrayOf(2, 1)) {
            var k = j + n
            if (k > b || t.cl[k - 1] != K) continue
            var allKH = true
            for (x in j until k) if (t.cl[x] != K && t.cl[x] != H) allKH = false
            if (!allKH) continue
            val c = t.sub(j, k)
            if ((lexicon.lookup(c) and posCounter) != 0L || (n == 1 && isCounterExtra(t.cps[j]))) {
                if (k < b && isCounterTail(t.cps[k])) k++
                return j to k
            }
        }
        return j to j
    }

    private fun isKanjiNum(cp: Int): Boolean = when (cp) {
        '〇'.code, '一'.code, '二'.code, '三'.code, '四'.code, '五'.code, '六'.code, '七'.code, '八'.code, '九'.code,
        '十'.code, '百'.code, '千'.code, '万'.code, '億'.code, '兆'.code -> true
        else -> false
    }

    private fun isCounterExtra(cp: Int): Boolean = when (cp) {
        '円'.code, '元'.code, '秒'.code, '杯'.code, '足'.code, '週'.code, '点'.code, '着'.code, '位'.code -> true
        else -> false
    }

    private fun isCounterTail(cp: Int): Boolean = cp == '間'.code || cp == '目'.code || cp == '半'.code

    /** [J2] greedy left to right over scalars [a, b). */
    private fun jaSegment(t: Txt, a: Int, b: Int): List<Seg> {
        val out = ArrayList<Seg>()
        var i = a
        while (i < b) {
            val c = t.cl[i]
            if (c == S) { i++; continue }
            if (c == P || c == M) {
                val j = symbolEnd(t, i, b)
                out.add(Seg(i, j, true, Kind.SYM))
                i = j
                continue
            }
            if (c == L) {
                var j = i
                while (j < b && (t.cl[j] == L || t.cl[j] == D)) j++
                out.add(Seg(i, j, false, Kind.WORD))
                i = j
                continue
            }
            if (c == T) {
                var j = i
                while (j < b && t.cl[j] == T) j++
                val pos = lexicon.lookup(t.sub(i, j))
                var e = j
                if ((pos and posAdjNa) != 0L) e = maxOf(e, chainEnd(t, St.NA, j, b))
                if ((pos and posVs) != 0L) e = maxOf(e, chainEnd(t, St.VS, j, b))
                out.add(Seg(i, e, false, if (e == j) Kind.KATA else Kind.WORD))
                i = e
                continue
            }
            if (c == D || (c == K && isKanjiNum(t.cps[i]))) {
                val (ne, ue) = jaNumber(t, i, b)
                val cont = if (c == K) jaContent(t, i, b, false) else null
                if (cont == null || ue > cont.end || (ue == cont.end && ue > ne)) {
                    out.add(Seg(i, ue, false, Kind.NUM))
                    i = ue
                } else {
                    out.add(Seg(i, cont.end, false, cont.kind, cont.pos))
                    i = cont.end
                }
                continue
            }
            if (c == K) {
                val cont = jaContent(t, i, b, false)
                if (cont == null) {
                    out.add(Seg(i, i + 1, false, Kind.NOUN, 0L))
                    i++
                } else {
                    out.add(Seg(i, cont.end, false, cont.kind, cont.pos))
                    i = cont.end
                }
                continue
            }
            // hiragana [J5]
            val fl = jaFunctionLen(t, i, b)
            val cont = jaContent(t, i, b, true)
            if (cont != null && cont.end - i > fl) {
                out.add(Seg(i, cont.end, false, cont.kind, cont.pos))
                i = cont.end
            } else if (fl > 0) {
                out.add(Seg(i, i + fl, true, Kind.FUNC))
                i += fl
            } else {
                val cp = t.cps[i]
                out.add(Seg(i, i + 1, false, if (cp == 'お'.code || cp == 'ご'.code) Kind.PREFIX else Kind.KANA))
                i++
            }
        }
        return jaMerge(t, out)
    }

    /** [J7] a pure-kanji noun piece; a multi-kanji piece tagged adv/pn/adj-pn stays alone. */
    private fun mergeableNoun(t: Txt, u: Seg): Boolean {
        if (u.kind != Kind.NOUN) return false
        for (x in u.a until u.b) if (t.cl[x] != K) return false
        if (u.b - u.a >= 2 && (u.pos and posTimeLike) != 0L) return false
        return true
    }

    private fun jaMerge(t: Txt, us: List<Seg>): List<Seg> {
        val out = ArrayList<Seg>()
        for (u in us) {
            if (out.isNotEmpty()) {
                val prev = out[out.size - 1]
                val adj = prev.b == u.a
                if (adj && prev.kind == Kind.KANA && u.kind == Kind.KANA) { prev.b = u.b; continue }
                if (adj && mergeableNoun(t, prev) && mergeableNoun(t, u)) { prev.b = u.b; prev.pos = 0L; continue }
                if (adj && prev.kind == Kind.PREFIX && u.kind == Kind.NOUN && t.cl[u.a] == K) {
                    prev.b = u.b; prev.kind = Kind.NOUN; prev.pos = 0L; continue
                }
                if (adj && isHonorific(t.sub(u.a, u.b)) && (prev.kind == Kind.KATA || mergeableNoun(t, prev))) {
                    prev.b = u.b; prev.kind = Kind.WORD; continue
                }
            }
            out.add(u)
        }
        return out
    }

    private fun isHonorific(s: String): Boolean = when (s) {
        "さん", "さま", "様", "くん", "君", "ちゃん", "氏", "殿" -> true
        else -> false
    }

    // ------------------------------------------------------------ English

    private fun wordChar(c: Int): Boolean = c == L || c == D

    /** [E1] one word: alnum run joined by apostrophes, hyphens, decimal marks; then an abbreviation period (D9). */
    private fun enWordEnd(t: Txt, i: Int, b: Int): Int {
        var j = i
        while (true) {
            while (j < b && (wordChar(t.cl[j]) || t.cl[j] == M)) j++
            if (j + 1 < b && wordChar(t.cl[j + 1]) && j > i) {
                val cp = t.cps[j]
                if ((cp == 0x27 || cp == 0x2019) && t.cl[j - 1] == L && t.cl[j + 1] == L) { j++; continue }
                if (cp == 0x2D || cp == 0x2010 || cp == 0x2011) { j++; continue }
                if ((cp == 0x2C || cp == 0x2E || cp == 0x3A) && t.cl[j - 1] == D && t.cl[j + 1] == D) { j++; continue }
                if (cp == 0x2E && j + 2 < b && t.cps[j + 2] == 0x2E && t.cl[j - 1] == L &&
                    (j - 1 == i || t.cps[j - 2] == 0x2E)
                ) { j++; continue }
            }
            break
        }
        if (j < b && t.cps[j] == 0x2E) {
            val w = nfkc(t.sub(i, j)).lowercase()
            if (w in ABBREV || (codePointCount(w) >= 3 && secondIsDot(w))) j++
        }
        return j
    }

    private fun codePointCount(s: String): Int {
        var n = 0
        var x = 0
        while (x < s.length) {
            x += if (s[x].isHighSurrogate() && x + 1 < s.length && s[x + 1].isLowSurrogate()) 2 else 1
            n++
        }
        return n
    }

    /** The second scalar of [w] is a full stop. */
    private fun secondIsDot(w: String): Boolean {
        val firstLen = if (w[0].isHighSurrogate() && w.length > 1 && w[1].isLowSurrogate()) 2 else 1
        return firstLen < w.length && w[firstLen] == '.'
    }

    private fun enSegment(t: Txt, a: Int, b: Int): List<Seg> {
        val out = ArrayList<Seg>()
        var i = a
        while (i < b) {
            val c = t.cl[i]
            if (c == S) {
                i++
            } else if (wordChar(c)) {
                val j = enWordEnd(t, i, b)
                out.add(Seg(i, j, nfkc(t.sub(i, j)).lowercase() in ARTICLES, Kind.WORD))
                i = j
            } else if (c == K || c == H || c == T) {
                out.add(Seg(i, i + 1, false, Kind.WORD))
                i++
            } else {
                val j = symbolEnd(t, i, b)
                out.add(Seg(i, j, true, Kind.SYM))
                i = j
            }
        }
        return out
    }

    // ------------------------------------------------------------ Chinese

    private fun zhFmm(t: Txt, a: Int, b: Int): List<Int> {
        val out = ArrayList<Int>()
        var i = a
        while (i < b) {
            var n = 1
            for (k in minOf(ZH_MAX, b - i) downTo 2) {
                if (t.sub(i, i + k) in zhWords) { n = k; break }
            }
            out.add(n)
            i += n
        }
        return out
    }

    private fun zhBmm(t: Txt, a: Int, b: Int): List<Int> {
        val out = ArrayList<Int>()
        var j = b
        while (j > a) {
            var n = 1
            for (k in minOf(ZH_MAX, j - a) downTo 2) {
                if (t.sub(j - k, j) in zhWords) { n = k; break }
            }
            out.add(n)
            j -= n
        }
        out.reverse()
        return out
    }

    /** [Z2] equal: it; else fewer words; then fewer single characters; then backward. */
    private fun zhPick(f: List<Int>, bk: List<Int>): List<Int> {
        if (f == bk) return f
        val fSingles = f.count { it == 1 }
        val bSingles = bk.count { it == 1 }
        val fLess = if (f.size != bk.size) f.size < bk.size else fSingles < bSingles
        return if (fLess) f else bk
    }

    private fun zhSegment(t: Txt, a: Int, b: Int): List<Seg> {
        val out = ArrayList<Seg>()
        var i = a
        while (i < b) {
            val c = t.cl[i]
            if (c == S) {
                i++
            } else if (c == K) {
                var j = i
                while (j < b && t.cl[j] == K) j++
                var x = i
                for (n in zhPick(zhFmm(t, i, j), zhBmm(t, i, j))) {
                    out.add(Seg(x, x + n, n == 1 && isZhFunction(t.cps[x]), Kind.WORD))
                    x += n
                }
                i = j
            } else if (wordChar(c)) {
                val j = enWordEnd(t, i, b)
                out.add(Seg(i, j, false, Kind.WORD))
                i = j
            } else if (c == H || c == T) {
                out.add(Seg(i, i + 1, false, Kind.WORD))
                i++
            } else {
                val j = symbolEnd(t, i, b)
                out.add(Seg(i, j, true, Kind.SYM))
                i = j
            }
        }
        return out
    }

    private fun isZhFunction(cp: Int): Boolean = when (cp) {
        '的'.code, '地'.code, '得'.code, '了'.code, '着'.code, '过'.code, '吗'.code, '呢'.code, '吧'.code, '啊'.code -> true
        else -> false
    }

    // ------------------------------------------------------------ tables

    private enum class St {
        V1, V5A, V5I, V5E, V5O, ONT, OND, DICT, TA, TE, AI, NAI, AID, AIKU, SOU, MASU, MASEN, MASHOU, NA, VS,
        SURU, KURU, V1X, KEIGO, N, END
    }

    private class Tr(val surf: IntArray, val next: St)

    companion object {
        private const val K = 1
        private const val H = 2
        private const val T = 3
        private const val D = 4
        private const val L = 5
        private const val S = 6
        private const val P = 7
        private const val M = 8

        private const val MAX_HEAD = 8
        private const val MAX_CHAIN_STEPS = 12
        private const val ZH_MAX = 4

        private val ARTICLES = setOf("a", "an", "the")
        private val ABBREV = setOf("mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "vs", "etc", "no", "fig", "vol", "inc", "ltd", "co")

        /** [C] inclusive ranges, checked in this order, first hit wins; no hit = P. */
        private val RANGES = intArrayOf(
            0x0009, 0x000D, S, 0x0020, 0x0020, S, 0x00A0, 0x00A0, S, 0x2000, 0x200A, S, 0x2028, 0x2029, S,
            0x202F, 0x202F, S, 0x205F, 0x205F, S, 0x3000, 0x3000, S, 0xFEFF, 0xFEFF, S,
            0x0030, 0x0039, D, 0xFF10, 0xFF19, D,
            0x0041, 0x005A, L, 0x0061, 0x007A, L, 0xFF21, 0xFF3A, L, 0xFF41, 0xFF5A, L,
            0x00C0, 0x00D6, L, 0x00D8, 0x00F6, L, 0x00F8, 0x024F, L,
            0x0370, 0x03FF, L, 0x0400, 0x04FF, L, 0x1E00, 0x1EFF, L,
            0x0300, 0x036F, M, 0x200C, 0x200D, M, 0x20E3, 0x20E3, M,
            0xFE00, 0xFE0F, M, 0x1F3FB, 0x1F3FF, M, 0xE0020, 0xE007F, M, 0xE0100, 0xE01EF, M,
            0x3005, 0x3007, K, 0x30F5, 0x30F6, K,
            0x3400, 0x4DBF, K, 0x4E00, 0x9FFF, K, 0xF900, 0xFAFF, K, 0x20000, 0x2FFFF, K,
            0x3041, 0x3096, H, 0x3099, 0x309F, H,
            0x30A1, 0x30FA, T, 0x30FB, 0x30FF, T, 0x31F0, 0x31FF, T, 0xFF66, 0xFF9F, T
        )

        private fun classOf(cp: Int): Int {
            var x = 0
            while (x < RANGES.size) {
                if (cp >= RANGES[x] && cp <= RANGES[x + 1]) return RANGES[x + 2]
                x += 3
            }
            return P
        }

        private fun cps(s: String): IntArray = IntArray(s.length) { s[it].code }

        /** [J5] function words (particles + copula), longest first. */
        private val JA_FUNCTION: List<IntArray> = listOf(
            "は", "が", "を", "に", "で", "と", "も", "へ", "の", "や", "か", "ね", "よ", "な", "わ",
            "ぞ", "ぜ", "さ", "し", "ば", "から", "まで", "より", "ので", "のに", "けど", "けれど",
            "けれども", "ながら", "だけ", "しか", "ほど", "くらい", "ぐらい", "など", "ばかり", "こそ",
            "でも", "さえ", "すら", "って", "とか", "ねえ", "なあ", "よね", "かな", "かしら",
            "だ", "です", "でした", "だった", "でしょう", "だろう", "である"
        ).sortedByDescending { it.length }.map { cps(it) }

        private const val ROW_ORDER = "うくぐすつぬぶむる"
        private val ROWS: Map<Char, String> = mapOf(
            'う' to "わいうえお", 'く' to "かきくけこ", 'ぐ' to "がぎぐげご", 'す' to "さしすせそ",
            'つ' to "たちつてと", 'ぬ' to "なにぬねの", 'ぶ' to "ばびぶべぼ", 'む' to "まみむめも", 'る' to "らりるれろ"
        )

        private fun tr(surf: String, next: St) = Tr(cps(surf), next)

        /** [J4] D2: the transitions of a kana v5 auxiliary verb. */
        private fun v5Aux(dictForm: String, onbinState: St): List<Tr> {
            val stem = dictForm.substring(0, dictForm.length - 1)
            val u = dictForm.last()
            val row = ROWS.getValue(u)
            val onbinKana = if (u != 'く' && u != 'ぐ') stem + (if (onbinState == St.ONT) "っ" else "ん") else stem + "い"
            val list = arrayListOf(
                tr(dictForm, St.DICT), tr(stem + row[1], St.V5I), tr(stem + row[3], St.V5E), tr(stem + row[4], St.V5O),
                tr(onbinKana, onbinState)
            )
            if (dictForm != "ある") list.add(tr(stem + row[0], St.V5A))
            return list
        }

        private val RENYOU_EXT = listOf(
            tr("ま", St.MASU), tr("た", St.AI), tr("そう", St.SOU), tr("ながら", St.END), tr("なさい", St.END)
        )
        private val TT = listOf(tr("た", St.TA), tr("て", St.TE), tr("たら", St.END), tr("たり", St.END))
        private val DD = listOf(tr("だ", St.TA), tr("で", St.TE), tr("だら", St.END), tr("だり", St.END))
        private val V1_TR: List<Tr> = listOf(
            tr("る", St.DICT), tr("れば", St.END), tr("ろ", St.END), tr("よう", St.END), tr("られ", St.V1),
            tr("させ", St.V1), tr("な", St.NAI), tr("ず", St.END), tr("ずに", St.END)
        ) + RENYOU_EXT + TT
        private val TE_AUX: List<Tr> =
            listOf(tr("い", St.V1)) +
                v5Aux("ある", St.ONT) +
                v5Aux("おく", St.ONT) +
                v5Aux("しまう", St.ONT) +
                listOf(tr("み", St.V1)) +
                listOf(tr("くる", St.DICT), tr("くれば", St.END), tr("き", St.V1), tr("こ", St.V1)) +
                listOf(
                    tr("いっ", St.ONT), tr("いか", St.V5A), tr("いき", St.V5I), tr("いく", St.DICT),
                    tr("いけ", St.V5E), tr("いこ", St.V5O)
                ) +
                listOf(tr("くれ", St.V1)) +
                v5Aux("もらう", St.ONT) +
                listOf(tr("あげ", St.V1))
        private val AI_TR = listOf(
            tr("い", St.AID), tr("かった", St.TA), tr("くて", St.TE), tr("く", St.AIKU),
            tr("ければ", St.END), tr("そう", St.SOU), tr("かろう", St.END)
        )

        /** state -> (accepting, transitions), [J4]; indexed by St.ordinal. */
        private val ACCEPTING = BooleanArray(St.entries.size)
        private val TRANSITIONS: Array<List<Tr>>

        init {
            val trans = Array<List<Tr>>(St.entries.size) { emptyList() }
            fun def(state: St, accepting: Boolean, list: List<Tr>) {
                ACCEPTING[state.ordinal] = accepting
                trans[state.ordinal] = list
            }
            def(St.V1, true, V1_TR)
            def(
                St.V5A, false,
                listOf(
                    tr("な", St.NAI), tr("れ", St.V1), tr("せ", St.V1), tr("され", St.V1), tr("ず", St.END),
                    tr("ずに", St.END), tr("ぬ", St.END)
                )
            )
            def(St.V5I, true, RENYOU_EXT)
            def(St.V5E, true, V1_TR + listOf(tr("ば", St.END)))
            def(St.V5O, false, listOf(tr("う", St.END)))
            def(St.ONT, false, TT)
            def(St.OND, false, DD)
            def(St.DICT, true, listOf(tr("だろう", St.END), tr("でしょう", St.END)))
            def(St.TA, true, listOf(tr("だろう", St.END), tr("でしょう", St.END)))
            def(St.TE, true, TE_AUX)
            def(St.AI, false, AI_TR)
            def(St.NAI, false, listOf(tr("いで", St.TE)) + AI_TR)
            def(St.AID, true, listOf(tr("です", St.END), tr("だろう", St.END), tr("でしょう", St.END)))
            def(St.AIKU, true, listOf(tr("な", St.AI)))
            def(
                St.SOU, true,
                listOf(
                    tr("だ", St.END), tr("です", St.END), tr("な", St.END), tr("に", St.END),
                    tr("だった", St.END), tr("でした", St.END)
                )
            )
            def(
                St.MASU, false,
                listOf(tr("す", St.END), tr("した", St.TA), tr("せん", St.MASEN), tr("しょう", St.MASHOU), tr("して", St.TE))
            )
            def(St.MASEN, true, listOf(tr("でした", St.END), tr("か", St.END)))
            def(St.MASHOU, true, listOf(tr("か", St.END)))
            def(
                St.NA, true,
                listOf(
                    tr("な", St.END), tr("に", St.END), tr("だ", St.END), tr("だった", St.END), tr("だろう", St.END),
                    tr("です", St.END), tr("でした", St.END), tr("でしょう", St.END), tr("で", St.END),
                    tr("ではな", St.AI), tr("じゃな", St.AI)
                )
            )
            def(
                St.VS, false,
                listOf(
                    tr("する", St.DICT), tr("すれば", St.END), tr("し", St.V1), tr("され", St.V1),
                    tr("させ", St.V1), tr("でき", St.V1), tr("せず", St.END)
                )
            )
            def(
                St.SURU, false,
                listOf(
                    tr("する", St.DICT), tr("すれば", St.END), tr("し", St.V1), tr("され", St.V1),
                    tr("させ", St.V1), tr("せず", St.END)
                )
            )
            def(St.KURU, false, listOf(tr("くる", St.DICT), tr("くれば", St.END), tr("き", St.V1X), tr("こ", St.V1X)))
            def(St.V1X, false, V1_TR)
            def(
                St.KEIGO, false,
                listOf("ござ", "なさ", "くださ", "いらっしゃ", "おっしゃ").flatMap { stem ->
                    listOf(
                        tr(stem + "る", St.DICT), tr(stem + "い", St.V5I), tr(stem + "っ", St.ONT),
                        tr(stem + "ら", St.V5A), tr(stem + "れ", St.V5E), tr(stem + "ろ", St.V5O)
                    )
                }
            )
            def(St.N, true, emptyList())
            def(St.END, true, emptyList())
            TRANSITIONS = trans
        }

        /**
         * The fallback while the tables are still being built (or could not be): one scalar is one unit,
         * a symbol with the marks glued to it ([C2]) is a function unit, white space is none. No lexicon needed.
         */
        fun singleCharacterUnitAt(text: String, at: Int): TapWordUnit? {
            val t = Txt(text)
            val i = t.scalarAt(at)
            if (i < 0) return null
            val c = t.cl[i]
            if (c == S) return null
            if (c == P || c == M) {
                var j = i + 1
                while (j < t.n && t.cl[j] == M) {
                    if (t.cps[j] == 0x200D && j + 1 < t.n) j += 2 else j += 1
                }
                return TapWordUnit(t.off[i], t.off[j], true)
            }
            return TapWordUnit(t.off[i], t.off[i + 1], false)
        }
    }
}

/**
 * A platform tokenizer can cut a kanji word the dictionary has whole (NLTokenizer gives 図書|館, Android's ICU cuts
 * others). Neighbouring all-kanji tokens that make a headword together are one word; the longest wins. The iOS twin
 * is in TapWordSegmenter.swift; both run shared/parity/kanji_word_join.json.
 */
object KanjiWordJoin {
    private const val MAXIMUM_LENGTH = 8

    /** [tokens] are `[start, end)` pairs in UTF-16 offsets, in order. */
    fun join(text: String, tokens: List<Pair<Int, Int>>, isHeadword: (String) -> Boolean): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(tokens.size)
        var first = 0
        while (first < tokens.size) {
            val start = tokens[first].first
            var last = first
            if (isKanji(text, tokens[first])) {
                var next = first + 1
                while (next < tokens.size && tokens[next].first == tokens[next - 1].second &&
                    isKanji(text, tokens[next]) && tokens[next].second - start <= MAXIMUM_LENGTH
                ) {
                    if (isHeadword(text.substring(start, tokens[next].second))) last = next
                    next += 1
                }
            }
            out += start to tokens[last].second
            first = last + 1
        }
        return out
    }

    private fun isKanji(text: String, token: Pair<Int, Int>): Boolean =
        token.first < token.second && (token.first until token.second).all {
            text[it] in '\u4E00'..'\u9FFF' || text[it] in '\u3400'..'\u4DBF' || text[it] == '\u3005'
        }
}
