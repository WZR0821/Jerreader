import Foundation

/// 源语言 and 目标语言 in the card's 原文 section (2.9.0, docs/SPEC_2.9.0.md
/// section 3). The row sets the languages of this one card; the reader's
/// 翻译设置 are not touched. The lists are the ones 翻译设置 already has (the
/// app's translation languages), so the row adds no translation ability.
/// Android's card has the same row with the same words.
enum ReaderCardLanguage {
    /// What the source menu offers, in this order: 自动, then the languages.
    static let sourceChoices: [TranslationSourceLanguageChoice] =
        TranslationSourceLanguageChoice.allCases

    /// What the target menu offers: 简体中文, 英语, 日语 (Android's order;
    /// the two apps' menus read the same).
    static let targetLanguages: [LanguageCode] = [.simplifiedChinese, .english, .japanese]

    /// The word for a source choice in the menu itself.
    static func menuTitle(for choice: TranslationSourceLanguageChoice) -> String {
        choice == .automatic ? "自动" : choice.title
    }

    /// What the source menu shows for the card: the language chosen, or for
    /// 自动 the language it came out as, 「自动（日语）」; just 「自动」 while
    /// nothing is known yet.
    static func sourceLabel(
        choice: TranslationSourceLanguageChoice,
        detected: LanguageCode?
    ) -> String {
        guard choice == .automatic else { return choice.title }
        guard let detected else { return "自动" }
        return "自动（\(detected.displayName)）"
    }

    static func targetLabel(_ language: LanguageCode) -> String {
        language.displayName
    }

    /// The language a card's 自动 came out as: the one its translation goes
    /// from (`requested`), else what the page reader read the block in
    /// (`recognized`, 2.9.0: the card takes it in; 已是中文 comes with the
    /// reading patch's per-block language).
    static func detectedLanguage(
        recognized: LanguageCode?,
        requested: LanguageCode?
    ) -> LanguageCode? {
        requested ?? recognized
    }

    /// The comic reader's language for a choice; nil for 自动, which reads
    /// the block as the book does.
    static func mangaLanguage(for choice: TranslationSourceLanguageChoice) -> MangaTextLanguage? {
        switch choice {
        case .automatic: return nil
        case .japanese: return .japanese
        case .english: return .english
        case .simplifiedChinese: return .chinese
        }
    }

    /// The language tag 本书都用这个源语言 writes into the book's own 语言.
    static func bookLanguageTag(for choice: TranslationSourceLanguageChoice) -> String? {
        switch choice {
        case .automatic: return nil
        case .japanese: return "ja"
        case .english: return "en"
        case .simplifiedChinese: return "zh-Hans"
        }
    }

    /// Whether the card offers 本书都用这个源语言: on a comic, once a
    /// language (not 自动) is chosen that the book does not already have.
    static func offersBookWideSource(
        choice: TranslationSourceLanguageChoice,
        bookLanguageTag: String?,
        isComic: Bool
    ) -> Bool {
        guard isComic, let mangaLanguage = mangaLanguage(for: choice) else { return false }
        guard let tag = bookLanguageTag, !tag.isEmpty else { return true }
        return MangaTextLanguage(bookLanguage: tag) != mangaLanguage
    }

    /// The language a card's 原文 is spoken in, for VoiceOver on the row.
    static func accessibilityValue(source: String, target: String) -> String {
        "\(source)，译为\(target)"
    }
}
