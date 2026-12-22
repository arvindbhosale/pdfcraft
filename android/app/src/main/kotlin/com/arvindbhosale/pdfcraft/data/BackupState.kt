package com.arvindbhosale.pdfcraft.data

/** What the backup screen shows. */
data class BackupState(
    val email: String? = null,
    val automatic: Boolean = true,
    val running: Boolean = false,
    /** Null until Drive has been asked. */
    val pending: Int? = null,
    val restorable: Int = 0,
)
