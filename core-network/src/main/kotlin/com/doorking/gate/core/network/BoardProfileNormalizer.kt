package com.doorking.gate.core.network

data class BoardProfile(
    val boardModel: String?,
    val boardRevision: String?,
    val memPlus: String?,
)

fun normalizeBoardProfile(
    boardModel: String?,
    boardRevision: String?,
    memPlus: String?,
): BoardProfile {
    val model = boardModel?.trim()?.ifEmpty { null }
    return BoardProfile(
        boardModel = model,
        boardRevision = if (model == null) null else boardRevision?.trim()?.ifEmpty { null },
        memPlus = memPlus?.trim()?.uppercase()?.takeIf { it == "Y" || it == "N" },
    )
}
