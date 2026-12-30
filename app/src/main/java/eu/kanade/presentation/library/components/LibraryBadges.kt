package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Cloud
import mihon.icons.materialsymbols.rounded.Folder
import mihon.icons.materialsymbols.rounded.Laptop
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.theme.LocalIsOneUi9

@Composable
internal fun DownloadsBadge(count: Int) {
    if (count > 0) {
        Badge(
            text = "$count",
            color = MaterialTheme.colorScheme.tertiary,
            textColor = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

/**
 * Chapters the server holds. Shown next to the download badge rather than
 * merged with it: the two answer different questions, and a series that is
 * entirely on the server and entirely off the device is the normal state once
 * eviction is on.
 *
 * The inverse surface pair rather than an accent role, because the accents are
 * taken. Mihon pins the unread badge to `secondary` and the downloaded badge to
 * `tertiary`, and most themes then set `primary` to the same value as
 * `secondary`, so reaching for primary would have reproduced the clash this is
 * fixing. `tertiaryContainer` is no better -- Nord sets it equal to `tertiary`.
 * The inverse pair is defined with guaranteed contrast in every theme, dynamic
 * colour included, and is neutral rather than a third competing accent.
 *
 * Monochrome and Yin Yang are two-tone by design and cannot give three distinct
 * badge colours; there the cloud icon is what tells this badge apart, which is
 * why it carries one and the other two do not.
 */
@Composable
internal fun RemoteBadge(count: Int) {
    if (count > 0) {
        Badge(
            text = "$count",
            imageVector = MaterialSymbols.Rounded.Cloud,
            color = MaterialTheme.colorScheme.inverseSurface,
            textColor = MaterialTheme.colorScheme.inverseOnSurface,
            iconColor = MaterialTheme.colorScheme.inverseOnSurface,
        )
    }
}

/**
 * Chapters a linked computer holds for this profile. The same neutral pair as [RemoteBadge], told
 * apart from it by the laptop icon: these can only be read while that computer is on.
 */
@Composable
internal fun DeviceBadge(count: Int) {
    if (count > 0) {
        Badge(
            text = "$count",
            imageVector = MaterialSymbols.Rounded.Laptop,
            color = MaterialTheme.colorScheme.inverseSurface,
            textColor = MaterialTheme.colorScheme.inverseOnSurface,
            iconColor = MaterialTheme.colorScheme.inverseOnSurface,
        )
    }
}

@Composable
internal fun UnreadBadge(count: Long) {
    if (count > 0) {
        if (LocalIsOneUi9.current) {
            OneUi9UnreadPill(count = count)
        } else {
            Badge(text = "$count")
        }
    }
}

@Composable
internal fun OneUi9UnreadPill(count: Long) {
    if (count <= 0L) return
    Text(
        text = "$count",
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        color = MaterialTheme.colorScheme.onPrimary,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFeatureSettings = "tnum",
        ),
    )
}

@Composable
internal fun OneUi9DownloadedDot() {
    Box(
        modifier = Modifier
            .padding(2.dp)
            .size(9.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.tertiary)
            .border(1.5.dp, Color(0x88000000), CircleShape),
    )
}

@Composable
internal fun EbookFormatBadge(format: String?) {
    val label = format?.uppercase()?.takeIf { it.isNotBlank() } ?: "BOOK"
    val isOneUi9 = LocalIsOneUi9.current
    Badge(
        text = label,
        color = if (isOneUi9) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        textColor = if (isOneUi9) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
        shape = if (isOneUi9) CircleShape else MaterialTheme.shapes.extraSmall,
    )
}

@Composable
internal fun EbookProgressBadge(progressPercent: Int) {
    if (progressPercent <= 0) return
    val isOneUi9 = LocalIsOneUi9.current
    Badge(
        text = "${progressPercent.coerceIn(0, 100)}%",
        color = if (isOneUi9) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondary
        },
        textColor = if (isOneUi9) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSecondary
        },
        shape = if (isOneUi9) CircleShape else MaterialTheme.shapes.extraSmall,
    )
}

@Composable
internal fun LanguageBadge(
    isLocal: Boolean,
    sourceLanguage: String,
) {
    if (isLocal) {
        Badge(
            imageVector = MaterialSymbols.Rounded.Folder,
            color = MaterialTheme.colorScheme.tertiary,
            iconColor = MaterialTheme.colorScheme.onTertiary,
        )
    } else if (sourceLanguage.isNotEmpty()) {
        Badge(
            text = sourceLanguage.uppercase(),
            color = MaterialTheme.colorScheme.tertiary,
            textColor = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

@PreviewLightDark
@Composable
private fun BadgePreview() {
    TachiyomiPreviewTheme {
        Column {
            DownloadsBadge(count = 10)
            RemoteBadge(count = 10)
            UnreadBadge(count = 10)
            EbookFormatBadge(format = "epub")
            EbookProgressBadge(progressPercent = 42)
            LanguageBadge(isLocal = true, sourceLanguage = "EN")
            LanguageBadge(isLocal = false, sourceLanguage = "EN")
        }
    }
}
