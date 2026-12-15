package com.example.otaapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.min

/** Background tint (only ever a whisper over the light background) and a dark ink for the greeting. */
class FestiveColors(val tint: Color, val ink: Color, val tintTop: Color = tint)

val FestiveMotif.colors: FestiveColors
    get() = FestiveColors(Color(tint), Color(ink), Color(tintTop))

/**
 * Home's background: plain under the top bar, warming to the festival's tint towards the cat's floor.
 * [top] and [bottom] come from animated colours so a theme fades in and out.
 */
fun festiveBrush(plain: Color, top: Color, bottom: Color) = Brush.verticalGradient(0f to plain, 0.45f to top, 1f to bottom)

/** Today's date, which turns over at midnight while the screen stays open (checked each minute, cheap and sleep-proof). */
@Composable
fun rememberToday(): LocalDate {
    val today by produceState(LocalDate.now()) {
        while (true) {
            val now = LocalDateTime.now()
            val untilMidnight = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMillis()
            delay(min(untilMidnight + 200, 60_000L))
            value = LocalDate.now()
        }
    }
    return Festivals.debugToday ?: today
}

/** One quiet line above the Home cards: "✦ Merry Christmas ✦". */
@Composable
fun FestiveGreeting(festival: Festival, today: LocalDate, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.Center) {
        Text(
            "✦  ${festival.line(today)}  ✦",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp,
            color = festival.motif.colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
