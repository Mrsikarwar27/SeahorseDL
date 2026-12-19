package com.seahorsedl.app.engine

data class SheetPreview(
    val url: String,
    val title: String,
    val thumbnailUrl: String?,
    val channel: String? = null,
    val durationSeconds: Long? = null,
    val host: String = ""
)

data class SheetUiState(
    val url: String,
    val preview: SheetPreview
)
