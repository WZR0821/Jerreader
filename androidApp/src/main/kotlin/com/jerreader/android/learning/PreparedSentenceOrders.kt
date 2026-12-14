package com.jerreader.android.learning

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.jerreader.android.translation.StructuredAIService
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.learning.ReaderPracticeRules
import com.jerreader.shared.translation.AIFeature
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray

internal class PreparedSentenceOrders(private val context: Context, private val settings: LearningAISettingsStore) {
    private val busy = AtomicBoolean(false)
    private val recent = linkedMapOf<String, List<String>>()
    private fun enabled() = settings.current().run {
        autoQuiz && sentencesConsent && savesHistory && proactivity != LearningProactivity.Quiet && !queuePaused
    }

    fun lookup(key: String, translation: String): List<String> = if (!enabled()) emptyList() else
        synchronized(recent) { recent[key + "|" + translation].orEmpty() }

    suspend fun prepare(input: ReadSentenceInput, key: String, service: StructuredAIService) {
        if (!enabled() || input.sourceText.length !in 6..500 || input.translatedText.length > 1000 ||
            input.providerIdentifier in listOf("demo", "local-dictionary") ||
            lookup(key, input.translatedText).isNotEmpty() || !busy.compareAndSet(false,true)) return
        try {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
            val network = manager.activeNetwork ?: return
            if (manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) return
            if (settings.current().wifiOnly && manager.isActiveNetworkMetered || !enabled()) return
            val text = service.runText(AIFeature.QUIZ,
                "按原顺序把原句切成 3 到 8 个意义片段，只返回 JSON 字符串数组。保留空格，标点不单列，不改字。多解时返回空数组。",
                input.sourceText + "\n译文 " + input.translatedText, 450, AITrigger.Automatic, StructuredModelChoice.Learning) ?: return
            val array = runCatching { JSONArray(text) }.getOrNull() ?: return
            val parts = List(array.length()) { array.optString(it) }
            if (!enabled() || !ReaderPracticeRules.validOrder(input.sourceText, parts)) return
            synchronized(recent) {
                recent[key + "|" + input.translatedText] = parts.drop(1) + parts.first()
                if (recent.size > 48) recent.remove(recent.keys.first())
            }
        } finally { busy.set(false) }
    }
}
