package com.jerreader.shared.ai

/**
 * 学习与 AI 的设置 (2.10.0 R3 地基: logic and storage; the 学习与 AI page is batch 2). Key names and defaults are
 * `notes/R3-schema.md` section 11; the same keys on both ends, kept in preferences (not the database) and carried
 * in the 设置 scope of a backup. Every field is optional on reading, so an older or newer backup restores.
 */
enum class LearningProactivity(val id: String) {
    /** 安静: only when the reader taps 整理. */
    Quiet("quiet"),

    /** 适中 (default): the first time the learning page opens each day, the day before is organised, to confirm. */
    Normal("normal"),

    /** 积极: organised and added without asking. */
    Active("active");

    companion object {
        fun fromId(id: String?): LearningProactivity = entries.firstOrNull { it.id == id } ?: Normal
    }
}

data class LearningAISettings(
    /** `learning.proactivity` */
    val proactivity: LearningProactivity = LearningProactivity.Normal,
    /** `learning.dailyTokenCap`: input plus output tokens a day for automatic tasks; 0 is no limit. */
    val dailyTokenCap: Long = DEFAULT_DAILY_TOKEN_CAP,
    /** `learning.wifiOnly` */
    val wifiOnly: Boolean = true,
    /** `learning.queuePaused` */
    val queuePaused: Boolean = false,
    /** `learning.modelProviderId`: a provider entry's id; empty follows the translation's model. */
    val modelProviderId: String = "",
    /** `learning.model`: one of that entry's models; empty is the entry's default model. */
    val model: String = "",
    /** `learning.sentencesConsent`: the reader agreed to read sentences going to the model. */
    val sentencesConsent: Boolean = false,
    /** `review.reminder.enabled` */
    val reminderEnabled: Boolean = false,
    /** `review.reminder.hour`, 0-23 */
    val reminderHour: Int = 20,
    /** `review.reminder.minute`, 0-59 */
    val reminderMinute: Int = 0,
    val savesHistory: Boolean = true,
    val autoQuiz: Boolean = false
) {
    val hasOwnModel: Boolean get() = modelProviderId.isNotBlank()

    /** The limit for [AIDailyLimitPolicy]: null when there is none. */
    val dailyLimitOrNull: Long? get() = dailyTokenCap.takeIf { it > 0L }

    companion object {
        const val DEFAULT_DAILY_TOKEN_CAP = 200_000L

        /** The preference and backup keys of section 11, in the order listed there. */
        object Keys {
            const val PROACTIVITY = "learning.proactivity"
            const val DAILY_TOKEN_CAP = "learning.dailyTokenCap"
            const val WIFI_ONLY = "learning.wifiOnly"
            const val QUEUE_PAUSED = "learning.queuePaused"
            const val MODEL_PROVIDER_ID = "learning.modelProviderId"
            const val MODEL = "learning.model"
            const val SENTENCES_CONSENT = "learning.sentencesConsent"
            const val REMINDER_ENABLED = "review.reminder.enabled"
            const val REMINDER_HOUR = "review.reminder.hour"
            const val REMINDER_MINUTE = "review.reminder.minute"
        }
    }
}
