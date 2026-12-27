package ru.whisperrig.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.whisperrig.ui.theme.MonoTextStyle

sealed interface MarkdownBlock {
    data class Heading(val text: String, val level: Int) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class Bullets(val items: List<String>) : MarkdownBlock
    data class Code(val text: String) : MarkdownBlock
}

private val linkRe = Regex("\\[([^\\]]+)]\\(([^)\\s]+)\\)")

internal fun plainInline(text: String): String =
    text.replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .replace(linkRe) { match -> "${match.groupValues[1]} (${match.groupValues[2]})" }
        .trim()

internal fun parseMarkdownBlocks(text: String): List<MarkdownBlock> {
    val lines = text.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0
    val heading = Regex("^(#{1,6})\\s+(.+)$")
    val bullet = Regex("^\\s*[-*]\\s+(.+)$")
    val ordered = Regex("^\\s*\\d+[.)]\\s+(.+)$")
    while (index < lines.size) {
        val line = lines[index]
        if (line.isBlank()) {
            index += 1
            continue
        }
        if (line.trimStart().startsWith("```")) {
            val code = mutableListOf<String>()
            index += 1
            while (index < lines.size && !lines[index].trimStart().startsWith("```")) {
                code.add(lines[index])
                index += 1
            }
            if (index < lines.size) index += 1
            blocks.add(MarkdownBlock.Code(code.joinToString("\n")))
            continue
        }
        val headingMatch = heading.matchEntire(line)
        if (headingMatch != null) {
            blocks.add(
                MarkdownBlock.Heading(
                    plainInline(headingMatch.groupValues[2]),
                    headingMatch.groupValues[1].length,
                ),
            )
            index += 1
            continue
        }
        if (bullet.matches(line) || ordered.matches(line)) {
            val items = mutableListOf<String>()
            while (index < lines.size) {
                val bulletMatch = bullet.matchEntire(lines[index])
                val orderedMatch = ordered.matchEntire(lines[index])
                val item = bulletMatch?.groupValues?.get(1) ?: orderedMatch?.groupValues?.get(1) ?: break
                items.add(plainInline(item))
                index += 1
            }
            blocks.add(MarkdownBlock.Bullets(items))
            continue
        }
        if (line.trimStart().startsWith(">")) {
            val quote = mutableListOf<String>()
            while (index < lines.size && lines[index].trimStart().startsWith(">")) {
                quote.add(lines[index].trimStart().removePrefix(">").trim())
                index += 1
            }
            blocks.add(MarkdownBlock.Paragraph(plainInline(quote.joinToString(" "))))
            continue
        }
        if (Regex("^\\s*(---+|\\*\\*\\*+)\\s*$").matches(line)) {
            index += 1
            continue
        }
        val paragraph = mutableListOf(line.trim())
        index += 1
        while (index < lines.size) {
            val next = lines[index]
            if (
                next.isBlank() ||
                next.trimStart().startsWith("```") ||
                heading.matches(next) ||
                bullet.matches(next) ||
                ordered.matches(next) ||
                next.trimStart().startsWith(">") ||
                Regex("^\\s*(---+|\\*\\*\\*+)\\s*$").matches(next)
            ) {
                break
            }
            paragraph.add(next.trim())
            index += 1
        }
        blocks.add(MarkdownBlock.Paragraph(plainInline(paragraph.joinToString(" "))))
    }
    return blocks
}

@Composable
fun AgentsMarkdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    SelectionContainer {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.Heading -> Text(
                        text = block.text,
                        style = if (block.level <= 2) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    is MarkdownBlock.Paragraph -> Text(
                        text = block.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 22.sp,
                    )
                    is MarkdownBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.items.forEach { item ->
                            Text(
                                text = "• $item",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 22.sp,
                            )
                        }
                    }
                    is MarkdownBlock.Code -> Text(
                        text = block.text,
                        style = MonoTextStyle.copy(
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(10.dp),
                    )
                }
            }
        }
    }
}
