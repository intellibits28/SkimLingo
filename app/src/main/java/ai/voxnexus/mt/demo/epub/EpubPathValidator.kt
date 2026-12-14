package ai.voxnexus.mt.demo.epub

import java.text.Normalizer
import java.util.Locale

/** Pure-JVM archive path safety validator and OPF-relative href resolver. */
internal object EpubPathValidator {
    private val TEXT_EXTENSIONS = setOf(
        "xml", "xhtml", "html", "htm", "opf", "ncx", "css", "svg", "txt", "smil",
    )

    /**
     * Validates a raw ZIP entry path against traversal, absolute paths, Windows separators,
     * null bytes, and dot segments. Returns the cleaned path (without trailing slash for dirs).
     */
    fun validateEntryPath(rawPath: String): String {
        if (rawPath.isBlank()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "Blank ZIP entry path", rawPath),
            )
        }
        if ('\u0000' in rawPath || '\\' in rawPath || rawPath.startsWith("/")) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "Unsafe ZIP entry path", rawPath),
            )
        }
        if (rawPath.length >= 2 && rawPath[1] == ':' && rawPath[0].isLetter()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "Drive-prefixed ZIP entry path", rawPath),
            )
        }
        val trimmed = rawPath.removeSuffix("/")
        val segments = trimmed.split('/')
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.PATH_TRAVERSAL,
                        "Path traversal or invalid segment in ZIP entry",
                        rawPath,
                    ),
                )
            }
        }
        return trimmed
    }

    /** Unicode NFC + root-locale case-folded key for duplicate normalized path detection. */
    fun normalizedCollisionKey(validatedPath: String): String =
        Normalizer.normalize(validatedPath, Normalizer.Form.NFC).lowercase(Locale.ROOT)

    /** Resolves an OPF-relative href against [opfPath] while rejecting root escape. */
    fun resolveRelativePath(opfPath: String, href: String): String {
        val cleanHref = href.substringBefore('#').substringBefore('?').trim()
        if (cleanHref.isEmpty() || '\u0000' in cleanHref || '\\' in cleanHref || cleanHref.startsWith("/")) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "Unsafe OPF manifest href", href),
            )
        }
        if ("://" in cleanHref || (cleanHref.length >= 2 && cleanHref[1] == ':' && cleanHref[0].isLetter())) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "External or drive-prefixed OPF href", href),
            )
        }
        val baseSegments = opfPath.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }.toMutableList()
        for (segment in cleanHref.split('/')) {
            when (segment) {
                "", "." -> continue
                ".." -> {
                    if (baseSegments.isEmpty()) {
                        throw EpubValidationException(
                            EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "OPF href escapes archive root", href),
                        )
                    }
                    baseSegments.removeAt(baseSegments.lastIndex)
                }
                else -> baseSegments += segment
            }
        }
        if (baseSegments.isEmpty()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.PATH_TRAVERSAL, "OPF href resolves to empty path", href),
            )
        }
        return baseSegments.joinToString("/")
    }

    /**
     * Computes a normalized relative POSIX href from [fromFilePath] (e.g. a chapter XHTML entry)
     * to [toFilePath] (e.g. an embedded font entry inside the same archive).
     */
    fun relativizePath(fromFilePath: String, toFilePath: String): String {
        val cleanFrom = validateEntryPath(fromFilePath)
        val cleanTo = validateEntryPath(toFilePath)
        val fromDirs = cleanFrom.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }
        val toParts = cleanTo.split('/')
        val toDirs = toParts.dropLast(1)
        val toFileName = toParts.last()

        var commonPrefix = 0
        val maxCommon = minOf(fromDirs.size, toDirs.size)
        while (commonPrefix < maxCommon && fromDirs[commonPrefix] == toDirs[commonPrefix]) {
            commonPrefix++
        }

        val relSegments = ArrayList<String>()
        repeat(fromDirs.size - commonPrefix) {
            relSegments += ".."
        }
        for (i in commonPrefix until toDirs.size) {
            relSegments += toDirs[i]
        }
        relSegments += toFileName
        return relSegments.joinToString("/")
    }

    /** True when the entry should be governed by `MAX_SINGLE_TEXT_ENTRY_BYTES` (`2 MiB`). */
    fun isTextLikeEntry(validatedPath: String): Boolean {
        val fileName = validatedPath.substringAfterLast('/').lowercase(Locale.ROOT)
        if (fileName == "mimetype") return true
        val ext = fileName.substringAfterLast('.', "")
        return ext in TEXT_EXTENSIONS
    }
}
