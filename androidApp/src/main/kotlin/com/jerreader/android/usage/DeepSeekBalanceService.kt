package com.jerreader.android.usage

import com.jerreader.android.translation.TranslationHttpResponse
import com.jerreader.shared.translation.DeepSeekBalance
import com.jerreader.shared.translation.DeepSeekBalanceParser
import com.jerreader.shared.translation.DeepSeekBalanceRules
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One GET, as the balance asks it; tests pass a fake so no request leaves the device. */
fun interface BalanceHttp {
    suspend fun get(url: String, headers: Map<String, String>): TranslationHttpResponse
}

class UrlConnectionBalanceHttp : BalanceHttp {
    override suspend fun get(url: String, headers: Map<String, String>): TranslationHttpResponse =
        withContext(Dispatchers.IO) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                headers.forEach(connection::setRequestProperty)
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                TranslationHttpResponse(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                connection.disconnect()
            }
        }
}

/** What the last balance request of a provider found. */
sealed class DeepSeekBalanceResult {
    data class Loaded(val balance: DeepSeekBalance) : DeepSeekBalanceResult()

    /** [reason] reads after 余额查询失败, such as API Key 被拒绝（HTTP 401）. */
    data class Failed(val reason: String) : DeepSeekBalanceResult()
}

/**
 * DeepSeek's balance (2.9.0), asked only of api.deepseek.com and only when a
 * key is filled in. The same provider and key are not asked again within 30
 * seconds, whether the last answer was good or not; the balance is not a
 * request to a model and is never counted as usage.
 */
class DeepSeekBalanceService(
    private val http: BalanceHttp = UrlConnectionBalanceHttp(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val askedAt = HashMap<String, Long>()
    private val mutableResults = MutableStateFlow<Map<String, DeepSeekBalanceResult>>(emptyMap())

    /** The last result of each provider entry, by id. */
    val results: StateFlow<Map<String, DeepSeekBalanceResult>> = mutableResults.asStateFlow()

    /** Whether a provider is one the balance can be asked of. */
    fun isAvailable(baseURL: String, apiKey: String): Boolean =
        apiKey.isNotBlank() && DeepSeekBalanceRules.url(baseURL) != null

    /**
     * Asks for the balance of [providerId] unless it was asked for within the
     * last 30 seconds, and returns what is known. Null when no request can be
     * made: not DeepSeek, or no key.
     */
    suspend fun refresh(providerId: String, baseURL: String, apiKey: String): DeepSeekBalanceResult? {
        val url = DeepSeekBalanceRules.url(baseURL)
        val key = apiKey.trim()
        if (url == null || key.isEmpty()) return null
        return mutex.withLock {
            val token = providerId + "\u001F" + url + "\u001F" + key.hashCode()
            val now = clock()
            val last = askedAt[token]
            val known = mutableResults.value[providerId]
            if (last != null && known != null && now - last in 0 until MINIMUM_INTERVAL_MILLIS) return@withLock known
            askedAt[token] = now
            val result = ask(url, key)
            mutableResults.value = mutableResults.value + (providerId to result)
            result
        }
    }

    private suspend fun ask(url: String, key: String): DeepSeekBalanceResult {
        val response = try {
            http.get(url, mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return DeepSeekBalanceResult.Failed("网络连接失败")
        }
        if (response.statusCode !in 200..299) return DeepSeekBalanceResult.Failed(failureReason(response))
        val balance = DeepSeekBalanceParser.parse(response.body)
            ?: return DeepSeekBalanceResult.Failed("返回里没有余额信息")
        return DeepSeekBalanceResult.Loaded(balance)
    }

    /** The same words as iOS `AIBalanceError`. */
    private fun failureReason(response: TranslationHttpResponse): String = when (response.statusCode) {
        401, 403 -> "API Key 被拒绝（HTTP ${response.statusCode}）"
        else -> "服务返回 HTTP ${response.statusCode}"
    }

    companion object {
        const val MINIMUM_INTERVAL_MILLIS = 30_000L
    }
}
