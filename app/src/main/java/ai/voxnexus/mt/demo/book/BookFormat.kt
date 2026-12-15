package ai.voxnexus.mt.demo.book

enum class BookFormat(
    val id: String,
    val badgeLabel: String,
    val extension: String,
    val exportMimeType: String,
) {
    EPUB(
        id = "epub",
        badgeLabel = "EPUB",
        extension = "epub",
        exportMimeType = "application/epub+zip",
    ),
    MARKDOWN(
        id = "markdown",
        badgeLabel = "MD",
        extension = "md",
        exportMimeType = "text/markdown",
    ),
    TEXT(
        id = "txt",
        badgeLabel = "TXT",
        extension = "txt",
        exportMimeType = "text/plain",
    ),
}
