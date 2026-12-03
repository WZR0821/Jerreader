package com.jerreader.android.lexical

import com.jerreader.android.lexical.JapaneseDeinflection.Candidate
import com.jerreader.android.lexical.JapaneseDeinflection.Kind
import com.jerreader.shared.domain.LanguageCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * 2.2.3: the bundled ECDICT / JMdict lookups on rows copied from the shipped
 * SQLite files (`shared/dictionaries`), without a device. The SQLite reads
 * themselves are covered by `BundledDictionaryStoreTest` on the emulator; iOS
 * runs the same cases.
 */
class BundledDictionaryLookupTest {
    private class EnglishRows : BundledEnglishRows {
        private class Entry(val row: BundledEnglishRow, val rank: Int)
        private val entries = mutableListOf<Entry>()
        private val formRows = mutableListOf<Triple<String, Long, String>>()

        fun add(id: Long, word: String, phonetic: String?, senses: String, rank: Int) = apply {
            entries += Entry(BundledEnglishRow(id, word, phonetic, senses), rank)
        }

        fun form(form: String, entry: Long, kind: String) = apply { formRows += Triple(form, entry, kind) }

        override fun forms(form: String) = formRows.filter { it.first == form }.map { it.second to it.third }
        override fun entryIds(key: String, limit: Int) = entries
            .filter { it.row.word.lowercase() == key }.sortedBy { it.rank }.take(limit).map { it.row.id }
        override fun entry(id: Long) = entries.firstOrNull { it.row.id == id }?.row
    }

    /** Keys as the build writes them: each kanji spelling, then each reading, ranked in that order. */
    private class JapaneseRows : BundledJapaneseRows {
        private val rows = mutableMapOf<Long, BundledJapaneseRow>()
        private val keys = mutableListOf<Triple<String, Long, Int>>()

        fun add(id: Long, kanji: String, readings: String, uk: Boolean, senses: String) = apply {
            rows[id] = BundledJapaneseRow(id, kanji, readings, senses, common = true, uk = uk)
            (kanji.split('\t') + readings.split('\t')).filter(String::isNotEmpty)
                .forEachIndexed { rank, key -> keys += Triple(key, id, rank) }
        }

        override fun entryIds(key: String, limit: Int) =
            keys.filter { it.first == key }.sortedBy { it.third }.take(limit).map { it.second }
        override fun entry(id: Long) = rows[id]
    }

    // Rows as stored in en-zh-ecdict.sqlite (ed6d3707).
    private val english = EnglishRows()
        .add(44543, "run", "rʌn", "n. 跑, 赛跑, 奔跑, 奔跑的路程, 趋向, 流出, 运转时间, 连续\n" +
            "vi. 跑, 奔跑, 跑步, 赛跑, 竞赛, 行驶, 运转, 进行, 蔓延\n" +
            "vt. 使跑, 参赛, 追究, 驾驶, 开动, 管理, 经营, 使流出, 运行\n" +
            "a. 熔化的, 融化的, 浇铸的\nrun的过去式和过去分词", 202)
        .add(44558, "running", "'rʌniŋ", "n. 赛跑, 流出, 运转\na. 流动的, 跑着的, 连续的", 3252)
        .add(8724, "child", "tʃaild", "n. 孩子, 产物, 追随者\n[医] 儿童", 114)
        .add(8741, "children", "'tʃildrən", "pl. 孩子, 孩子们", 23840)
        .add(45839, "see", "si:", "vt. 看见, 查看, 参观, 游览, 理解, 知道, 同意\nvi. 看, 观看, 注意, 知道, 考虑\nn. 主教的职位", 47)
        .add(45142, "saw", "sɒ:", "n. 锯子, 谚语\nvt. 锯, 锯开, 来回移动\nvi. 拉锯, 移动\nsee的过去式", 6947)
        .add(56387, "walk", "wɒ:k", "n. 走, 散步, 步行, 行走的路程, 竞走, 散步场所\nvi. 走路, 步行, 处世\nvt. 走过, 遛, 使走, 护送...走", 358)
        .form("ran", 44543, "past")
        .form("running", 44543, "ing")
        .form("children", 8724, "plural")
        .form("saw", 45839, "past")

    // Rows as stored in ja-zh-jmdict.sqlite (ee4c992a).
    private val japanese = JapaneseRows()
        .add(1208970, "株式", "かぶしき", false, """[{"p":["n"],"z":"股份","e":["share (in a company)","stock"]}]""")
        .add(1319060, "式", "しき", false, """[{"p":["n","n-suf"],"z":"样式；方式","e":["way","style","fashion"]},""" +
            """{"p":["n"],"z":"仪式；典礼","e":["ceremony","rite","ritual"]},{"p":["n"],"z":"婚礼","e":["wedding (ceremony)"]}]""")
        .add(1358280, "食べる", "たべる", false, """[{"p":["v1","vt"],"z":"吃；食用","e":["to eat"]},""" +
            """{"p":["v1","vt"],"z":"生活；谋生","e":["to live on (e.g. a salary)","to live off","to subsist on"]}]""")
        .add(1157170, "為る", "する", true, """[{"p":["vs-i"],"z":"做；干","e":["to do","to carry out","to perform"]}]""")
        .add(1009050, "", "ドキドキ\tどきどき\tどきんどきん\tドキンドキン", false,
            """[{"p":["adv","adv-to"],"z":"扑通扑通","e":["thump-thump","bang-bang","pit-a-pat"]},""" +
                """{"p":["vs"],"z":"心跳加速","e":["to beat fast (of one's heart)","to throb","to pound"]}]""")
        .add(1512670, "勉強", "べんきょう", false, """[{"p":["n","vs","vt"],"z":"学习","e":["study"]},""" +
            """{"p":["n","vs","vi"],"z":"勤奋","e":["diligence","working hard"]}]""")
        .add(1578850, "行く\t往く", "いく\tゆく", false, """[{"p":["v5k-s","vi"],"z":"去；前往","e":["to go","to move (towards)","to head (towards)"]}]""")
        .add(1589060, "行う\t行なう", "おこなう", false, """[{"p":["v5u","vt"],"z":"进行；实行","e":["to perform","to do","to conduct oneself"]}]""")
        .add(1576460, "卯", "う\tぼう", false, """[{"p":["n"],"z":"卯（地支，兔）","e":["the Rabbit (fourth sign of the Chinese zodiac)","the Hare"]}]""")
        .add(1577980, "居る", "いる", true, """[{"p":["v1","vi"],"z":"（人、动物）在；有","e":["to be (of animate objects)","to exist"]}]""")

    private fun en(word: String) = BundledEnglishDictionary.lookup(english, word, null)
    private fun ja(word: String, candidates: List<String> = emptyList()) =
        BundledJapaneseDictionary.lookup(japanese, word, null, candidates)

    // MARK: English

    @Test fun runIsItsOwnEntryWithEveryLineAndPartOfSpeech() {
        val run = BundledEnglishDictionary.lookup(english, "run", "I run every day.")
        assertNotNull(run); run!!
        assertEquals("run", run.surfaceForm)
        assertEquals("run", run.lemma)
        assertEquals("rʌn", run.reading)
        assertEquals(LanguageCode.ENGLISH, run.language)
        assertTrue(run.definitions.first(), run.definitions.first().startsWith("n."))
        assertEquals(5, run.definitions.size)
        assertEquals("n. / vi. / vt. / a.", run.partOfSpeech)
        assertNull(run.inflectionNote)
        assertEquals("内置词典：ECDICT · MIT", run.usageNote)
        assertEquals("ecdict-bundled-ed6d3707", run.providerIdentifier)
        assertEquals("I run every day.", run.sentenceContext)
    }

    @Test fun inflectedFormsGoToTheirBaseWord() {
        val ran = en("ran")!!
        assertEquals("run", ran.lemma)
        assertTrue(ran.inflectionNote!!.contains("过去式"))
        assertEquals("ran 是 run 的过去式", ran.inflectionNote)

        // The base word comes before a form's own entry, as in 读屏.
        val running = en("Running")!!
        assertEquals("Running", running.surfaceForm)
        assertEquals("run", running.lemma)
        assertEquals("Running 是 run 的现在分词", running.inflectionNote)

        val children = en("children")!!
        assertEquals("child", children.lemma)
        assertEquals("children 是 child 的复数", children.inflectionNote)
        // A domain label is a definition line but not a part of speech.
        assertEquals(listOf("n. 孩子, 产物, 追随者", "[医] 儿童"), children.definitions)
        assertEquals("n.", children.partOfSpeech)

        assertEquals("see", en("saw")!!.lemma)
        assertEquals("run", en(" ran, ")!!.lemma)
    }

    @Test fun regularInflectionsMissingFromTheFormsTable() {
        val walking = en("walking")!!
        assertEquals("walk", walking.lemma)
        assertEquals("walking 是 walk 的现在分词", walking.inflectionNote)
        assertEquals("walks 是 walk 的复数", en("walks")!!.inflectionNote)
    }

    @Test fun anEntryThatIsOnlyAFormGivesWayToItsBaseWord() {
        val rows = EnglishRows()
            .add(1, "go", "gou", "vi. 去, 走", 35)
            .add(2, "went", "went", "go的过去式", 900)
            .form("went", 1, "past")
        assertEquals("go", BundledEnglishDictionary.lookup(rows, "went", null)!!.lemma)
        // With no base word known, the form's own entry still answers.
        val alone = EnglishRows().add(2, "went", "went", "go的过去式", 900)
        assertEquals("went", BundledEnglishDictionary.lookup(alone, "went", null)!!.lemma)
        assertTrue(BundledEnglishDictionary.isOnlyAForm("go的过去式"))
        assertFalse(BundledEnglishDictionary.isOnlyAForm("n. 锯子\nsee的过去式"))
    }

    @Test fun unknownWordsAreLeftToTheNextLayer() {
        assertNull(en("qwzx"))
        assertNull(en(""))
        assertNull(en("  ,  "))
        assertNull(en("2026"))
    }

    @Test fun partOfSpeechTakesEachLinePrefixOnce() {
        assertEquals("vt. & vi. / abbr. / vt.",
            BundledEnglishDictionary.partOfSpeech(listOf("vt. & vi. 打", "[医] 儿童", "abbr. 缩写", "vt. 再", "vt. 又")))
        assertNull(BundledEnglishDictionary.partOfSpeech(listOf("run的过去式和过去分词", "[医] 儿童")))
        assertEquals(listOf("n. 跑", "vi. 跑"), BundledEnglishDictionary.senseLines("n. 跑\n\n vi. 跑 \n"))
        assertEquals("过去分词", BundledEnglishDictionary.formName("participle"))
        assertEquals("变形", BundledEnglishDictionary.formName("unknown"))
    }

    @Test fun englishLemmaCandidatesFollowReadingScreen() {
        assertTrue(("study" to "plural") in EnglishLemma.candidates("studies"))
        assertTrue(("stop" to "past") in EnglishLemma.candidates("stopped"))
        assertTrue(("make" to "ing") in EnglishLemma.candidates("making"))
        assertTrue(("die" to "ing") in EnglishLemma.candidates("dying"))
        assertTrue(("happy" to "comparative") in EnglishLemma.candidates("happier"))
        assertTrue(("busy" to "superlative") in EnglishLemma.candidates("busiest"))
        assertEquals("john" to "plural", EnglishLemma.candidates("John's").first())
        assertTrue(EnglishLemma.candidates("class").none { it.first == "clas" })
        assertTrue(EnglishLemma.candidates("is").isEmpty())
        // Each base once, under the first rule that proposed it.
        val bases = EnglishLemma.candidates("boxes").map { it.first }
        assertEquals(bases.distinct(), bases)
    }

    // MARK: Japanese

    @Test fun kabushikiGlossesInChineseAndEnglish() {
        val entry = ja("株式")!!
        assertEquals("株式", entry.lemma)
        assertEquals("かぶしき", entry.reading)
        assertEquals(LanguageCode.JAPANESE, entry.language)
        assertEquals("名词", entry.partOfSpeech)
        assertEquals(listOf("股份（share (in a company); stock）"), entry.definitions)
        assertTrue(entry.definitions.any { "股份" in it && "share (in a company)" in it })
        assertNull(entry.inflectionNote)
        assertEquals("内置词典：JMdict · CC BY-SA 4.0", entry.usageNote)
        assertEquals("jmdict-bundled-ee4c992a", entry.providerIdentifier)
    }

    @Test fun aReadingFindsTheWrittenWord() {
        val entry = ja("かぶしき")!!
        assertEquals("かぶしき", entry.surfaceForm)
        assertEquals("株式", entry.lemma)
        assertEquals("かぶしき", entry.reading)
        assertNull(entry.inflectionNote)
    }

    @Test fun everySenseIsOneDefinition() {
        val entry = ja("式")!!
        assertEquals(
            listOf("样式；方式（way; style; fashion）", "仪式；典礼（ceremony; rite; ritual）", "婚礼（wedding (ceremony)）"),
            entry.definitions
        )
        assertTrue(entry.definitions.any { "婚礼" in it })
        assertEquals("名词", entry.partOfSpeech)
    }

    @Test fun conjugatedFormsGoBackToTheDictionaryForm() {
        val eaten = ja("食べました")!!
        assertEquals("食べました", eaten.surfaceForm)
        assertEquals("食べる", eaten.lemma)
        assertEquals("たべる", eaten.reading)
        assertEquals("一段动词 · 他动词", eaten.partOfSpeech)
        assertEquals("食べました → 食べる（敬体、过去式）", eaten.inflectionNote)
        // The analyser's candidate finds the same entry and keeps the reasons.
        assertEquals("食べました → 食べる（敬体、过去式）", ja("食べました", listOf("食べる"))!!.inflectionNote)

        // 行った is 行く, tried before 行う (the 行っ rules lead their group, as on iOS).
        val went = ja("行った")!!
        assertEquals("行く", went.lemma)
        assertEquals("いく", went.reading)
        assertEquals("行った → 行く（过去式）", went.inflectionNote)

        // A caller's candidate the deinflection also makes keeps its part of
        // speech: う here is a verb ending, never the noun 卯.
        val was = ja("いました", listOf("いました", "う", "いる"))!!
        assertEquals("いる", was.lemma)
        assertNull(was.reading)
        assertEquals("いました → いる（敬体、过去式）", was.inflectionNote)
        assertEquals("いる", ja("いました", listOf("う"))!!.lemma)
        // A candidate the deinflection does not make is looked up as written.
        assertEquals("卯", ja("うさ", listOf("う"))!!.lemma)

        val studied = ja("勉強しました")!!
        assertEquals("勉強", studied.lemma)
        assertEquals("勉強しました → 勉強する（过去式）", studied.inflectionNote)
        assertNull(ja("勉強する")!!.inflectionNote)
    }

    @Test fun kanaWordsShowTheirKanaOnce() {
        // Usually written in kana (uk): 為る is looked up and shown as する.
        val suru = ja("する")!!
        assertEquals("する", suru.lemma)
        assertNull(suru.reading)
        assertEquals("する动词", suru.partOfSpeech)
        val doki = ja("ドキドキ")!!
        assertEquals("ドキドキ", doki.lemma)
        assertNull(doki.reading)
        assertEquals("副词", doki.partOfSpeech)
        assertEquals("ドキドキ", ja("どきどき")!!.lemma)
    }

    @Test fun japaneseMissesAreLeftToTheNextLayer() {
        assertNull(ja("ゴゴ"))
        assertNull(ja(""))
        assertNull(ja("一揆"))
        // A rule's candidate must have the part of speech the rule needs:
        // 株式 is a noun, so 株式した is not a form of it.
        assertNull(ja("株式した"))
    }

    @Test fun definitionsJoinChineseAndEnglish() {
        assertEquals("股份（share (in a company); stock）",
            BundledJapaneseDictionary.definition(JapaneseSense(listOf("n"), "股份", listOf("share (in a company)", "stock"))))
        assertEquals("to eat; to consume",
            BundledJapaneseDictionary.definition(JapaneseSense(listOf("v1"), "", listOf("to eat", "to consume"))))
        assertEquals("股份", BundledJapaneseDictionary.definition(JapaneseSense(emptyList(), "股份", emptyList())))
    }

    @Test fun sensesParseJMdictJsonAndIgnoreDamage() {
        assertEquals(
            listOf(JapaneseSense(listOf("n", "n-suf"), "样式；方式", listOf("way", "style"))),
            BundledJapaneseDictionary.senses("""[{"p":["n","n-suf"],"z":"样式；方式","e":["way","style"]}]""")
        )
        assertEquals(listOf(JapaneseSense(emptyList(), "", listOf("x"))), BundledJapaneseDictionary.senses("""[{"e":["x"]}]"""))
        assertTrue(BundledJapaneseDictionary.senses("not json").isEmpty())
    }

    @Test fun partOfSpeechLabelsFollowReadingScreen() {
        assertEquals("一段动词 · 他动词", JapanesePartOfSpeech.label(listOf("v1", "vt")))
        assertEquals("五段动词 · 自动词", JapanesePartOfSpeech.label(listOf("v5r", "vi")))
        assertEquals("名词 · する动词 · 他动词", JapanesePartOfSpeech.label(listOf("n", "vs", "vt", "adj-no")))
        assertEquals("な形容词 · 名词", JapanesePartOfSpeech.label(listOf("adj-na", "n", "n-adv")))
        assertEquals("", JapanesePartOfSpeech.label(listOf("unknown")))
    }

    @Test fun deinflectionProposesDictionaryForms() {
        val eaten = JapaneseDeinflection.candidates("食べました")
        assertEquals(Candidate("食べました", Kind.ANY, emptyList()), eaten.first())
        assertTrue(Candidate("食べる", Kind.VERB, listOf("敬体", "过去式")) in eaten)
        assertTrue(JapaneseDeinflection.candidates("書きたい").any { it.term == "書く" && it.kind == Kind.VERB })
        assertTrue(Candidate("高い", Kind.ADJECTIVE, listOf("过度")) in JapaneseDeinflection.candidates("高すぎる"))
        assertTrue(Candidate("勉強", Kind.SURU, listOf("过去式")) in JapaneseDeinflection.candidates("勉強しました"))
        assertTrue(JapaneseDeinflection.candidates("食べられなかった").any { it.term == "食べる" && it.kind == Kind.VERB })
        assertTrue(Candidate("静か", Kind.ANY, emptyList()) in JapaneseDeinflection.candidates("静かだ"))
        assertEquals(Candidate("行く", Kind.VERB, listOf("过去式")), JapaneseDeinflection.candidates("行った")[1])
        assertEquals(Candidate("いく", Kind.VERB, listOf("て形")), JapaneseDeinflection.candidates("いって")[1])
        // Shallower guesses come first.
        val terms = JapaneseDeinflection.candidates("食べました").map { it.term }
        assertTrue(terms.indexOf("食べます") < terms.indexOf("食べる"))
    }

    @Test fun ruleKindsCheckThePartOfSpeech() {
        assertTrue(Kind.VERB.accepts(listOf("v1", "vt")))
        assertTrue(Kind.VERB.accepts(listOf("vs-i")))
        assertFalse(Kind.VERB.accepts(listOf("n", "vs")))
        assertTrue(Kind.ADJECTIVE.accepts(listOf("adj-i")))
        assertFalse(Kind.ADJECTIVE.accepts(listOf("adj-na")))
        assertTrue(Kind.SURU.accepts(listOf("n", "vs")))
        assertFalse(Kind.SURU.accepts(listOf("n")))
        assertTrue(Kind.ANY.accepts(emptyList()))
    }

    // MARK: Installing the asset copy

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test fun theAssetIsCopiedOnceAndOlderVersionsAreRemoved() {
        val directory = Files.createTempDirectory("bundled-dictionary").toFile()
        try {
            val bytes = ByteArray(200_000) { (it % 251).toByte() }
            val file = BundledDictionaryFile("test.sqlite", "test-dict", sha256(bytes), bytes.size.toLong())
            File(directory, "test-dict-00000000.sqlite").writeText("old")
            File(directory, "test-dict-interrupted.tmp").writeText("partial")
            File(directory, "other-dict-11111111.sqlite").writeText("another dictionary")

            val installed = BundledDictionaryInstaller.install(file, directory) { ByteArrayInputStream(bytes) }
            assertEquals("test-dict-${file.sha256.take(8)}.sqlite", installed.name)
            assertTrue(bytes.contentEquals(installed.readBytes()))
            assertEquals(listOf("other-dict-11111111.sqlite", installed.name), directory.list()!!.sorted())

            // Already installed: the asset is not read again.
            val again = BundledDictionaryInstaller.install(file, directory) { fail("copied twice"); error("unreachable") }
            assertEquals(installed, again)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun aShortOrAlteredCopyIsNeverInstalled() {
        val directory = Files.createTempDirectory("bundled-dictionary").toFile()
        try {
            val bytes = ByteArray(10_000) { it.toByte() }
            val short = BundledDictionaryFile("test.sqlite", "test-dict", sha256(bytes), bytes.size + 1L)
            try {
                BundledDictionaryInstaller.install(short, directory) { ByteArrayInputStream(bytes) }
                fail("a short copy was installed")
            } catch (_: IllegalStateException) { }
            val altered = BundledDictionaryFile("test.sqlite", "test-dict", sha256(bytes.reversedArray()), bytes.size.toLong())
            try {
                BundledDictionaryInstaller.install(altered, directory) { ByteArrayInputStream(bytes) }
                fail("an altered copy was installed")
            } catch (_: IllegalStateException) { }
            assertTrue(directory.list()!!.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun theShippedFilesKeepTheirNames() {
        assertEquals("en-zh-ecdict-ed6d3707.sqlite", BundledDictionaryFile.ENGLISH.fileName)
        assertEquals("ja-zh-jmdict-ee4c992a.sqlite", BundledDictionaryFile.JAPANESE.fileName)
        // The shipped data matches the size and checksum the app checks.
        for (file in listOf(BundledDictionaryFile.ENGLISH, BundledDictionaryFile.JAPANESE)) {
            val shipped = File("../shared/dictionaries/" + file.assetName)
            assertEquals(file.assetName, file.bytes, shipped.length())
            assertEquals(file.assetName, file.sha256, sha256(shipped.readBytes()))
        }
    }
}
