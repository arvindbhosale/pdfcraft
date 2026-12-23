package com.arvindbhosale.pdfcraft.backup

import com.arvindbhosale.pdfcraft.data.Document

/** A document in the app's Drive folder. `deleted` marks one that was deleted in the app. */
data class RemoteDocument(
    val fileId: String, val documentId: String, val name: String, val addedAt: Long, val size: Long, val md5: String, val pages: Int,
    val folder: String? = null, val tags: List<String> = emptyList(), val favourite: Boolean = false, val deleted: Boolean = false,
) {
    fun describes(document: Document) = name == document.name && folder == document.folder && tags == document.tags && favourite == document.favourite
}

/** What separates the phone from Drive. Nothing is ever deleted from Drive. */
data class BackupPlan(
    val upload: List<Document>,
    /** On Drive with other bytes than here: an upload that was damaged, or a file replaced in Drive. */
    val replace: List<Pair<Document, RemoteDocument>>,
    /** Renamed, or filed differently, since. */
    val describe: List<Pair<Document, RemoteDocument>>,
    /** Deleted here since: the files stay in Drive, marked so that no phone restores them. */
    val markDeleted: List<RemoteDocument>,
    val restore: List<RemoteDocument>,
    /** The ids of the documents that are on Drive as they are here. */
    val safe: Set<String>,
) {
    val pending get() = upload.size + replace.size + describe.size + markDeleted.size

    companion object {
        /** `local` is everything on the phone, the trash too: what is there waits, and is not restored a second time. */
        fun between(local: List<Document>, remote: List<RemoteDocument>, deleted: Set<String> = emptySet()): BackupPlan {
            // Two phones can have uploaded the same document at once; the first copy stands for both.
            val byId = remote.groupBy { it.documentId }.mapValues { it.value.first() }
            val here = local.mapTo(HashSet()) { it.id }
            val kept = local.filter { it.trashedAt == null }
            val (same, changed) = kept.mapNotNull { document -> byId[document.id]?.let { document to it } }.partition { (document, copy) -> document.md5 == copy.md5 }
            return BackupPlan(
                upload = kept.filter { it.id !in byId },
                replace = changed,
                describe = same.filter { (document, copy) -> !copy.describes(document) },
                markDeleted = remote.filter { it.documentId in deleted && it.documentId !in here && !it.deleted },
                restore = byId.values.filter { it.documentId !in here && it.documentId !in deleted && !it.deleted },
                safe = same.mapTo(HashSet()) { it.first.id },
            )
        }
    }
}
