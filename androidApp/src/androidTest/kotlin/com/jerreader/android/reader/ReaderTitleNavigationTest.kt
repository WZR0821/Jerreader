package com.jerreader.android.reader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.JerreaderApplication
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.test.AccessibilityDriver
import com.jerreader.android.test.createSyntheticEpub
import com.jerreader.shared.library.ReaderLayoutMode
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * 2.9.0 SPEC 1: the top bar's title (the book over its chapter, with a small ⌄)
 * is the button that opens 目录与阅读导航; the 目录 button on its right is
 * gone. It is found as TalkBack finds it, by 「目录与阅读导航」 with the book
 * and chapter as its value, and opens the same panel the old button opened.
 */
@OptIn(ExperimentalReadiumApi::class)
class ReaderTitleNavigationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun theTitleOpensTheReadingNavigationAndIsTheOnlyWayToIt() = checkNavigation(nested = false)

    @Test
    fun chapterActionsCollapseAndRestoreTheirOwnBranch() = checkNavigation(nested = true)

    private fun checkNavigation(nested: Boolean) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context.applicationContext as JerreaderApplication).graph
        val originalInterface = graph.appSettings.preferences.value
        val source = File(context.cacheDir, "jerreader-title-nav-${UUID.randomUUID()}.epub")
        createSyntheticEpub(source, nestedContents = nested)
        source.setLastModified(1_700_600_000_000)
        val sourceSnapshot = PublicationIntegrity.capture(source)
        val book = graph.importService.importPublication(Uri.fromFile(source)).book
        val storedSnapshot = PublicationIntegrity.capture(graph.publicationStore.resolvePublication(book.publicationFileName))
        val driver = AccessibilityDriver(instrumentation, "android-title-navigation")

        try {
            graph.appSettings.updateLayoutMode(ReaderLayoutMode.STANDARD)
            val intent = Intent(context, ReaderActivity::class.java)
                .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                waitForNavigator(scenario)
                with(driver) {
                    // 1. One control carries the name 目录与阅读导航, and it is the title:
                    // it says the book it is in, and it is a button.
                    val title = waitForNode("the title button") { it.says(NAVIGATION_LABEL) }
                    assertEquals(
                        "the 目录 button on the right is gone: only the title answers to 目录与阅读导航",
                        1,
                        countNodes { it.says(NAVIGATION_LABEL) }
                    )
                    assertTrue("the title is a button", title.isClickable || title.parent?.isClickable == true)
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        assertTrue(
                            "the title's value names the book: ${title.stateDescription}",
                            title.stateDescription?.toString()?.contains(book.title) == true
                        )
                    }
                    capture("android-title-button")

                    // 2. Tapping it opens the reading navigation, as the 目录 button did.
                    click(NAVIGATION_LABEL)
                    waitForNode("the navigation's 完成") { it.says("完成") }
                    waitForNode("the navigation's 目录") { it.says("目录") }
                    capture("android-title-navigation-open")
                    capture("reader-nav__default__android")

                    if (nested) {
                        waitForNode("nested chapter") { it.says("第二章") }
                        click("收起第一章")
                        waitForGone("nested chapter") { it.says("第二章") }
                        check(findNode { it.says("同名") } != null)
                        click("展开第一章")
                        waitForNode("nested chapter reappeared") { it.says("第二章") }
                        click("收起同名")
                        waitForGone("leaf") { it.says("第二章") }
                        click("展开同名")
                        waitForNode("leaf restored") { it.says("第二章") }
                        capture("android-toc-nested")
                    }

                    // 3. Back closes it and the title is there to open it again.
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    waitForGone("the navigation") { it.says("完成") }
                    click(NAVIGATION_LABEL)
                    waitForNode("the navigation, opened again") { it.says("完成") }
                    if (nested) {
                        click("第二章")
                        waitForGone("chapter jump") { it.says("完成") }
                    }
                    Unit
                }
            }
            assertTrue(PublicationIntegrity.isUnchanged(sourceSnapshot))
            assertTrue(PublicationIntegrity.isUnchanged(storedSnapshot))
        } finally {
            graph.appSettings.updateLayoutMode(originalInterface.layoutMode)
            graph.bookService.delete(book.id)
            source.delete()
        }
    }

    private fun waitForNavigator(scenario: ActivityScenario<ReaderActivity>) {
        repeat(100) {
            var ready = false
            scenario.onActivity { activity ->
                ready = activity.supportFragmentManager.fragments.any { it is EpubNavigatorFragment && it.view != null }
            }
            if (ready) return
            SystemClock.sleep(100)
        }
        error("ReaderActivity did not attach Readium's EPUB navigator")
    }

    private companion object {
        const val NAVIGATION_LABEL = "目录与阅读导航"
    }
}
