package ai.voxnexus.mt.demo.ui

/** The source and target language of a translation, with the rules of the language card. */
data class LanguagePair(val source: String, val target: String) {
    enum class Side { SOURCE, TARGET }

    val canSwap: Boolean get() = source in TARGET_LANGUAGES

    fun swapped() = if (canSwap) LanguagePair(target, source) else this

    /** Picks [code] for one side; picking the language of the other side swaps the pair. */
    fun pick(side: Side, code: String): LanguagePair = when (side) {
        Side.SOURCE -> when {
            code != target -> copy(source = code)
            source in TARGET_LANGUAGES -> LanguagePair(code, source)
            else -> this
        }
        Side.TARGET -> when {
            code !in TARGET_LANGUAGES -> this
            code == source -> LanguagePair(target, code)
            else -> copy(target = code)
        }
    }

    /** Keep a supported pair or choose a model-supported source with an allowed target. */
    fun supportedBy(languages: List<String>): LanguagePair {
        if (languages.isEmpty()) return this
        val targets = supportedTargets(languages)
        if (source in languages && target in targets && source != target) return this
        val nextTarget = DEFAULT.target.takeIf { it in targets } ?: targets.firstOrNull() ?: DEFAULT.target
        val nextSource = DEFAULT.source.takeIf { it in languages && it != nextTarget }
            ?: languages.firstOrNull { it != nextTarget }
            ?: nextTarget
        return LanguagePair(nextSource, nextTarget)
    }

    companion object {
        val DEFAULT = LanguagePair("zh-Hans", "en")
        val TARGET_LANGUAGES = setOf("my", "en")

        /** Only model-supported Myanmar and English choices may be targets. */
        fun supportedTargets(languages: List<String>): List<String> =
            TARGET_LANGUAGES.filter { it in languages }

        /** Keep every model language available as a source, while filtering target choices. */
        fun choices(side: Side, languages: List<String>): List<String> =
            if (side == Side.TARGET) supportedTargets(languages) else languages
    }
}
