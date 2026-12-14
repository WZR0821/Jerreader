package com.jerreader.android.usage

import com.jerreader.android.translation.TranslationHttpResponse
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.9.0 DeepSeek 余额: only DeepSeek with a key is asked, not twice within 30 seconds, and a failure says why. */
class DeepSeekBalanceServiceTest {
    private var now = 1_000_000L
    private val requests = mutableListOf<Pair<String, Map<String, String>>>()
    private var reply: () -> TranslationHttpResponse = { TranslationHttpResponse(200, GOOD) }
    private val service = DeepSeekBalanceService(
        http = { url, headers ->
            requests += url to headers
            reply()
        },
        clock = { now }
    )

    private fun refresh(baseURL: String = "https://api.deepseek.com/v1", key: String = "sk-test") =
        runBlocking { service.refresh("deepSeek", baseURL, key) }

    @Test fun theBalanceIsReadFromTheAnswerAndAsksWithTheKey() {
        val result = refresh()
        assertEquals("¥110.00", (result as DeepSeekBalanceResult.Loaded).balance.display)
        val (url, headers) = requests.single()
        assertEquals("https://api.deepseek.com/user/balance", url)
        assertEquals("Bearer sk-test", headers["Authorization"])
        assertEquals("application/json", headers["Accept"])
        assertEquals(result, service.results.value["deepSeek"])
    }

    @Test fun noKeyAndNotDeepSeekAreNotAsked() {
        assertNull(refresh(key = ""))
        assertNull(refresh(key = "   "))
        assertNull(refresh(baseURL = "https://api.openai.com/v1"))
        assertTrue(requests.isEmpty())
        assertTrue(!service.isAvailable("https://example.com/v1", "sk-test"))
        assertTrue(service.isAvailable("https://api.deepseek.com", "sk-test"))
    }

    @Test fun theSameAskWithinThirtySecondsIsAnsweredFromWhatIsKnown() {
        val first = refresh()
        now += 29_999
        assertEquals(first, refresh())
        assertEquals(1, requests.size)
        now += 1
        refresh()
        assertEquals(2, requests.size)
        // Another key is another ask, even at once.
        refresh(key = "sk-other")
        assertEquals(3, requests.size)
    }

    @Test fun aFailureSaysWhyAndIsNotAskedAgainAtOnce() {
        reply = { TranslationHttpResponse(401, """{"error":{"message":"Authentication Fails","type":"authentication_error"}}""") }
        assertEquals(DeepSeekBalanceResult.Failed("密钥无效（HTTP 401）"), refresh())
        reply = { TranslationHttpResponse(500, """{"error":{"message":"boom"}}""") }
        now += 31_000
        assertEquals(DeepSeekBalanceResult.Failed("boom（HTTP 500）"), refresh())
        now += 31_000
        reply = { TranslationHttpResponse(502, "") }
        assertEquals(DeepSeekBalanceResult.Failed("HTTP 502"), refresh())
        now += 31_000
        reply = { throw IOException("down") }
        assertEquals(DeepSeekBalanceResult.Failed("没有连上 DeepSeek，请检查网络"), refresh())
        now += 31_000
        reply = { TranslationHttpResponse(200, "<html>") }
        assertEquals(DeepSeekBalanceResult.Failed("DeepSeek 返回的内容读不懂"), refresh())
        val count = requests.size
        refresh()
        assertEquals(count, requests.size)
    }

    @Test fun anAccountThatIsOutOfMoneyShowsTheNote() {
        reply = {
            TranslationHttpResponse(
                200,
                """{"is_available":false,"balance_infos":[{"currency":"CNY","total_balance":"0.00","granted_balance":"0.00","topped_up_balance":"0.00"}]}"""
            )
        }
        val balance = (refresh() as DeepSeekBalanceResult.Loaded).balance
        assertEquals("¥0.00", balance.display)
        assertEquals("余额不足", balance.note)
    }

    private companion object {
        const val GOOD = """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00","granted_balance":"10.00","topped_up_balance":"100.00"}]}"""
    }
}
