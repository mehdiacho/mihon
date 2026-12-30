package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tachiyomi.presentation.core.theme.LocalIsOneUi9

@Composable
fun PreferenceGroupHeader(title: String, highlighted: Boolean = false) {
    val isOneUi9 = LocalIsOneUi9.current
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .highlightBackground(highlighted)
            .padding(
                bottom = 8.dp,
                top = if (isOneUi9) 12.dp else 14.dp,
            ),
    ) {
        Text(
            text = title,
            color = if (isOneUi9) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.secondary
            },
            modifier = Modifier.padding(
                horizontal = if (isOneUi9) 24.dp else PrefsHorizontalPadding,
            ),
            style = if (isOneUi9) {
                MaterialTheme.typography.labelMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            } else {
                MaterialTheme.typography.bodyMedium
            },
        )
    }
}
