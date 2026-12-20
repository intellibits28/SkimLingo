package ai.voxnexus.mt.demo.markdown

import ai.voxnexus.mt.demo.book.BookChapterInfo
import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.book.BookReconstructionPayload
import ai.voxnexus.mt.demo.book.BookWorkspace
import ai.voxnexus.mt.demo.book.LoadedBook
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.DocumentMetadata
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.document.PreservedBlockNote
import ai.voxnexus.mt.demo.document.SectionInfo
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue

/**
 * Pure-JVM Markdown parser producing [TranslationDocument] + [MarkdownDocumentModel].
 *
 * Line endings are normalized to `\n` (CRLF/CR -> LF) during intake.
 * H1 and H2 headings form chapter breaks; files without H1/H2 headings become a single chapter.
 */
class MarkdownInputAdapter {
    fun extract(
        workspace: BookWorkspace,
        decodedText: String,
        isCancelled: () -> Boolean = { false },
    ): BookExtractionResult {
        if (isCancelled()) {
            return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Markdown extraction cancelled"),
            )
        }
        val normalized = decodedText.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.isBlank()) {
            return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Markdown file is empty"),
            )
        }

        val trailingNewline = normalized.endsWith('\n')
        val lines = if (trailingNewline) normalized.dropLast(1).split('\n') else normalized.split('\n')
        val defaultTitle = stemFromDisplayName(workspace.displayName)

        val elements = mutableListOf<MarkdownElement>()
        val chapters = mutableListOf<BookChapterInfo>()
        val blocks = mutableListOf<ContentBlock>()
        val importNotes = mutableListOf<PreservedBlockNote>()
        val chapterOrdinals = HashMap<String, Int>()
        var currentChapterIdx = 0
        var currentChapterKey = chapterKey(0)
        var hasOpenedChapter0 = false
        var firstH1Title: String? = null
        var globalOrder = 0

        fun ensureChapter(key: String, label: String?, idx: Int) {
            if (chapters.none { it.key == key }) {
                chapters += BookChapterInfo(index = idx, key = key, label = label)
            }
        }

        fun ensureCurrentChapter(defaultLabel: String? = defaultTitle) {
            if (!hasOpenedChapter0 && chapters.isEmpty()) {
                hasOpenedChapter0 = true
                ensureChapter(currentChapterKey, defaultLabel, currentChapterIdx)
            }
        }

        fun nextBlock(
            chapterKey: String,
            kind: ContentKind,
            separation: Separation,
            protectedText: MarkdownProtectedText,
        ): BlockId {
            val ordinal = chapterOrdinals[chapterKey] ?: 0
            chapterOrdinals[chapterKey] = ordinal + 1
            val blockId = BlockId("md-v1:$chapterKey:$ordinal")
            val location = SourceLocation("$chapterKey#block[$ordinal]")
            val sourceHash = ContentHashes.canonicalBlockHash(
                locationKey = location.key,
                sourceText = protectedText.protectedText,
                expectedPlaceholders = protectedText.expectedPlaceholders,
            )
            blocks += ContentBlock(
                id = blockId,
                order = globalOrder++,
                kind = kind,
                sourceText = protectedText.protectedText,
                sourceLocation = location,
                structure = BlockStructure(
                    separation = separation,
                    parentKey = chapterKey,
                    ordinalWithinParent = ordinal,
                ),
                sourceHash = sourceHash,
                expectedPlaceholders = protectedText.expectedPlaceholders,
            )
            return blockId
        }

        fun addPreservedNote(
            chapterKey: String,
            kind: PreservedBlockKind,
            location: String,
            tagOrSyntax: String,
            preview: String? = null,
        ) {
            importNotes += PreservedBlockNote(
                chapterKey = chapterKey,
                kind = kind,
                location = location,
                tagOrSyntax = tagOrSyntax,
                preview = preview?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.take(72),
            )
        }

        var i = 0
        val frontMatterEnd = parseLeadingYamlFrontMatter(lines)
        var hasFrontMatter = false
        var frontMatterPreview: String? = null
        var frontMatterEndLine = 0
        if (frontMatterEnd != null) {
            val fmLines = lines.subList(0, frontMatterEnd + 1).toList()
            elements += MarkdownElement.FrontMatter(fmLines)
            hasFrontMatter = true
            frontMatterEndLine = frontMatterEnd + 1
            frontMatterPreview = fmLines.drop(1).dropLast(1).firstOrNull { it.isNotBlank() }
            i = frontMatterEnd + 1
        }
        while (i < lines.size) {
            if (isCancelled()) {
                return BookExtractionResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Markdown extraction cancelled"),
                )
            }
            val line = lines[i]

            // 1. Blank lines
            if (line.isBlank()) {
                var count = 0
                while (i < lines.size && lines[i].isBlank()) {
                    count++
                    i++
                }
                elements += MarkdownElement.BlankLines(count)
                continue
            }

            // 2. Fenced code block
            val fenceMatch = FENCE_OPEN_REGEX.matchEntire(line)
            if (fenceMatch != null) {
                val startLine = i + 1
                ensureCurrentChapter()
                val fenceChars = fenceMatch.groupValues[1]
                val fenceChar = fenceChars[0]
                val fenceLen = fenceChars.length
                val codeLines = mutableListOf(line)
                i++
                while (i < lines.size) {
                    val curr = lines[i]
                    codeLines += curr
                    i++
                    if (isClosingFence(curr, fenceChar, fenceLen)) break
                }
                elements += MarkdownElement.FencedCodeBlock(codeLines)
                addPreservedNote(
                    chapterKey = currentChapterKey,
                    kind = PreservedBlockKind.PREFORMATTED_CODE,
                    location = "$currentChapterKey#line[$startLine]",
                    tagOrSyntax = "fenced code (${fenceChars.take(3)})",
                    preview = codeLines.drop(1).dropLast(1).firstOrNull { it.isNotBlank() },
                )
                continue
            }

            // 3. Display math block ($$ ... $$)
            if (line.trimStart().startsWith("$$")) {
                val startLine = i + 1
                ensureCurrentChapter()
                val trimmed = line.trim()
                if (trimmed.length > 4 && trimmed.endsWith("$$")) {
                    elements += MarkdownElement.DisplayMathBlock(listOf(line))
                    addPreservedNote(
                        chapterKey = currentChapterKey,
                        kind = PreservedBlockKind.MATH,
                        location = "$currentChapterKey#line[$startLine]",
                        tagOrSyntax = "$$ math block",
                        preview = trimmed,
                    )
                    i++
                    continue
                }
                val mathLines = mutableListOf(line)
                i++
                while (i < lines.size) {
                    val curr = lines[i]
                    mathLines += curr
                    i++
                    if (curr.trimEnd().endsWith("$$")) break
                }
                elements += MarkdownElement.DisplayMathBlock(mathLines)
                addPreservedNote(
                    chapterKey = currentChapterKey,
                    kind = PreservedBlockKind.MATH,
                    location = "$currentChapterKey#line[$startLine]",
                    tagOrSyntax = "$$ math block",
                    preview = mathLines.drop(1).dropLast(1).firstOrNull { it.isNotBlank() } ?: trimmed,
                )
                continue
            }

            // 4. HTML comment / block
            if (isHtmlBlockStart(line)) {
                val startLine = i + 1
                val htmlLines = mutableListOf(line)
                val isComment = line.trimStart().startsWith("<!--")
                if (isComment && "-->" !in line) {
                    i++
                    while (i < lines.size) {
                        val curr = lines[i]
                        htmlLines += curr
                        i++
                        if ("-->" in curr) break
                    }
                } else {
                    i++
                    while (i < lines.size && lines[i].isNotBlank() && isHtmlContinuation(lines[i])) {
                        htmlLines += lines[i]
                        i++
                    }
                }
                elements += MarkdownElement.HtmlBlock(htmlLines)
                if (!isComment) {
                    ensureCurrentChapter()
                    val openTag = HTML_BLOCK_TAG_REGEX.find(line.trimStart())?.groupValues?.getOrNull(1)?.lowercase()
                    val (htmlKind, htmlSyntax) = when (openTag) {
                        "table" -> PreservedBlockKind.TABLE to "HTML <table>"
                        "math" -> PreservedBlockKind.MATH to "HTML <math>"
                        "pre" -> PreservedBlockKind.PREFORMATTED_CODE to "HTML <pre>"
                        "svg" -> PreservedBlockKind.SVG_OR_MEDIA to "HTML <svg>"
                        null -> PreservedBlockKind.RAW_HTML to "HTML block"
                        else -> PreservedBlockKind.RAW_HTML to "HTML <$openTag>"
                    }
                    addPreservedNote(
                        chapterKey = currentChapterKey,
                        kind = htmlKind,
                        location = "$currentChapterKey#line[$startLine]",
                        tagOrSyntax = htmlSyntax,
                        preview = htmlLines.joinToString(" "),
                    )
                }
                continue
            }

            // 5. ATX heading
            val atxMatch = ATX_HEADING_REGEX.matchEntire(line)
            if (atxMatch != null) {
                val startLine = i + 1
                val prefix = atxMatch.groupValues[1]
                val hashes = atxMatch.groupValues[2]
                val level = hashes.length
                val content = atxMatch.groupValues[3]
                val closing = atxMatch.groupValues[4]
                val cleanTitle = stripInlineSyntaxForLabel(content)
                if (level == 1 && firstH1Title == null && cleanTitle.isNotEmpty()) {
                    firstH1Title = cleanTitle
                }
                if (level <= 2) {
                    if (chapters.isNotEmpty() || blocks.isNotEmpty()) {
                        currentChapterIdx++
                        currentChapterKey = chapterKey(currentChapterIdx)
                    }
                    hasOpenedChapter0 = true
                    ensureChapter(currentChapterKey, cleanTitle.ifBlank { defaultTitle }, currentChapterIdx)
                } else {
                    ensureCurrentChapter()
                }
                val protected = MarkdownPlaceholderProtector.protect(content)
                val blockId = if (protected.hasTranslatableText) {
                    nextBlock(currentChapterKey, ContentKind.HEADING, Separation.HEADING, protected)
                } else {
                    if (content.isNotBlank()) {
                        addPreservedNote(
                            chapterKey = currentChapterKey,
                            kind = PreservedBlockKind.CODE_OR_SYMBOL_ONLY,
                            location = "$currentChapterKey#line[$startLine]",
                            tagOrSyntax = "heading code/symbol",
                            preview = content,
                        )
                    }
                    null
                }
                elements += MarkdownElement.Heading(
                    level = level,
                    prefix = prefix,
                    rawContent = content,
                    closingHashes = closing,
                    isSetext = false,
                    setextUnderline = null,
                    rawLines = listOf(line),
                    blockId = blockId,
                    protectedText = protected.takeIf { blockId != null },
                    chapterKey = currentChapterKey,
                )
                i++
                continue
            }

            // 6. Horizontal rule
            if (HORIZONTAL_RULE_REGEX.matches(line)) {
                elements += MarkdownElement.HorizontalRule(line)
                i++
                continue
            }

            // 7. GFM pipe table
            if (line.contains('|') && i + 1 < lines.size && TABLE_SEPARATOR_REGEX.matches(lines[i + 1])) {
                ensureCurrentChapter()
                val sepLine = lines[i + 1]
                val headerRow = buildTableRow(line, currentChapterKey, ::nextBlock)
                i += 2
                val bodyRows = mutableListOf<MarkdownTableRow>()
                while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|') && !isBlockOpener(lines[i])) {
                    bodyRows += buildTableRow(lines[i], currentChapterKey, ::nextBlock)
                    i++
                }
                elements += MarkdownElement.Table(
                    headerRow = headerRow,
                    separatorLine = sepLine,
                    bodyRows = bodyRows,
                    chapterKey = currentChapterKey,
                )
                continue
            }

            // 8. Blockquote
            if (BLOCKQUOTE_LINE_REGEX.matches(line)) {
                ensureCurrentChapter()
                val quoteChunkLines = mutableListOf<String>()
                var quotePrefix = "> "
                while (i < lines.size && BLOCKQUOTE_LINE_REGEX.matches(lines[i])) {
                    val qLine = lines[i]
                    val stripped = stripBlockquotePrefix(qLine)
                    if (stripped.second.isBlank()) {
                        if (quoteChunkLines.isNotEmpty()) {
                            val joined = quoteChunkLines.joinToString(" ") { stripBlockquotePrefix(it).second.trim() }
                            val protected = MarkdownPlaceholderProtector.protect(joined)
                            val blockId = if (protected.hasTranslatableText) {
                                nextBlock(currentChapterKey, ContentKind.BLOCKQUOTE, Separation.PARAGRAPH, protected)
                            } else {
                                null
                            }
                            elements += MarkdownElement.Blockquote(
                                prefix = quotePrefix,
                                rawLines = quoteChunkLines.toList(),
                                blockId = blockId,
                                protectedText = protected.takeIf { blockId != null },
                                chapterKey = currentChapterKey,
                            )
                            quoteChunkLines.clear()
                        }
                        elements += MarkdownElement.RawLine(qLine)
                    } else {
                        if (quoteChunkLines.isEmpty()) {
                            quotePrefix = stripped.first
                        }
                        quoteChunkLines += qLine
                    }
                    i++
                }
                if (quoteChunkLines.isNotEmpty()) {
                    val joined = quoteChunkLines.joinToString(" ") { stripBlockquotePrefix(it).second.trim() }
                    val protected = MarkdownPlaceholderProtector.protect(joined)
                    val blockId = if (protected.hasTranslatableText) {
                        nextBlock(currentChapterKey, ContentKind.BLOCKQUOTE, Separation.PARAGRAPH, protected)
                    } else {
                        null
                    }
                    elements += MarkdownElement.Blockquote(
                        prefix = quotePrefix,
                        rawLines = quoteChunkLines.toList(),
                        blockId = blockId,
                        protectedText = protected.takeIf { blockId != null },
                        chapterKey = currentChapterKey,
                    )
                }
                continue
            }

            // 9. List item
            val listMatch = LIST_ITEM_REGEX.matchEntire(line)
            if (listMatch != null) {
                ensureCurrentChapter()
                val indent = listMatch.groupValues[1]
                val marker = listMatch.groupValues[2]
                val markerSpace = listMatch.groupValues[3]
                val taskPrefix = listMatch.groupValues[4]
                val firstItemText = listMatch.groupValues[5]
                val itemRawLines = mutableListOf(line)
                val itemTextLines = mutableListOf(firstItemText)
                i++
                while (i < lines.size) {
                    val next = lines[i]
                    if (next.isBlank()) break
                    if (isBlockOpener(next)) break
                    if (LIST_ITEM_REGEX.matches(next)) break
                    itemRawLines += next
                    itemTextLines += next.trim()
                    i++
                }
                val joined = itemTextLines.joinToString(" ") { it.trim() }.trim()
                val protected = MarkdownPlaceholderProtector.protect(joined)
                val blockId = if (protected.hasTranslatableText) {
                    nextBlock(currentChapterKey, ContentKind.LIST_ITEM, Separation.LIST_ITEM, protected)
                } else {
                    null
                }
                elements += MarkdownElement.ListItem(
                    indent = indent,
                    marker = marker + markerSpace,
                    taskPrefix = taskPrefix,
                    rawLines = itemRawLines,
                    blockId = blockId,
                    protectedText = protected.takeIf { blockId != null },
                    chapterKey = currentChapterKey,
                )
                continue
            }

            // 10. Standalone image block
            if (STANDALONE_IMAGE_REGEX.matches(line)) {
                ensureCurrentChapter()
                val startLine = i + 1
                elements += MarkdownElement.ImageBlock(line)
                addPreservedNote(
                    chapterKey = currentChapterKey,
                    kind = PreservedBlockKind.SVG_OR_MEDIA,
                    location = "$currentChapterKey#line[$startLine]",
                    tagOrSyntax = "image",
                    preview = line.trim(),
                )
                i++
                continue
            }

            // 11. Indented code block (4 spaces or leading tab)
            if (line.startsWith("    ") || line.startsWith("\t")) {
                val startLine = i + 1
                ensureCurrentChapter()
                val codeLines = mutableListOf(line)
                i++
                while (i < lines.size && (lines[i].startsWith("    ") || lines[i].startsWith("\t"))) {
                    codeLines += lines[i]
                    i++
                }
                elements += MarkdownElement.IndentedCodeBlock(codeLines)
                addPreservedNote(
                    chapterKey = currentChapterKey,
                    kind = PreservedBlockKind.PREFORMATTED_CODE,
                    location = "$currentChapterKey#line[$startLine]",
                    tagOrSyntax = "indented code",
                    preview = codeLines.firstOrNull { it.isNotBlank() },
                )
                continue
            }

            // 12. Paragraph or Setext heading
            val paraStartLine = i + 1
            val paraLines = mutableListOf(line)
            i++
            if (i < lines.size && SETEXT_UNDERLINE_REGEX.matches(lines[i])) {
                val underline = lines[i]
                val level = if (underline.trimStart().startsWith('=')) 1 else 2
                val rawContent = line.trim()
                val cleanTitle = stripInlineSyntaxForLabel(rawContent)
                if (level == 1 && firstH1Title == null && cleanTitle.isNotEmpty()) {
                    firstH1Title = cleanTitle
                }
                if (chapters.isNotEmpty() || blocks.isNotEmpty()) {
                    currentChapterIdx++
                    currentChapterKey = chapterKey(currentChapterIdx)
                }
                hasOpenedChapter0 = true
                ensureChapter(currentChapterKey, cleanTitle.ifBlank { defaultTitle }, currentChapterIdx)
                val protected = MarkdownPlaceholderProtector.protect(rawContent)
                val blockId = if (protected.hasTranslatableText) {
                    nextBlock(currentChapterKey, ContentKind.HEADING, Separation.HEADING, protected)
                } else {
                    null
                }
                elements += MarkdownElement.Heading(
                    level = level,
                    prefix = "",
                    rawContent = rawContent,
                    closingHashes = "",
                    isSetext = true,
                    setextUnderline = underline,
                    rawLines = listOf(line, underline),
                    blockId = blockId,
                    protectedText = protected.takeIf { blockId != null },
                    chapterKey = currentChapterKey,
                )
                i++
                continue
            }

            while (i < lines.size) {
                val next = lines[i]
                if (next.isBlank()) break
                if (isBlockOpener(next)) break
                if (next.contains('|') && i + 1 < lines.size && TABLE_SEPARATOR_REGEX.matches(lines[i + 1])) break
                paraLines += next
                i++
            }
            ensureCurrentChapter()
            val joinedPara = paraLines.joinToString(" ") { it.trim() }
            val protected = MarkdownPlaceholderProtector.protect(joinedPara)
            val blockId = if (protected.hasTranslatableText) {
                nextBlock(currentChapterKey, ContentKind.PARAGRAPH, Separation.PARAGRAPH, protected)
            } else {
                if (joinedPara.isNotBlank()) {
                    addPreservedNote(
                        chapterKey = currentChapterKey,
                        kind = PreservedBlockKind.CODE_OR_SYMBOL_ONLY,
                        location = "$currentChapterKey#line[$paraStartLine]",
                        tagOrSyntax = "code/symbol-only",
                        preview = joinedPara,
                    )
                }
                null
            }
            elements += MarkdownElement.Paragraph(
                rawLines = paraLines,
                blockId = blockId,
                protectedText = protected.takeIf { blockId != null },
                chapterKey = currentChapterKey,
            )
        }

        if (blocks.isEmpty()) {
            return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Markdown document has no translatable text"),
            )
        }

        val preliminaryChapterKeys = buildSet {
            for (b in blocks) b.structure.parentKey?.let(::add)
            for (n in importNotes) add(n.chapterKey)
        }
        val resolvedChapters = chapters.filter { ch ->
            ch.key in preliminaryChapterKeys
        }.mapIndexed { idx, ch -> ch.copy(index = idx) }
            .ifEmpty { listOf(BookChapterInfo(index = 0, key = currentChapterKey, label = defaultTitle)) }

        val finalImportNotes = buildList {
            if (hasFrontMatter) {
                val fmChapterKey = resolvedChapters.first().key
                add(
                    PreservedBlockNote(
                        chapterKey = fmChapterKey,
                        kind = PreservedBlockKind.FRONT_MATTER,
                        location = "$fmChapterKey#lines[1..$frontMatterEndLine]",
                        tagOrSyntax = "YAML front matter",
                        preview = frontMatterPreview?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.take(72),
                    ),
                )
            }
            addAll(importNotes)
        }

        val sections = resolvedChapters.map { ch ->
            SectionInfo(key = ch.key, order = ch.index, label = ch.label)
        }
        val metadata = DocumentMetadata(
            title = firstH1Title ?: defaultTitle,
            sections = sections,
        )
        val document = TranslationDocument(
            id = DocumentId("md:${workspace.workspaceId}"),
            sourceRevision = workspace.sourceRevision,
            sourceFormat = BookFormat.MARKDOWN.id,
            blocks = blocks,
            metadata = metadata,
        )
        val model = MarkdownDocumentModel(
            trailingNewline = trailingNewline,
            elements = elements,
            chapters = resolvedChapters,
            title = metadata.title,
            importNotes = finalImportNotes,
        )
        return BookExtractionResult.Success(
            LoadedBook(
                workspace = workspace,
                document = document,
                chapters = resolvedChapters,
                payload = BookReconstructionPayload.Markdown(model),
            ),
        )
    }

    private fun buildTableRow(
        rawLine: String,
        chapterKey: String,
        allocateBlock: (String, ContentKind, Separation, MarkdownProtectedText) -> BlockId,
    ): MarkdownTableRow {
        val trimmed = rawLine.trim()
        val hasLeadingPipe = trimmed.startsWith('|')
        val hasTrailingPipe = trimmed.endsWith('|') && !trimmed.endsWith("\\|")
        val rawCells = splitTableCells(trimmed, hasLeadingPipe, hasTrailingPipe)
        val cells = rawCells.map { cellText ->
            val clean = cellText.trim()
            val protected = if (clean.isNotEmpty()) MarkdownPlaceholderProtector.protect(clean) else null
            val blockId = if (protected != null && protected.hasTranslatableText) {
                allocateBlock(chapterKey, ContentKind.TABLE_CELL, Separation.PARAGRAPH, protected)
            } else {
                null
            }
            MarkdownTableCell(
                rawText = clean,
                blockId = blockId,
                protectedText = protected.takeIf { blockId != null },
            )
        }
        return MarkdownTableRow(
            rawLine = rawLine,
            cells = cells,
            hasLeadingPipe = hasLeadingPipe,
            hasTrailingPipe = hasTrailingPipe,
        )
    }

    private fun splitTableCells(trimmedLine: String, hasLeadingPipe: Boolean, hasTrailingPipe: Boolean): List<String> {
        var inner = trimmedLine
        if (hasLeadingPipe && inner.isNotEmpty()) inner = inner.drop(1)
        if (hasTrailingPipe && inner.isNotEmpty()) inner = inner.dropLast(1)
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        var inTicks = 0
        while (i < inner.length) {
            val ch = inner[i]
            if (ch == '\\' && i + 1 < inner.length && inner[i + 1] == '|') {
                current.append("\\|")
                i += 2
                continue
            }
            if (ch == '`') {
                var run = 0
                while (i + run < inner.length && inner[i + run] == '`') run++
                if (inTicks == 0) inTicks = run else if (inTicks == run) inTicks = 0
                current.append(inner, i, i + run)
                i += run
                continue
            }
            if (ch == '|' && inTicks == 0) {
                cells += current.toString()
                current.clear()
            } else {
                current.append(ch)
            }
            i++
        }
        cells += current.toString()
        return cells
    }

    private fun stripBlockquotePrefix(line: String): Pair<String, String> {
        var i = 0
        while (i < line.length && line[i] == ' ') i++
        while (i < line.length && (line[i] == '>' || line[i] == ' ')) {
            if (line[i] == '>') {
                i++
                if (i < line.length && line[i] == ' ') i++
            } else {
                break
            }
        }
        return line.substring(0, i) to line.substring(i)
    }

    private fun parseLeadingYamlFrontMatter(lines: List<String>): Int? {
        if (lines.size < 2 || lines[0].trimEnd() != "---") return null
        for (j in 1 until lines.size) {
            val closing = lines[j].trimEnd()
            if (closing != "---" && closing != "...") continue
            if (j == 1) return 1
            var hasKeyValue = false
            for (idx in 1 until j) {
                val raw = lines[idx]
                if (raw.isBlank()) continue
                if (raw[0] == ' ' || raw[0] == '\t') continue
                if (raw.startsWith("#")) continue
                if (YAML_KEY_LINE_REGEX.matches(raw)) {
                    hasKeyValue = true
                    continue
                }
                if (raw.startsWith("- ") || raw == "-") continue
                return null
            }
            return if (hasKeyValue) j else null
        }
        return null
    }

    private fun isClosingFence(line: String, fenceChar: Char, minLength: Int): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < minLength) return false
        return trimmed.all { it == fenceChar }
    }

    private fun isHtmlBlockStart(line: String): Boolean {
        val trimmed = line.trimStart()
        if (!trimmed.startsWith('<')) return false
        if (trimmed.startsWith("<!--")) return true
        val match = HTML_BLOCK_TAG_REGEX.find(trimmed) ?: return false
        val tagName = match.groupValues[1].lowercase()
        return tagName in HTML_BLOCK_TAGS
    }

    private fun isHtmlContinuation(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith('<') || trimmed.endsWith('>')
    }

    private fun isBlockOpener(line: String): Boolean =
        FENCE_OPEN_REGEX.matches(line) ||
            line.trimStart().startsWith("$$") ||
            ATX_HEADING_REGEX.matches(line) ||
            HORIZONTAL_RULE_REGEX.matches(line) ||
            BLOCKQUOTE_LINE_REGEX.matches(line) ||
            LIST_ITEM_REGEX.matches(line) ||
            STANDALONE_IMAGE_REGEX.matches(line) ||
            isHtmlBlockStart(line)

    private fun stripInlineSyntaxForLabel(raw: String): String =
        raw.replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
            .replace("`", "")
            .trim()

    private fun chapterKey(index: Int): String = "md:ch:$index"

    private fun stemFromDisplayName(displayName: String): String {
        val clean = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val dot = clean.lastIndexOf('.')
        val stem = if (dot > 0) clean.substring(0, dot) else clean
        return stem.ifBlank { "Document" }
    }

    companion object {
        private val FENCE_OPEN_REGEX = Regex("^ {0,3}(`{3,}|~{3,}).*$")
        private val ATX_HEADING_REGEX = Regex("^( {0,3}(#{1,6})\\s+)(.*?)(\\s+#+)?\\s*$")
        private val HORIZONTAL_RULE_REGEX = Regex("^ {0,3}(?:(\\*\\s*){3,}|(-\\s*){3,}|(_\\s*){3,})$")
        private val SETEXT_UNDERLINE_REGEX = Regex("^ {0,3}(?:=+|-+)\\s*$")
        private val TABLE_SEPARATOR_REGEX = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")
        private val BLOCKQUOTE_LINE_REGEX = Regex("^ {0,3}>.*$")
        private val LIST_ITEM_REGEX = Regex("^([ \\t]*)([-*+]|\\d+[.)])([ \\t]+)((?:\\[[ xX]\\][ \\t]+)?)(.*)$")
        private val STANDALONE_IMAGE_REGEX = Regex("^ {0,3}(?:!\\[[^\\]]*\\]\\([^)]+\\)|\\[!\\[[^\\]]*\\]\\([^)]+\\)\\]\\([^)]+\\))\\s*$")
        private val HTML_BLOCK_TAG_REGEX = Regex("^</?([A-Za-z][A-Za-z0-9-]*)(?:\\s|>|/>)")
        private val YAML_KEY_LINE_REGEX = Regex("^[\"']?[A-Za-z0-9_.-]+[\"']?\\s*:(?:\\s.*)?$")
        private val HTML_BLOCK_TAGS = setOf(
            "address", "article", "aside", "blockquote", "details", "dialog", "div", "dl",
            "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4",
            "h5", "h6", "header", "hr", "main", "nav", "ol", "p", "pre", "section",
            "summary", "table", "ul",
        )
    }
}
