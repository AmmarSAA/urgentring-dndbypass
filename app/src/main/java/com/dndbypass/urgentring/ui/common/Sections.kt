package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/** `.section-label`: titleSmall in primary, marked as a heading for TalkBack. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, count: Int? = null) {
    val label = if (count != null) "$text · $count" else text
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

/**
 * `.list`: rows on surfaceContainerLow with 16dp corners. Put [ListDivider] between rows.
 */
@Composable
fun SectionList(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
        content = content,
    )
}

/** 1dp outlineVariant divider between rows of a [SectionList]. */
@Composable
fun ListDivider() {
    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

@Preview(name = "Sections light")
@Preview(name = "Sections dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SectionsPreview() {
    UrgentRingTheme {
        Column(Modifier.padding(16.dp)) {
            SectionLabel("Features", count = 2)
            SectionList {
                UrListItem(headline = "Caller rules", supporting = "Who can ring through")
                ListDivider()
                UrListItem(headline = "Location sharing")
            }
        }
    }
}
