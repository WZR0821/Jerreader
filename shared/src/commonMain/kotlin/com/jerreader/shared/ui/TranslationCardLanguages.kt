package com.jerreader.shared.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jerreader.shared.domain.LanguageCode

/**
 * What one card translates between, as the 语言 row of its 原文 section
 * (2.9.0 SPEC 3) shows and changes it. It only ever concerns this one card;
 * what the translation settings say is where a card starts.
 *
 * [onChange] is called with the new pair; the caller translates the card's
 * text again with it (a comic's card first reads the block again in the new
 * source language) and passes the new pair back in. The row itself keeps no
 * choice of its own.
 */
class TranslationCardLanguages(
    /** What the card was asked to read in: null is 自动. */
    val sourceChoice: LanguageCode?,
    /**
     * The language the card actually reads in while [sourceChoice] is 自动
     * (the one recognised, as 「自动（日语）」 shows); null while it is not
     * known yet.
     */
    val detectedSource: LanguageCode?,
    val target: LanguageCode,
    /**
     * The language the text reader judged this block to be in (a comic's);
     * null where nothing was judged. The row does not show it yet: it is the
     * card's data for 「已是中文」 once the comic's text reading provides it.
     */
    val recognisedSource: LanguageCode? = null,
    /** 本书都用这个源语言 (a comic card): what the book is set to read in now; null: nothing fixed. */
    val bookSourceLanguage: LanguageCode? = null,
    /** 本书都用这个源语言: writes the chosen language into this comic's settings; null on a book's card. */
    val onUseSourceForBook: ((LanguageCode) -> Unit)? = null,
    val onChange: (TranslationLanguagePair) -> Unit
) {
    /** The language the translation reads in now: the choice, or what 自动 found. */
    val effectiveSource: LanguageCode? get() = sourceChoice ?: detectedSource

    val pair: TranslationLanguagePair get() = TranslationLanguagePair(sourceChoice, target)
}

/** A source (null: 自动) and a target language. */
data class TranslationLanguagePair(val source: LanguageCode?, val target: LanguageCode)

/**
 * The words and the lists of the 语言 row, kept apart from the drawing so
 * they can be tested (and so iOS can be held to the same ones).
 *
 * The lists are the ones the translation settings already have: 原文语言
 * is 自动 and the three languages the app translates between, 目标语言 the
 * three of them in the settings' order. Nothing here adds a language.
 */
object TranslationCardLanguagePolicy {
    /** 原文语言's options, null for 自动. */
    val sourceChoices: List<LanguageCode?> =
        listOf(null, LanguageCode.JAPANESE, LanguageCode.ENGLISH, LanguageCode.CHINESE_SIMPLIFIED)

    /** 目标语言's options, in the settings' order. */
    val targetChoices: List<LanguageCode> = LanguageCode.entries.toList()

    const val ROW_TITLE: String = "语言"
    const val AUTOMATIC: String = "自动"
    const val USE_FOR_BOOK: String = "本书都用这个源语言"

    /** The iOS `LanguageCode.displayName`. */
    fun name(language: LanguageCode): String = when (language) {
        LanguageCode.JAPANESE -> "日语"
        LanguageCode.ENGLISH -> "英语"
        LanguageCode.CHINESE_SIMPLIFIED -> "简体中文"
    }

    /** The source menu's value: 「日语」, or for 自动 what it found, 「自动（日语）」, or just 「自动」. */
    fun sourceTitle(choice: LanguageCode?, detected: LanguageCode?): String =
        when {
            choice != null -> name(choice)
            detected != null -> "$AUTOMATIC（${name(detected)}）"
            else -> AUTOMATIC
        }

    /** One entry of the source menu: 自动 is plain there, the value shows what it found. */
    fun sourceOptionTitle(choice: LanguageCode?): String = choice?.let(::name) ?: AUTOMATIC

    /** Whether picking [next] changes anything: the same pair is no new request. */
    fun isChange(current: TranslationLanguagePair, next: TranslationLanguagePair): Boolean = current != next

    /**
     * 本书都用这个源语言 is for a language that was picked, not 自动 (a comic's
     * book has the one language it reads in); once the book has it there is
     * nothing to ask for.
     */
    fun offersBookSource(languages: TranslationCardLanguages): Boolean =
        languages.onUseSourceForBook != null && languages.sourceChoice != null

    fun bookAlreadyUses(languages: TranslationCardLanguages): Boolean =
        languages.sourceChoice != null && languages.bookSourceLanguage == languages.sourceChoice

    /** Whether the source and the language it is translated into are the same one (nothing to translate). */
    fun isSameLanguage(languages: TranslationCardLanguages): Boolean =
        languages.effectiveSource != null && languages.effectiveSource == languages.target
}

/**
 * The 语言 row (2.9.0): 语言, then `[源语言 ▾] → [目标语言 ▾]`, two menus. A
 * card too narrow for both beside each other puts the arrow and the target
 * on a second line. 本书都用这个源语言 under it, on a comic's card, once a
 * source language is picked.
 */
@Composable
internal fun TranslationCardLanguageRow(languages: TranslationCardLanguages, modifier: Modifier = Modifier) {
    val policy = TranslationCardLanguagePolicy
    val change by rememberUpdatedState(languages.onChange)
    val current = languages.pair
    Column(
        modifier = modifier.fillMaxWidth().testTag("translation-card-languages"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            Box(Modifier.heightIn(min = TranslationCardHeaderMetrics.buttonHitSize), contentAlignment = Alignment.Center) {
                Text(
                    policy.ROW_TITLE,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.labelMedium.copy(lineHeight = 16.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
            TranslationCardLanguageMenu(
                title = policy.sourceTitle(languages.sourceChoice, languages.detectedSource),
                spokenName = "源语言",
                options = policy.sourceChoices.map { it to policy.sourceOptionTitle(it) },
                selected = languages.sourceChoice,
                tag = "translation-card-source-language",
                optionTag = { "translation-card-source-language-${it?.tag ?: "auto"}" },
                onSelect = { picked ->
                    val next = TranslationLanguagePair(picked, languages.target)
                    if (policy.isChange(current, next)) change(next)
                }
            )
            Row(
                modifier = Modifier.heightIn(min = TranslationCardHeaderMetrics.buttonHitSize),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "→",
                    modifier = Modifier.clearAndSetSemantics {},
                    style = MaterialTheme.typography.labelMedium.copy(lineHeight = 16.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                TranslationCardLanguageMenu(
                    title = policy.name(languages.target),
                    spokenName = "目标语言",
                    options = policy.targetChoices.map { it to policy.name(it) },
                    selected = languages.target,
                    tag = "translation-card-target-language",
                    optionTag = { "translation-card-target-language-${it.tag}" },
                    onSelect = { picked ->
                        val next = TranslationLanguagePair(languages.sourceChoice, picked)
                        if (policy.isChange(current, next)) change(next)
                    }
                )
            }
        }
        val useForBook = languages.onUseSourceForBook
        val bookSource = languages.sourceChoice
        if (useForBook != null && bookSource != null && policy.offersBookSource(languages)) {
            val done = policy.bookAlreadyUses(languages)
            TranslationCardTextButton(
                title = policy.USE_FOR_BOOK,
                icon = if (done) JerreaderIcon.CHECK else JerreaderIcon.BOOKS,
                onClick = { useForBook(bookSource) },
                enabled = !done,
                tag = "translation-card-source-language-for-book",
                contentDescription = if (done) {
                    "${policy.USE_FOR_BOOK}，已设置为${policy.name(bookSource)}"
                } else {
                    "${policy.USE_FOR_BOOK}，以后这本书都按${policy.name(bookSource)}识字和翻译"
                }
            )
        }
    }
}

/**
 * One language menu: a capsule 30 high in a 44 target, the value over a ⌄, in
 * the text colour at 6% like the header's buttons. It opens the options with
 * a check on the current one; TalkBack reads 「[spokenName]，值」.
 */
@Composable
private fun <T> TranslationCardLanguageMenu(
    title: String,
    spokenName: String,
    options: List<Pair<T, String>>,
    selected: T,
    tag: String,
    optionTag: (T) -> String,
    onSelect: (T) -> Unit
) {
    val palette = jerreaderPalette
    val metrics = TranslationCardHeaderMetrics
    var expanded by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduceMotion = LocalJerreaderReduceMotion.current
    val fill by animateColorAsState(
        targetValue = MaterialTheme.colorScheme.onSurface.copy(
            alpha = if (pressed || expanded) metrics.BUTTON_PRESSED_WASH_ALPHA else metrics.BUTTON_WASH_ALPHA
        ),
        animationSpec = if (reduceMotion) JerreaderMotion.reduced() else JerreaderMotion.stateChange(),
        label = "languageMenuFill"
    )
    Box {
        Box(
            modifier = Modifier
                .testTag(tag)
                .heightIn(min = metrics.buttonHitSize)
                .clickable(interactionSource = source, indication = null, role = Role.Button) { expanded = true }
                .clearAndSetSemantics {
                    contentDescription = "$spokenName，$title"
                    stateDescription = if (expanded) "已展开" else "已收起"
                    role = Role.Button
                    onClick(label = "选择$spokenName") {
                        expanded = true
                        true
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .height(30.dp)
                    .background(fill, CircleShape)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                JerreaderGlyph(JerreaderIcon.CHEVRON_DOWN, MaterialTheme.colorScheme.onSurface, Modifier.size(9.dp))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    modifier = Modifier
                        .testTag(optionTag(value))
                        .semantics { if (value == selected) stateDescription = "当前" },
                    trailingIcon = if (value == selected) {
                        { JerreaderGlyph(JerreaderIcon.CHECK, palette.accent, Modifier.size(16.dp)) }
                    } else {
                        null
                    }
                )
            }
        }
    }
}
