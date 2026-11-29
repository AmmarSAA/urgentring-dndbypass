package com.dndbypass.urgentring.ui.common

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.ui.theme.UrgentRingTheme

/**
 * Static placeholder block. Use only where a ViewModel already exposes a loading or
 * initial-null state; never invent one.
 */
@Composable
fun SkeletonBox(width: Dp?, height: Dp, shape: Shape = MaterialTheme.shapes.small) {
    Box(
        modifier = Modifier
            .then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
            .height(height)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

/** [count] placeholder list rows inside a [SectionList]; announced once as "Loading". */
@Composable
fun SkeletonListRows(count: Int = 4) {
    val loading = stringResource(R.string.common_loading)
    SectionList(Modifier.semantics { contentDescription = loading }) {
        repeat(count) { index ->
            if (index > 0) ListDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SkeletonBox(width = 40.dp, height = 40.dp, shape = CircleShape)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkeletonBox(width = 160.dp, height = 14.dp)
                    SkeletonBox(width = 100.dp, height = 12.dp)
                }
            }
        }
    }
}

@Preview(name = "Skeleton light")
@Preview(name = "Skeleton dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SkeletonPreview() {
    UrgentRingTheme { Box(Modifier.padding(16.dp)) { SkeletonListRows(3) } }
}
