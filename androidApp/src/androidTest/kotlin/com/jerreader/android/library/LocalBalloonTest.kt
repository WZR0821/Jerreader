package com.jerreader.android.library

import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.comic.ComicPageTranslationPolicy
import com.jerreader.android.comic.ComicUnitRect
import com.jerreader.android.comic.MangaPageTextReader
import com.jerreader.android.comic.MangaReadOutcome
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assume
import org.junit.Test

/** Independent cold reads, no translation request. Log only counts and matches. */
class LocalBalloonTest {
    @Test fun localBalloonCandidates() = runBlocking<Unit> {
        val folder = InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir")
        Assume.assumeTrue(folder == "/data/local/tmp/jerreader-photos")
        val runner = InstrumentationRegistry.getInstrumentation()
        fun open(name: String) = ParcelFileDescriptor.AutoCloseInputStream(
            runner.uiAutomation.executeShellCommand("cat $folder/$name")
        )
        val data = open("targets.json").bufferedReader().use { it.readText() }
        Assume.assumeTrue(data.trim().startsWith("["))
        val pages = JSONArray(data)
        check(pages.length() == 2)
        val log = File(runner.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
            .resolve("balloons.txt")
        log.writeText("")
        var passed = 0
        for (page in 0 until pages.length()) {
            val targets = pages.getJSONArray(page)
            check(targets.length() == if (page == 0) 2 else 1)
            val image = open("${page + 1}.jpg").use { checkNotNull(BitmapFactory.decodeStream(it)) }
            val automatic = MangaPageTextReader("ja")
            val manual = MangaPageTextReader("ja")
            try {
                automatic.prepare(page, image)
                manual.prepare(page, image)
                val scan = checkNotNull(automatic.scanForPageTranslation(page))
                val items = ComicPageTranslationPolicy.items(scan, true, { false }, { _, _ -> null })
                for (i in 0 until targets.length()) {
                    val target = targets.getJSONArray(i)
                    val x = target.getDouble(0)
                    val y = target.getDouble(1)
                    val expected = target.getString(2)
                    val token = target.getString(3)
                    val neighbour = target.getString(4)
                    val boxes = scan.blocks.filter { it.bounds.contains(x, y) }
                    val raw = boxes.joinToString("") { it.block?.text.orEmpty() }
                    val kept = items.filter { it.bounds.contains(x, y) }.joinToString("") { it.text }
                    val tap = (manual.read(page, x, y) as? MangaReadOutcome.Found)?.block?.text.orEmpty()
                    val mixed = tap.contains(neighbour) || kept.contains(neighbour)
                    log.appendText("BALLOON page=${page + 1} at=${i + 1} boxes=${boxes.size} " +
                        "tap=${tap.contains(token)} raw=${raw.contains(token)} kept=${kept.contains(token)} " +
                        "mixed=$mixed exact=${kept == expected} size=${kept.length}\n")
                    if (!mixed && tap.contains(token) && kept.contains(token)) passed++
                }
            } finally {
                automatic.close()
                manual.close()
                image.recycle()
            }
        }
        check(passed == 3) { "Only $passed/3 expected isolated balloon candidates. See balloons.txt." }
    }

    @Test fun localEnglishBalloon() = runBlocking<Unit> {
        val runner = InstrumentationRegistry.getInstrumentation()
        val folder = InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir")
        Assume.assumeTrue(folder == "/data/local/tmp/jerreader-photos")
        fun open(name: String) = ParcelFileDescriptor.AutoCloseInputStream(
            runner.uiAutomation.executeShellCommand("cat $folder/$name")
        )
        val target = open("english.json").bufferedReader().use { it.readText() }
        Assume.assumeTrue(target.trim().startsWith("["))
        val row = JSONArray(target)
        val image = open("english.jpg").use { checkNotNull(BitmapFactory.decodeStream(it)) }
        val rect = ComicUnitRect(row.getDouble(2), row.getDouble(3), row.getDouble(4), row.getDouble(5))
        val tap = MangaPageTextReader("en")
        val box = MangaPageTextReader("en")
        try {
            tap.prepare(0, image)
            box.prepare(0, image)
            val fromPoint = tap.read(0, row.getDouble(0), row.getDouble(1))
            val fromBox = box.read(0, rect, original = image)
            fun words(text: String) = text.uppercase().filter { it.isLetterOrDigit() }
            val expected = words(row.getString(6))
            check(expected.isNotEmpty())
            val results = listOf(fromPoint, fromBox).map {
                words((it as? MangaReadOutcome.Found)?.block?.text.orEmpty()) == expected
            }
            check(results.all { it }) { "English bubble, exact letters: tap=${results[0]} box=${results[1]}" }
        } finally {
            tap.close()
            box.close()
            image.recycle()
        }
    }
}
