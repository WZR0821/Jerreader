package com.jerreader.android.lexical

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jerreader.shared.domain.LanguageCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * 2.2.3: the bundled ECDICT and JMdict through real SQLite, copied out of the
 * APK. iOS runs the same cases; the lookup rules themselves are also covered
 * on the JVM by `BundledDictionaryLookupTest`.
 */
class BundledDictionaryStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = BundledDictionaryStore.get(context)

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    @Test fun quizInflectionsUseInstalledDictionaries() = runBlocking<Unit> {
        assertEquals("任せる", store.lookupJapanese("任せて", null)?.lemma)
        assertEquals("握る", store.lookupJapanese("握れ", null)?.lemma)
        assertNull(store.lookupJapanese("しやがって", null))
        assertNull(store.lookupJapanese("握れそうにない", null))
        val phrasal = store.lookupEnglish("turned down", null)
        assertTrue(phrasal == null || phrasal.lemma == "turn down")
    }

    @Test fun englishCommonWordsAndTheirForms() = runBlocking {
        val run = store.lookupEnglish("run", null)
        assertNotNull("run", run)
        run!!
        assertEquals("run", run.lemma)
        assertTrue(run.definitions.first(), run.definitions.first().startsWith("n."))
        assertEquals("rʌn", run.reading)
        assertEquals("n. / vi. / vt. / a.", run.partOfSpeech)
        assertNull(run.inflectionNote)
        assertEquals("内置词典：ECDICT · MIT", run.usageNote)
        assertEquals("ecdict-bundled-ed6d3707", run.providerIdentifier)

        val ran = store.lookupEnglish("ran", null)
        assertNotNull("ran", ran)
        assertEquals("run", ran!!.lemma)
        assertTrue(ran.inflectionNote.orEmpty(), ran.inflectionNote.orEmpty().contains("过去式"))

        assertEquals("run", store.lookupEnglish("Running", null)?.lemma)
        val children = store.lookupEnglish("children", null)
        assertEquals("child", children?.lemma)
        assertEquals("children 是 child 的复数", children?.inflectionNote)
        assertNull(store.lookupEnglish("qwzx", null))
    }

    @Test fun japaneseCommonWordsReadingsAndConjugations() = runBlocking {
        val kabushiki = store.lookupJapanese("株式", null)
        assertNotNull("株式", kabushiki)
        kabushiki!!
        assertEquals("株式", kabushiki.lemma)
        assertEquals("かぶしき", kabushiki.reading)
        assertTrue(kabushiki.definitions.toString(), kabushiki.definitions.any { "股份" in it })
        assertTrue(kabushiki.definitions.toString(), kabushiki.definitions.any { "share (in a company)" in it })
        assertEquals("股份（share (in a company); stock）", kabushiki.definitions.first())
        assertEquals("内置词典：JMdict · CC BY-SA 4.0", kabushiki.usageNote)
        assertEquals("jmdict-bundled-ee4c992a", kabushiki.providerIdentifier)

        val eaten = store.lookupJapanese("食べました", null)
        assertEquals("食べる", eaten?.lemma)
        assertEquals("食べました → 食べる（敬体、过去式）", eaten?.inflectionNote)

        // 行った is 行く, not 行う; いました with the candidate う is いる, not the noun 卯.
        assertEquals("行く", store.lookupJapanese("行った", null)?.lemma)
        val was = store.lookupJapanese("いました", null, listOf("いました", "う", "いる"))
        assertEquals("いる", was?.lemma)
        assertEquals("いました → いる（敬体、过去式）", was?.inflectionNote)

        val shiki = store.lookupJapanese("式", null)
        assertTrue(shiki?.definitions.toString(), shiki?.definitions.orEmpty().any { "婚礼" in it })

        val reading = store.lookupJapanese("かぶしき", null)
        assertEquals("株式", reading?.lemma)
        assertNull(reading?.inflectionNote)
    }

    @Test fun theAssetsAreInstalledOnceUnderTheirChecksumNames() = runBlocking {
        store.lookupEnglish("run", null)
        store.lookupJapanese("式", null)
        for (file in listOf(BundledDictionaryFile.ENGLISH, BundledDictionaryFile.JAPANESE)) {
            val installed = store.installedFile(file)
            assertNotNull(file.fileName, installed)
            assertEquals(file.bytes, installed!!.length())
            assertEquals(file.sha256, installed.inputStream().use { sha256(it) })
            // The data in the APK is the data the app expects.
            assertEquals(file.sha256, context.assets.open(file.assetName).use { sha256(it) })
        }
        val names = File(context.filesDir, "dictionaries").list().orEmpty().filter { it.endsWith(".sqlite") }.sorted()
        assertEquals(listOf("en-zh-ecdict-ed6d3707.sqlite", "ja-zh-jmdict-ee4c992a.sqlite"), names)
    }

    @Test fun theOfflineStoreAsksTheBundledDictionariesFirst() = runBlocking {
        val offline = OfflineDictionaryPackageStore(context)
        val english = offline.lookup("ran", null, LanguageCode.ENGLISH)
        assertEquals("ecdict-bundled-ed6d3707", english.providerIdentifier)
        assertEquals("run", english.lemma)

        val sentence = "昨日、家でご飯を食べました。"
        val japanese = offline.lookup("食べました", sentence, LanguageCode.JAPANESE)
        assertEquals("jmdict-bundled-ee4c992a", japanese.providerIdentifier)
        assertEquals("食べる", japanese.lemma)
        assertEquals(sentence, japanese.sentenceContext)

        // 一揆 is not among JMdict's common words: the Wiktionary lexicon answers.
        val ikki = offline.lookup("一揆", null, LanguageCode.JAPANESE)
        assertTrue(ikki.providerIdentifier, ikki.providerIdentifier.startsWith("ja-zh-bundled-"))

        // Without the bundled layer the earlier order is unchanged.
        val earlier = OfflineDictionaryPackageStore(context, bundled = null)
        assertNotEquals("ecdict-bundled-ed6d3707", earlier.lookup("book", null, LanguageCode.ENGLISH).providerIdentifier)
    }
}
