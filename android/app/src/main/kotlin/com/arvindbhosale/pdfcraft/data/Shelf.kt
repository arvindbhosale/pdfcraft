package com.arvindbhosale.pdfcraft.data

enum class SortOrder { Newest, Oldest, Name, Largest }

/** Which part of the library is on screen. `everywhere` shows documents in folders beside the others. */
data class Shelf(
    val folder: String? = null, val trash: Boolean = false, val favourites: Boolean = false, val tag: String? = null, val search: String = "", val everywhere: Boolean = false,
) {
    /** Folders are shown, and documents in them are not. */
    val isTop get() = !everywhere && folder == null && !trash && !favourites && tag == null && search.isBlank()

    /** Search, favourites and tags look into every folder, unless one is open. */
    fun pick(documents: List<Document>, order: SortOrder): List<Document> {
        val words = search.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val found = documents.filter { document ->
            (document.trashedAt != null) == trash &&
                (folder == null || document.folder == folder) &&
                (!isTop || document.folder == null) &&
                (!favourites || document.favourite) &&
                (tag == null || tag in document.tags) &&
                words.all { word -> document.name.contains(word, ignoreCase = true) || document.tags.any { it.contains(word, ignoreCase = true) } }
        }
        return when (order) {
            SortOrder.Newest -> found.sortedByDescending { it.addedAt }
            SortOrder.Oldest -> found.sortedBy { it.addedAt }
            SortOrder.Name -> found.sortedWith(compareBy(Library.BY_NAME) { it.name })
            SortOrder.Largest -> found.sortedByDescending { it.size }
        }
    }
}
