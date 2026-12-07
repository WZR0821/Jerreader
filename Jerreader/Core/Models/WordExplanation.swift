import Foundation

struct WordExample: Codable, Equatable, Sendable {
    let sourceText: String
    let translatedText: String?
    let sourceLabel: String?

    init(
        sourceText: String,
        translatedText: String? = nil,
        sourceLabel: String? = nil
    ) {
        self.sourceText = sourceText
        self.translatedText = translatedText
        self.sourceLabel = sourceLabel
    }
}

struct WordExplanation: Equatable, Sendable {
    let surfaceForm: String
    let lemma: String?
    let reading: String?
    let language: LanguageCode
    let partOfSpeech: String?
    let definitions: [String]
    let inflectionNote: String?
    let examples: [WordExample]
    let usageNote: String?
    let sentenceContext: String?

    /// The same explanation with another original sentence.
    func withSentenceContext(_ context: String?) -> WordExplanation {
        WordExplanation(
            surfaceForm: surfaceForm, lemma: lemma, reading: reading, language: language,
            partOfSpeech: partOfSpeech, definitions: definitions, inflectionNote: inflectionNote,
            examples: examples, usageNote: usageNote, sentenceContext: context
        )
    }

    var contextualDictionaryEntry: String {
        "词典形：\(lemma ?? surfaceForm)\n读音：\(reading ?? "")\n词性：\(partOfSpeech ?? "")\n释义：\(definitions.joined(separator: "；"))"
    }

    init(
        surfaceForm: String,
        lemma: String?,
        reading: String?,
        language: LanguageCode,
        partOfSpeech: String?,
        definitions: [String],
        inflectionNote: String? = nil,
        examples: [WordExample] = [],
        usageNote: String?,
        sentenceContext: String?
    ) {
        self.surfaceForm = surfaceForm
        self.lemma = lemma
        self.reading = reading
        self.language = language
        self.partOfSpeech = partOfSpeech
        self.definitions = definitions
        self.inflectionNote = inflectionNote
        self.examples = examples
        self.usageNote = usageNote
        self.sentenceContext = sentenceContext
    }
}
