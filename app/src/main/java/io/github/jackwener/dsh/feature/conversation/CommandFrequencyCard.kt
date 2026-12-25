package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.session.FrequencySummary

/**
 * F-34: command-usage frequency card. The same pure [io.github.jackwener.dsh.core.session.CommandFrequency]
 * aggregation feeds both the global sheet and the per-session UsageSheet, so frequency has one definition.
 * Only counts and command names are displayed — no arguments, no prompts, no results.
 */
@Composable
fun CommandFrequencyCard(summary: FrequencySummary, title: String, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    SettingsCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(c.business))
                Text(title, Modifier.padding(start = 8.dp).weight(1f), style = DshType.xs13m, color = c.labelPrimary)
                Text(stringResource(R.string.freq_card_total) + " ${summary.total}",
                    style = DshType.xxxs11, color = c.labelTertiary)
            }
            if (summary.isEmpty) {
                Text(stringResource(R.string.freq_card_empty), style = DshType.xxs12, color = c.labelTertiary)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FrequencyFigure(stringResource(R.string.freq_card_total), summary.total.toString(), Modifier.weight(1f))
                    FrequencyFigure(stringResource(R.string.freq_card_distinct), summary.distinct.toString(), Modifier.weight(1f))
                }
                val max = summary.top.firstOrNull()?.count ?: 1
                summary.top.forEachIndexed { index, row ->
                    val tint = barColor(index, c.business, c.kindTools, c.kindMessages, c.success, c.amber)
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(row.command, Modifier.weight(1f), style = DshType.mono11,
                                color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${row.count} · ${(row.ratio * 100).toInt()}%",
                                style = DshType.xxxs11m, color = c.labelSecondary)
                        }
                        Box(
                            Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                                .background(c.bgModule).border(Hairline, c.borderL1, RoundedCornerShape(3.dp))
                        ) {
                            Box(
                                Modifier.fillMaxWidth((row.count.toFloat() / max).coerceIn(0.04f, 1f))
                                    .height(6.dp).clip(RoundedCornerShape(3.dp)).background(tint)
                            )
                        }
                    }
                }
                Text(stringResource(R.string.freq_card_desc), style = DshType.xxxs11, color = c.labelCaption)
            }
        }
    }
}

@Composable
private fun FrequencyFigure(label: String, value: String, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Column(modifier.clip(Radius.md).background(c.bgModule).border(Hairline, c.borderL2, Radius.md)
        .padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = DshType.xxxs11, color = c.labelTertiary)
        Text(value, style = DshType.l20, color = c.labelPrimary)
    }
}

private fun barColor(index: Int, accent: Color, violet: Color, blue: Color, green: Color, amber: Color): Color =
    when (index % 5) {
        0 -> accent
        1 -> blue
        2 -> violet
        3 -> green
        else -> amber
    }
