package org.beuke.localreader

/** The available import surfaces are closed over named values rather than arbitrary strings. */
internal enum class ReaderImportMode { CHOOSE, TEXT, URL, WIKIPEDIA }

private const val MAX_EDITABLE_CHARS = 50_000
private const val MAX_URL_CHARS = 4096

/**
 * Immutable UI-only import draft. URL and text inputs cannot accidentally enable each other's
 * submission, and large text is kept out of the editable text field and saved-instance Bundle.
 */
internal data class ReaderImportDraft(
    val mode: ReaderImportMode? = null,
    val title: String = "",
    val text: String = "",
    val url: String = "",
) {
    val largeText: String? get() = text.takeIf { mode == ReaderImportMode.TEXT && it.length > MAX_EDITABLE_CHARS }

    val editable: String
        get() = when (mode) {
            ReaderImportMode.TEXT -> if (largeText == null) text else ""
            ReaderImportMode.URL -> url
            else -> ""
        }

    val canSubmit: Boolean
        get() = when (mode) {
            ReaderImportMode.TEXT -> text.length <= ReadingPlan.MAX_TEXT && text.isNotBlank()
            ReaderImportMode.URL -> url.length <= MAX_URL_CHARS && url.isNotBlank()
            else -> false
        }

    /** Accept only an input for the open editor and leave the old value intact on rejection. */
    fun edit(value: String): ReaderDraftEdit = when (mode) {
        ReaderImportMode.TEXT -> if (value.length > ReadingPlan.MAX_TEXT)
            ReaderDraftEdit(this, "Text exceeds the two-million-character limit")
        else ReaderDraftEdit(copy(text = value))
        ReaderImportMode.URL -> if (value.length > MAX_URL_CHARS)
            ReaderDraftEdit(this, "URL too long")
        else ReaderDraftEdit(copy(url = value))
        else -> ReaderDraftEdit(this)
    }

    /** A shared item starts a fresh draft, preventing its title or URL from inheriting old text. */
    companion object {
        fun fromShared(value: String, allowUrlImport: Boolean): ReaderImportDraft {
            val link = if (allowUrlImport && value.length <= MAX_EDITABLE_CHARS) sharedArticleUrl(value) else null
            return if (link != null) ReaderImportDraft(mode = ReaderImportMode.URL, url = link)
            else ReaderImportDraft(mode = ReaderImportMode.TEXT, text = value)
        }
    }
}

/** Validation returns new state and a UI error without mutating the rejected draft. */
internal data class ReaderDraftEdit(val draft: ReaderImportDraft, val error: String? = null)
