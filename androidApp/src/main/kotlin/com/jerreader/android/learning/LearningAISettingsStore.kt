package com.jerreader.android.learning

import android.content.Context
import com.jerreader.android.translation.LearningAISettingsSource
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.LearningAISettings.Companion.Keys
import com.jerreader.shared.ai.LearningProactivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 学习与 AI 和复习提醒的设置存储 (2.10.0 R3 地基), under the key names of `notes/R3-schema.md` section 11 (the
 * same on iOS), in a preferences file of its own so the translation settings stay as they are. The page that
 * edits it is batch 2. The keys also travel flat in the 设置 scope of a backup ([putInto], [fromBackup]); a key a
 * backup lacks keeps the current value.
 */
class LearningAISettingsStore(
    context: Context,
    preferencesName: String = PREFERENCES_NAME
) : LearningAISettingsSource {
    private val storage = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(load())
    @Volatile var permissionRevision = storage.getLong("learning.permissionRevision", 0)
        private set
    private val network = context.getSystemService(android.net.ConnectivityManager::class.java)

    @Synchronized
    fun sensePermission(): Long? = permissionRevision.takeIf { allowsAutomatic(quiz = false) }

    fun allowsAutomatic(quiz: Boolean): Boolean = current().let { s ->
        com.jerreader.shared.learning.LearningSessionRules.allowsAutomatic(s.sentencesConsent, s.savesHistory,
            s.queuePaused, s.proactivity == LearningProactivity.Quiet, s.autoQuiz, quiz) && (!s.wifiOnly || runCatching {
                network?.activeNetwork != null && network?.isActiveNetworkMetered == false
            }.getOrDefault(false))
    }
    val settings: StateFlow<LearningAISettings> = mutable.asStateFlow()

    override fun current(): LearningAISettings = mutable.value

    @Synchronized
    fun update(change: (LearningAISettings) -> LearningAISettings) {
        val next = clamped(change(mutable.value)).let { if (it.sentencesConsent) it else it.copy(autoQuiz = false) }
        val old = mutable.value
        if (old.sentencesConsent != next.sentencesConsent || old.savesHistory != next.savesHistory ||
            old.proactivity != next.proactivity || old.wifiOnly != next.wifiOnly || old.autoQuiz != next.autoQuiz || old.queuePaused != next.queuePaused) permissionRevision++
        save(next)
        mutable.value = next
    }

    /** The keys of the 设置 backup scope, to put into the settings JSON. */
    fun backupInto(target: JSONObject): JSONObject = putInto(target, mutable.value)

    fun restoreFromBackup(payload: JSONObject) {
        if (LEARNING_KEYS.none(payload::has)) return
        update { current -> fromBackup(payload, current) }
    }

    private fun load(): LearningAISettings {
        val defaults = LearningAISettings()
        return clamped(
            LearningAISettings(
                autoQuiz = storage.getBoolean("learning.autoQuiz", false),
                savesHistory = storage.getBoolean("learning.savesHistory", true),
                proactivity = LearningProactivity.fromId(storage.getString(Keys.PROACTIVITY, null)),
                dailyTokenCap = storage.getLong(Keys.DAILY_TOKEN_CAP, defaults.dailyTokenCap),
                wifiOnly = storage.getBoolean(Keys.WIFI_ONLY, defaults.wifiOnly),
                queuePaused = storage.getBoolean(Keys.QUEUE_PAUSED, defaults.queuePaused),
                modelProviderId = storage.getString(Keys.MODEL_PROVIDER_ID, "").orEmpty(),
                model = storage.getString(Keys.MODEL, "").orEmpty(),
                sentencesConsent = storage.getBoolean(Keys.SENTENCES_CONSENT, defaults.sentencesConsent),
                reminderEnabled = storage.getBoolean(Keys.REMINDER_ENABLED, defaults.reminderEnabled),
                reminderHour = storage.getInt(Keys.REMINDER_HOUR, defaults.reminderHour),
                reminderMinute = storage.getInt(Keys.REMINDER_MINUTE, defaults.reminderMinute)
            )
        )
    }

    private fun save(value: LearningAISettings) {
        storage.edit()
            .putLong("learning.permissionRevision", permissionRevision)
            .putBoolean("learning.autoQuiz", value.autoQuiz && value.sentencesConsent)
            .putBoolean("learning.savesHistory", value.savesHistory)
            .putString(Keys.PROACTIVITY, value.proactivity.id)
            .putLong(Keys.DAILY_TOKEN_CAP, value.dailyTokenCap)
            .putBoolean(Keys.WIFI_ONLY, value.wifiOnly)
            .putBoolean(Keys.QUEUE_PAUSED, value.queuePaused)
            .putString(Keys.MODEL_PROVIDER_ID, value.modelProviderId)
            .putString(Keys.MODEL, value.model)
            .putBoolean(Keys.SENTENCES_CONSENT, value.sentencesConsent)
            .putBoolean(Keys.REMINDER_ENABLED, value.reminderEnabled)
            .putInt(Keys.REMINDER_HOUR, value.reminderHour)
            .putInt(Keys.REMINDER_MINUTE, value.reminderMinute)
            .apply()
    }

    companion object {
        const val PREFERENCES_NAME = "jerreader_learning_ai"

        private val LEARNING_KEYS = listOf(
            Keys.PROACTIVITY, Keys.DAILY_TOKEN_CAP, Keys.WIFI_ONLY, Keys.QUEUE_PAUSED, Keys.MODEL_PROVIDER_ID,
            Keys.MODEL, Keys.SENTENCES_CONSENT, Keys.REMINDER_ENABLED, Keys.REMINDER_HOUR, Keys.REMINDER_MINUTE
        )

        /** A negative cap is no limit; the reminder time is a time of day. */
        fun clamped(value: LearningAISettings): LearningAISettings = value.copy(
            autoQuiz = value.autoQuiz && value.sentencesConsent && value.savesHistory,
            dailyTokenCap = value.dailyTokenCap.coerceAtLeast(0L),
            reminderHour = value.reminderHour.coerceIn(0, 23),
            reminderMinute = value.reminderMinute.coerceIn(0, 59)
        )

        /** Writes every key of section 11 into [target] (the settings JSON of a backup). */
        fun putInto(target: JSONObject, value: LearningAISettings): JSONObject = target
            .put(Keys.PROACTIVITY, value.proactivity.id)
            .put(Keys.DAILY_TOKEN_CAP, value.dailyTokenCap)
            .put(Keys.WIFI_ONLY, value.wifiOnly)
            .put(Keys.QUEUE_PAUSED, value.queuePaused)
            .put(Keys.MODEL_PROVIDER_ID, value.modelProviderId)
            .put(Keys.MODEL, value.model)
            .put(Keys.REMINDER_ENABLED, value.reminderEnabled)
            .put(Keys.REMINDER_HOUR, value.reminderHour)
            .put(Keys.REMINDER_MINUTE, value.reminderMinute)

        /** [base] with every key [json] has; the keys it lacks (an older backup) stay as they are in [base]. */
        fun fromBackup(json: JSONObject, base: LearningAISettings = LearningAISettings()): LearningAISettings = if (LEARNING_KEYS.none(json::has)) base else clamped(
            base.copy(
                proactivity = if (json.has(Keys.PROACTIVITY)) LearningProactivity.fromId(json.optString(Keys.PROACTIVITY)) else base.proactivity,
                dailyTokenCap = if (json.has(Keys.DAILY_TOKEN_CAP)) json.optLong(Keys.DAILY_TOKEN_CAP, base.dailyTokenCap) else base.dailyTokenCap,
                wifiOnly = json.optBoolean(Keys.WIFI_ONLY, base.wifiOnly),
                queuePaused = json.optBoolean(Keys.QUEUE_PAUSED, base.queuePaused),
                modelProviderId = if (json.has(Keys.MODEL_PROVIDER_ID)) json.optString(Keys.MODEL_PROVIDER_ID) else base.modelProviderId,
                model = if (json.has(Keys.MODEL)) json.optString(Keys.MODEL) else base.model,
                sentencesConsent = false,
                autoQuiz = false,
                reminderEnabled = json.optBoolean(Keys.REMINDER_ENABLED, base.reminderEnabled),
                reminderHour = json.optInt(Keys.REMINDER_HOUR, base.reminderHour),
                reminderMinute = json.optInt(Keys.REMINDER_MINUTE, base.reminderMinute)
            )
        )
    }
}
