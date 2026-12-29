package io.github.jackwener.dsh.feature.conversation.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.Radius
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A call's own inputs in the card frame: with a result card the arguments live inside that card
 * (folded), so one outcome stays one card instead of a separate argument box stacked under it.
 */
@Composable
fun ToolArguments(args: JsonObject) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock).border(Hairline, c.borderL1, Radius.lg)
        .padding(horizontal = 14.dp, vertical = 8.dp)) {
        args.forEach { (k, v) ->
            val text = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
            KeyValue(k, if (text.length > 160) text.take(160) + "…" else text, mono = true)
        }
    }
}
