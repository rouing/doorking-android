package com.doorking.gate.feature.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.LogoSettingsRequest
import com.doorking.gate.core.network.LogoUploadRequest
import com.doorking.gate.core.ui.components.BrandSurface
import com.doorking.gate.core.ui.components.GateBrandTitle
import com.doorking.gate.core.ui.components.GateBrandingState
import com.doorking.gate.core.ui.components.PillTone
import com.doorking.gate.core.ui.components.StatusPill
import com.doorking.gate.core.ui.components.resolveDirectSignInContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

private const val MAX_GATE_LOGO_DIMENSION_PX = 256
private const val MAX_GATE_LOGO_BYTES = 512 * 1024
private const val MAX_GATE_BANNER_WIDTH_PX = 1024
private const val MAX_GATE_BANNER_HEIGHT_PX = 256
private const val MAX_GATE_BANNER_BYTES = 1024 * 1024
private val LOGO_SLUG_RE = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

internal enum class GateBrandingSlot(
    val apiValue: String,
    val label: String,
    val maxWidthPx: Int,
    val maxHeightPx: Int,
    val maxBytes: Int,
) {
    ICON(
        apiValue = "icon",
        label = "Icon",
        maxWidthPx = MAX_GATE_LOGO_DIMENSION_PX,
        maxHeightPx = MAX_GATE_LOGO_DIMENSION_PX,
        maxBytes = MAX_GATE_LOGO_BYTES,
    ),
    ICON_DARK(
        apiValue = "icon_dark",
        label = "Dark-mode icon",
        maxWidthPx = MAX_GATE_LOGO_DIMENSION_PX,
        maxHeightPx = MAX_GATE_LOGO_DIMENSION_PX,
        maxBytes = MAX_GATE_LOGO_BYTES,
    ),
    BANNER(
        apiValue = "banner",
        label = "Banner",
        maxWidthPx = MAX_GATE_BANNER_WIDTH_PX,
        maxHeightPx = MAX_GATE_BANNER_HEIGHT_PX,
        maxBytes = MAX_GATE_BANNER_BYTES,
    ),
    BANNER_DARK(
        apiValue = "banner_dark",
        label = "Dark-mode banner",
        maxWidthPx = MAX_GATE_BANNER_WIDTH_PX,
        maxHeightPx = MAX_GATE_BANNER_HEIGHT_PX,
        maxBytes = MAX_GATE_BANNER_BYTES,
    ),
}

private data class EncodedGateLogo(
    val base64Data: String,
    val contentType: String,
    val sizeBytes: Int,
)

internal fun computeLogoInSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    targetMaxDim: Int = MAX_GATE_LOGO_DIMENSION_PX * 2,
): Int {
    if (srcWidth <= 0 || srcHeight <= 0) return 1
    var sample = 1
    while ((srcWidth / (sample * 2)) >= targetMaxDim && (srcHeight / (sample * 2)) >= targetMaxDim) {
        sample *= 2
    }
    return sample
}

internal fun computeScaledBrandDimensions(
    srcWidth: Int,
    srcHeight: Int,
    maxWidth: Int,
    maxHeight: Int,
): Pair<Int, Int> {
    if (srcWidth <= 0 || srcHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) {
        return maxOf(srcWidth, 1) to maxOf(srcHeight, 1)
    }
    if (srcWidth <= maxWidth && srcHeight <= maxHeight) {
        return srcWidth to srcHeight
    }
    val scale = minOf(
        maxWidth.toFloat() / srcWidth.toFloat(),
        maxHeight.toFloat() / srcHeight.toFloat(),
    )
    val dstW = (srcWidth * scale).roundToInt().coerceIn(1, maxWidth)
    val dstH = (srcHeight * scale).roundToInt().coerceIn(1, maxHeight)
    return dstW to dstH
}

private fun encodeGateLogoPngBase64(
    context: Context,
    uri: Uri,
    slot: GateBrandingSlot = GateBrandingSlot.ICON,
): Result<EncodedGateLogo> = runCatchingNonFatal {
    // ImageDecoder applies EXIF orientation automatically and scales directly during decode (minSdk >= 34).
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val scaled = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val srcW = info.size.width
        val srcH = info.size.height
        if (srcW <= 0 || srcH <= 0) {
            error("Selected file is not a supported image.")
        }
        val (dstW, dstH) = computeScaledBrandDimensions(
            srcWidth = srcW,
            srcHeight = srcH,
            maxWidth = slot.maxWidthPx,
            maxHeight = slot.maxHeightPx,
        )
        if (dstW != srcW || dstH != srcH) {
            decoder.setTargetSize(dstW, dstH)
        }
    }

    val pngBytes = try {
        ByteArrayOutputStream().use { out ->
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                error("Failed to encode image as PNG.")
            }
            out.toByteArray()
        }
    } finally {
        scaled.recycle()
    }

    if (pngBytes.size > slot.maxBytes) {
        val maxKb = slot.maxBytes / 1024
        val limitLabel = if (maxKb >= 1024) "${maxKb / 1024} MB" else "$maxKb KB"
        error("Processed PNG exceeds $limitLabel (${pngBytes.size / 1024} KB). Choose a simpler image.")
    }

    EncodedGateLogo(
        base64Data = Base64.encodeToString(pngBytes, Base64.NO_WRAP),
        contentType = "image/png",
        sizeBytes = pngBytes.size,
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GateBrandingSectionContent(
    gatePhone: String,
    api: DoorkingApi,
    siteName: String,
    serverUrl: String,
    branding: GateBrandingState,
    verifiedCustomDomain: String?,
    hubOrigin: String?,
    verifiedGateCount: Int,
    onBrandingUpdated: (GateBrandingState) -> Unit,
    onError: (String?) -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var draftMode by remember(gatePhone, branding.logoMode) {
        mutableStateOf(branding.logoMode.ifBlank { "with_name" })
    }
    var draftSlug by remember(gatePhone, branding.logoSlug) {
        mutableStateOf(branding.logoSlug.orEmpty())
    }
    var previewSurface by remember(gatePhone) { mutableStateOf(BrandSurface.COMPACT) }
    var showIconDark by remember(gatePhone) { mutableStateOf(!branding.logoDarkUrl.isNullOrBlank()) }
    var showBannerDark by remember(gatePhone) { mutableStateOf(!branding.bannerDarkUrl.isNullOrBlank()) }
    LaunchedEffect(branding.logoDarkUrl) {
        if (!branding.logoDarkUrl.isNullOrBlank()) showIconDark = true
    }
    LaunchedEffect(branding.bannerDarkUrl) {
        if (!branding.bannerDarkUrl.isNullOrBlank()) showBannerDark = true
    }

    var pendingUploadSlot by remember { mutableStateOf<GateBrandingSlot?>(null) }
    var uploadingSlot by remember { mutableStateOf<GateBrandingSlot?>(null) }
    var removingSlot by remember { mutableStateOf<GateBrandingSlot?>(null) }
    var confirmRemoveSlot by remember { mutableStateOf<GateBrandingSlot?>(null) }
    var confirmRemoveDisablesDarkToggle by remember { mutableStateOf(false) }
    var savingSettings by remember { mutableStateOf(false) }

    val busy = uploadingSlot != null || removingSlot != null || savingSettings
    val trimmedSlug = draftSlug.trim().lowercase()
    val slugValid = trimmedSlug.isEmpty() || LOGO_SLUG_RE.matches(trimmedSlug)
    val savedMode = branding.logoMode.ifBlank { "with_name" }
    val savedSlug = branding.logoSlug.orEmpty()

    val directCtx = remember(verifiedCustomDomain, hubOrigin, serverUrl, verifiedGateCount, trimmedSlug, slugValid) {
        resolveDirectSignInContext(
            customDomain = verifiedCustomDomain,
            hubOrigin = hubOrigin,
            fallbackServerUrl = serverUrl,
            verifiedGateCount = verifiedGateCount,
            slug = if (slugValid) trimmedSlug else null,
        )
    }
    val settingsDirty = draftMode != savedMode || (!directCtx.hideHubSlug && trimmedSlug != savedSlug)
    val canSaveSettings = !busy && settingsDirty && (directCtx.hideHubSlug || slugValid)

    val pickLogoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val slot = pendingUploadSlot
        pendingUploadSlot = null
        if (uri == null || slot == null) return@rememberLauncherForActivityResult
        scope.launch {
            uploadingSlot = slot
            onError(null)
            try {
                runCatchingNonFatal {
                    val encoded = withContext(Dispatchers.IO) {
                        encodeGateLogoPngBase64(context, uri, slot).getOrThrow()
                    }
                    val res = api.uploadGateLogo(
                        gatePhone,
                        LogoUploadRequest(
                            data = encoded.base64Data,
                            contentType = encoded.contentType,
                            slot = slot.apiValue,
                            logoMode = draftMode,
                            slug = if (!directCtx.hideHubSlug && slugValid) trimmedSlug else null,
                        ),
                    )
                    if (!res.isSuccessful) {
                        error(
                            parseSystemApiError(
                                res.errorBody()?.string(),
                                res.code(),
                                "${slot.label} upload failed",
                            ),
                        )
                    }
                    res.body() ?: error("Empty response from branding upload")
                }
                    .onSuccess { body ->
                        onBrandingUpdated(
                            GateBrandingState(
                                logoUrl = body.logoUrl,
                                logoDarkUrl = body.logoDarkUrl,
                                bannerUrl = body.bannerUrl,
                                bannerDarkUrl = body.bannerDarkUrl,
                                logoMode = body.logoMode.ifBlank { draftMode },
                                logoSlug = body.logoSlug,
                            ),
                        )
                        if (slot == GateBrandingSlot.BANNER || slot == GateBrandingSlot.BANNER_DARK) {
                            previewSurface = BrandSurface.HERO
                        }
                        onMessage("${slot.label} updated.")
                    }
                    .onFailure { err ->
                        onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                    }
            } finally {
                uploadingSlot = null
            }
        }
    }

    fun launchPicker(slot: GateBrandingSlot) {
        pendingUploadSlot = slot
        pickLogoLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    fun copyUrl(label: String, url: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, url))
        onMessage("Copied $label.")
    }

    confirmRemoveSlot?.let { targetSlot ->
        val isDarkToggleRemoval = confirmRemoveDisablesDarkToggle
        AlertDialog(
            onDismissRequest = {
                if (removingSlot == null) {
                    confirmRemoveSlot = null
                    confirmRemoveDisablesDarkToggle = false
                }
            },
            title = { Text("Remove ${targetSlot.label.lowercase()}?") },
            text = {
                Text(
                    when {
                        isDarkToggleRemoval && targetSlot == GateBrandingSlot.ICON_DARK ->
                            "Turning off the separate dark-mode variant will delete the uploaded dark-mode icon. Dark mode will fall back to the default icon."
                        isDarkToggleRemoval && targetSlot == GateBrandingSlot.BANNER_DARK ->
                            "Turning off the separate dark-mode variant will delete the uploaded dark-mode banner. Dark mode will fall back to the default banner."
                        targetSlot == GateBrandingSlot.ICON_DARK ->
                            "Dark mode will fall back to the default icon."
                        targetSlot == GateBrandingSlot.BANNER_DARK ->
                            "Dark mode will fall back to the default banner."
                        targetSlot == GateBrandingSlot.BANNER ->
                            "Wide surfaces such as the sign-in screen will fall back to the icon or gate name."
                        else ->
                            "Compact headers and gate cards will fall back to the banner (if set) or gate name."
                    },
                )
            },
            confirmButton = {
                Button(
                    enabled = removingSlot == null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmRemoveSlot = null
                        confirmRemoveDisablesDarkToggle = false
                        scope.launch {
                            removingSlot = targetSlot
                            onError(null)
                            try {
                                runCatchingNonFatal {
                                    val res = api.deleteGateLogo(gatePhone, slot = targetSlot.apiValue)
                                    if (!res.isSuccessful) {
                                        error(
                                            parseSystemApiError(
                                                res.errorBody()?.string(),
                                                res.code(),
                                                "Failed to remove ${targetSlot.label.lowercase()}",
                                            ),
                                        )
                                    }
                                    res.body()
                                }
                                    .onSuccess { body ->
                                        val nextBranding = if (body != null) {
                                            GateBrandingState(
                                                logoUrl = body.logoUrl,
                                                logoDarkUrl = body.logoDarkUrl,
                                                bannerUrl = body.bannerUrl,
                                                bannerDarkUrl = body.bannerDarkUrl,
                                                logoMode = body.logoMode.ifBlank { draftMode },
                                                logoSlug = body.logoSlug,
                                            )
                                        } else {
                                            when (targetSlot) {
                                                GateBrandingSlot.ICON -> branding.copy(logoUrl = null)
                                                GateBrandingSlot.ICON_DARK -> branding.copy(logoDarkUrl = null)
                                                GateBrandingSlot.BANNER -> branding.copy(bannerUrl = null)
                                                GateBrandingSlot.BANNER_DARK -> branding.copy(bannerDarkUrl = null)
                                            }
                                        }
                                        onBrandingUpdated(nextBranding)
                                        if (targetSlot == GateBrandingSlot.ICON_DARK && nextBranding.logoDarkUrl.isNullOrBlank()) {
                                            showIconDark = false
                                        }
                                        if (targetSlot == GateBrandingSlot.BANNER_DARK && nextBranding.bannerDarkUrl.isNullOrBlank()) {
                                            showBannerDark = false
                                        }
                                        onMessage("${targetSlot.label} removed.")
                                    }
                                    .onFailure { err ->
                                        onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                                    }
                            } finally {
                                removingSlot = null
                            }
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(
                    enabled = removingSlot == null,
                    onClick = {
                        confirmRemoveSlot = null
                        confirmRemoveDisablesDarkToggle = false
                    },
                ) { Text("Cancel") }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Dual Light & Dark live preview
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Live preview",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow {
                SegmentedButton(
                    selected = previewSurface == BrandSurface.COMPACT,
                    onClick = { previewSurface = BrandSurface.COMPACT },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text("Header") }
                SegmentedButton(
                    selected = previewSurface == BrandSurface.HERO,
                    onClick = { previewSurface = BrandSurface.HERO },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text("Sign-In") }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.medium,
            color = Color(0xFFF8FAFC),
            contentColor = Color(0xFF0F172A),
            border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Light mode",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF475569),
                )
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = if (previewSurface == BrandSurface.HERO) Alignment.Center else Alignment.CenterStart,
                ) {
                    GateBrandTitle(
                        siteName = siteName,
                        serverUrl = serverUrl,
                        logoUrl = branding.logoUrl,
                        logoDarkUrl = branding.logoDarkUrl,
                        bannerUrl = branding.bannerUrl,
                        bannerDarkUrl = branding.bannerDarkUrl,
                        logoMode = draftMode,
                        surface = previewSurface,
                        forceDark = false,
                        maxHeight = if (previewSurface == BrandSurface.HERO) 44.dp else 32.dp,
                        maxWidth = if (previewSurface == BrandSurface.HERO) 200.dp else 150.dp,
                        textStyle = if (previewSurface == BrandSurface.HERO) {
                            MaterialTheme.typography.headlineSmall
                        } else {
                            MaterialTheme.typography.titleLarge
                        },
                    )
                }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.medium,
            color = Color(0xFF121418),
            contentColor = Color(0xFFE2E8F0),
            border = BorderStroke(1.dp, Color(0xFF2D333B)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Dark mode",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF94A3B8),
                )
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = if (previewSurface == BrandSurface.HERO) Alignment.Center else Alignment.CenterStart,
                ) {
                    GateBrandTitle(
                        siteName = siteName,
                        serverUrl = serverUrl,
                        logoUrl = branding.logoUrl,
                        logoDarkUrl = branding.logoDarkUrl,
                        bannerUrl = branding.bannerUrl,
                        bannerDarkUrl = branding.bannerDarkUrl,
                        logoMode = draftMode,
                        surface = previewSurface,
                        forceDark = true,
                        maxHeight = if (previewSurface == BrandSurface.HERO) 44.dp else 32.dp,
                        maxWidth = if (previewSurface == BrandSurface.HERO) 200.dp else 150.dp,
                        textStyle = if (previewSurface == BrandSurface.HERO) {
                            MaterialTheme.typography.headlineSmall
                        } else {
                            MaterialTheme.typography.titleLarge
                        },
                    )
                }
            }
        }

        // Compact Icon slot (light/default + opt-in dark variant)
        BrandingAssetSlotCard(
            title = "Compact Icon",
            description = "Shown alongside the gate name in top bars and the gate picker. Resized on-device to fit 256×256 PNG (max 512 KB).",
            primarySlot = GateBrandingSlot.ICON,
            darkSlot = GateBrandingSlot.ICON_DARK,
            hasPrimary = !branding.logoUrl.isNullOrBlank(),
            hasDark = !branding.logoDarkUrl.isNullOrBlank(),
            showDarkVariant = showIconDark,
            busy = busy,
            uploadingSlot = uploadingSlot,
            removingSlot = removingSlot,
            onUpload = ::launchPicker,
            onRequestRemove = { slot ->
                confirmRemoveDisablesDarkToggle = false
                confirmRemoveSlot = slot
            },
            onToggleDarkVariant = { checked ->
                if (checked) {
                    showIconDark = true
                } else if (!branding.logoDarkUrl.isNullOrBlank()) {
                    confirmRemoveDisablesDarkToggle = true
                    confirmRemoveSlot = GateBrandingSlot.ICON_DARK
                } else {
                    showIconDark = false
                }
            },
        )

        // Wide Banner slot (light/default + opt-in dark variant)
        BrandingAssetSlotCard(
            title = "Wide Banner",
            description = "Shown on the sign-in screen, in headers when replacing the gate name, or when no icon is uploaded. Resized on-device to fit 1024×256 PNG (max 1 MB).",
            primarySlot = GateBrandingSlot.BANNER,
            darkSlot = GateBrandingSlot.BANNER_DARK,
            hasPrimary = !branding.bannerUrl.isNullOrBlank(),
            hasDark = !branding.bannerDarkUrl.isNullOrBlank(),
            showDarkVariant = showBannerDark,
            busy = busy,
            uploadingSlot = uploadingSlot,
            removingSlot = removingSlot,
            onUpload = ::launchPicker,
            onRequestRemove = { slot ->
                confirmRemoveDisablesDarkToggle = false
                confirmRemoveSlot = slot
            },
            onToggleDarkVariant = { checked ->
                if (checked) {
                    showBannerDark = true
                } else if (!branding.bannerDarkUrl.isNullOrBlank()) {
                    confirmRemoveDisablesDarkToggle = true
                    confirmRemoveSlot = GateBrandingSlot.BANNER_DARK
                } else {
                    showBannerDark = false
                }
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Replace gate name in header", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "Use the scaled wide banner (or icon if no banner is uploaded) in headers without the gate name text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = draftMode == "replace_name",
                enabled = !busy,
                onCheckedChange = { checked ->
                    draftMode = if (checked) "replace_name" else "with_name"
                },
            )
        }

        // Direct sign-in links: verified custom domain + conditional hub slug
        if (directCtx.customDomainWebUrl != null) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Direct Sign-In URL (Custom Domain)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CopyableBrandUrlRow(
                        label = "Web sign-in URL",
                        url = directCtx.customDomainWebUrl,
                        onCopy = { copyUrl("custom domain sign-in URL", directCtx.customDomainWebUrl) },
                    )
                    directCtx.customDomainOpenAppUrl?.let { openAppUrl ->
                        CopyableBrandUrlRow(
                            label = "Open-app link",
                            url = openAppUrl,
                            onCopy = { copyUrl("custom domain open-app link", openAppUrl) },
                        )
                    }
                }
            }
        }

        if (!directCtx.hideHubSlug) {
            OutlinedTextField(
                value = draftSlug,
                onValueChange = { raw ->
                    draftSlug = raw.lowercase()
                        .filter { it in 'a'..'z' || it in '0'..'9' || it == '-' }
                        .take(64)
                },
                label = { Text("Direct sign-in URL slug (optional)") },
                placeholder = { Text("e.g. oak-ridge") },
                singleLine = true,
                enabled = !busy,
                isError = !slugValid,
                trailingIcon = directCtx.hubSlugWebUrl?.let { shareLink ->
                    {
                        IconButton(
                            onClick = { copyUrl("branded sign-in link", shareLink) },
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy branded sign-in link")
                        }
                    }
                },
                supportingText = {
                    Text(
                        when {
                            !slugValid -> "Must start and end with a letter or number (max 64 characters)."
                            directCtx.hubSlugWebUrl != null -> "Hub sign-in URL: ${directCtx.hubSlugWebUrl}"
                            trimmedSlug.isNotEmpty() && directCtx.hubBaseOrigin == null ->
                                "Hub origin is not configured; slug URL preview unavailable."
                            else -> "Lowercase letters, numbers, and hyphens (max 64 characters)."
                        },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )

            directCtx.hubSlugOpenAppUrl?.let { openAppUrl ->
                CopyableBrandUrlRow(
                    label = "Hub open-app link",
                    url = openAppUrl,
                    onCopy = { copyUrl("open-app link", openAppUrl) },
                )
            }
        }

        Button(
            enabled = canSaveSettings,
            onClick = {
                scope.launch {
                    savingSettings = true
                    onError(null)
                    try {
                        runCatchingNonFatal {
                            val res = api.updateGateLogoSettings(
                                gatePhone,
                                LogoSettingsRequest(
                                    logoMode = draftMode,
                                    slug = if (directCtx.hideHubSlug) null else trimmedSlug,
                                ),
                            )
                            if (!res.isSuccessful) {
                                error(
                                    parseSystemApiError(
                                        res.errorBody()?.string(),
                                        res.code(),
                                        "Save branding settings failed",
                                    ),
                                )
                            }
                            res.body() ?: error("Empty response saving branding settings")
                        }
                            .onSuccess { body ->
                                onBrandingUpdated(
                                    GateBrandingState(
                                        logoUrl = body.logoUrl ?: branding.logoUrl,
                                        logoDarkUrl = body.logoDarkUrl ?: branding.logoDarkUrl,
                                        bannerUrl = body.bannerUrl ?: branding.bannerUrl,
                                        bannerDarkUrl = body.bannerDarkUrl ?: branding.bannerDarkUrl,
                                        logoMode = body.logoMode.ifBlank { draftMode },
                                        logoSlug = body.logoSlug,
                                    ),
                                )
                                onMessage("Branding settings saved.")
                            }
                            .onFailure { err ->
                                onError(err.message ?: ApiClientFactory.parseErrorMessage(err))
                            }
                    } finally {
                        savingSettings = false
                    }
                }
            },
        ) {
            if (savingSettings) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Saving…")
            } else {
                Text("Save Settings")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrandingAssetSlotCard(
    title: String,
    description: String,
    primarySlot: GateBrandingSlot,
    darkSlot: GateBrandingSlot,
    hasPrimary: Boolean,
    hasDark: Boolean,
    showDarkVariant: Boolean,
    busy: Boolean,
    uploadingSlot: GateBrandingSlot?,
    removingSlot: GateBrandingSlot?,
    onUpload: (GateBrandingSlot) -> Unit,
    onRequestRemove: (GateBrandingSlot) -> Unit,
    onToggleDarkVariant: (Boolean) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                StatusPill(
                    text = if (hasPrimary) "Uploaded" else "Not set",
                    tone = if (hasPrimary) PillTone.Success else PillTone.Neutral,
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    enabled = !busy,
                    onClick = { onUpload(primarySlot) },
                ) {
                    if (uploadingSlot == primarySlot) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Uploading…")
                    } else {
                        Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (hasPrimary) "Replace ${primarySlot.label}" else "Upload ${primarySlot.label}")
                    }
                }

                if (hasPrimary) {
                    OutlinedButton(
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        onClick = { onRequestRemove(primarySlot) },
                    ) {
                        if (removingSlot == primarySlot) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Removing…")
                        } else {
                            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Remove")
                        }
                    }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Separate dark-mode variant", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (hasDark) {
                            "Custom dark-mode artwork active."
                        } else {
                            "Optional light-colored artwork for dark themes."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = showDarkVariant,
                    enabled = !busy,
                    onCheckedChange = onToggleDarkVariant,
                )
            }

            if (showDarkVariant) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = { onUpload(darkSlot) },
                    ) {
                        if (uploadingSlot == darkSlot) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Uploading…")
                        } else {
                            Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (hasDark) "Replace ${darkSlot.label}" else "Upload ${darkSlot.label}")
                        }
                    }

                    if (hasDark) {
                        OutlinedButton(
                            enabled = !busy,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                            onClick = { onRequestRemove(darkSlot) },
                        ) {
                            if (removingSlot == darkSlot) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Removing…")
                            } else {
                                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CopyableBrandUrlRow(
    label: String,
    url: String,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
        IconButton(onClick = onCopy) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy $label")
        }
    }
}
