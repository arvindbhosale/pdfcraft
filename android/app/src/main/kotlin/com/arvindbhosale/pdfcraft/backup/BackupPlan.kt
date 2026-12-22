package com.arvindbhosale.pdfcraft.backup

import com.arvindbhosale.pdfcraft.data.Document

/** A document in the app's Drive folder. */
data class RemoteDocument(val fileId: String, val documentId: String, val name: String, val addedAt: Long, val size: Long, val md5: String, val pages: Int)

/** What separates the phone from Drive. Nothing is ever deleted from Drive. */
data class BackupPlan(
    val upload: List<Document>,
    /** On Drive with other bytes than here: an upload that was damaged, or a file replaced in Drive. */
    val replace: List<Pair<Document, RemoteDocument>>,
    val rename: List<Pair<Document, RemoteDocument>>,
    val restore: List<RemoteDocument>,
) {
    val pending get() = upload.size + replace.size + rename.size

    companion object {
        fun between(local: List<Document>, remote: List<RemoteDocument>): BackupPlan {
            // Two phones can have uploaded the same document at once; the first copy stands for both.
            val byId = remote.groupBy { it.documentId }.mapValues { it.value.first() }
            val here = local.mapTo(HashSet()) { it.id }
            val both = local.mapNotNull { document -> byId[document.id]?.let { document to it } }
            return BackupPlan(
                upload = local.filter { it.id !in byId },
                replace = both.filter { (document, copy) -> document.md5 != copy.md5 },
                rename = both.filter { (document, copy) -> document.md5 == copy.md5 && document.name != copy.name },
                restore = byId.values.filter { it.documentId !in here },
            )
        }
    }
}
