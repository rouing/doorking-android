package com.doorking.gate.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.doorking.gate.feature.gates.CompactDropdown

private val BOARD_MEM_PLUS_OPTIONS = listOf(null to "Not set", "Y" to "On", "N" to "Off")

@Composable
internal fun BoardProfileFields(
    boardModel: String?,
    boardRevision: String?,
    memPlus: String?,
    availableBoardModels: List<String>,
    boardRevisions: List<String>,
    supportsMemPlus: Boolean,
    enabled: Boolean,
    onBoardModelChange: (String?) -> Unit,
    onBoardRevisionChange: (String?) -> Unit,
    onMemPlusChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
    fieldSpacing: Dp = 12.dp,
) {
    if (availableBoardModels.isEmpty() && !supportsMemPlus) return

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(fieldSpacing),
    ) {
        if (availableBoardModels.isNotEmpty()) {
            val modelChoices = listOf("Not set") + availableBoardModels
            CompactDropdown(
                label = "Board model",
                value = boardModel ?: "Not set",
                options = modelChoices,
                onSelect = { selected ->
                    onBoardModelChange(selected.takeIf { it != "Not set" })
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            if (boardModel != null && boardRevisions.isNotEmpty()) {
                val revOptions = listOf(null to "Unknown") + boardRevisions.map { rev ->
                    rev to if (rev == "Z") "Z or higher" else rev
                }
                CompactDropdown(
                    label = "Board revision",
                    value = revOptions.firstOrNull { it.first == boardRevision }?.second ?: "Unknown",
                    options = revOptions.map { it.second },
                    onSelect = { selectedLabel ->
                        onBoardRevisionChange(revOptions.firstOrNull { it.second == selectedLabel }?.first)
                    },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (supportsMemPlus) {
            CompactDropdown(
                label = "MemPLUS",
                value = BOARD_MEM_PLUS_OPTIONS.firstOrNull { it.first == memPlus }?.second ?: "Not set",
                options = BOARD_MEM_PLUS_OPTIONS.map { it.second },
                onSelect = { selectedLabel ->
                    onMemPlusChange(BOARD_MEM_PLUS_OPTIONS.firstOrNull { it.second == selectedLabel }?.first)
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
