package com.example.otaapplication.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal val ListDetailMinWidth = 680.dp

@Composable
internal fun SplitListDetail(
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit
) {
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(2f), propagateMinConstraints = true) { list() }
        VerticalDivider()
        Box(Modifier.weight(3f), propagateMinConstraints = true) { detail() }
    }
}

@Composable
internal fun UnselectedDetail(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun <T> AdaptiveListDetail(
    selected: T?,
    itemKey: (T) -> Any?,
    emptyDetailText: String,
    label: String,
    content: @Composable (T?) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= ListDetailMinWidth) {
            SplitListDetail(
                list = { content(null) },
                detail = {
                    if (selected == null) UnselectedDetail(emptyDetailText)
                    else androidx.compose.runtime.key(itemKey(selected)) { content(selected) }
                }
            )
        } else {
            AnimatedContent(
                targetState = selected,
                transitionSpec = {
                    if (targetState != null) {
                        (slideInHorizontally(tween(280)) { it / 3 } + fadeIn(tween(220))) togetherWith fadeOut(tween(120))
                    } else {
                        fadeIn(tween(220)) togetherWith (slideOutHorizontally(tween(260)) { it / 3 } + fadeOut(tween(180)))
                    }
                },
                contentKey = { it?.let(itemKey) },
                label = label,
                content = { content(it) }
            )
        }
    }
}
