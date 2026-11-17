package com.wortart.app.ui.rules

import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.itemsIndexed
import com.wortart.app.ui.components.AppIcon
import com.wortart.app.ui.components.LocalShowBengali
import com.wortart.app.ui.components.noBn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wortart.app.domain.rules.RuleBlock
import com.wortart.app.domain.rules.RuleExample
import com.wortart.app.domain.rules.lessons.Lesson
import com.wortart.app.domain.rules.lessons.LessonBlock
import com.wortart.app.domain.rules.lessons.lessonEmoji
import com.wortart.app.domain.rules.lessons.parseHexColor
import com.wortart.app.domain.rules.lessons.toChoiceQuestion
import com.wortart.app.ui.components.ChoiceQuestionView
import com.wortart.app.ui.components.EmptyState
import com.wortart.app.ui.components.LevelBadge
import com.wortart.app.ui.components.LevelFilterRow
import com.wortart.app.ui.components.LoadingState
import com.wortart.app.ui.theme.WortArtColors
import com.wortart.app.ui.theme.WortArtFonts

/**
 * The "Lessons" part of the Rules tab: grammar lessons in English and Bengali with a level
 * filter. Each lesson opens to explanations, tables, examples, tips, common mistakes and a
 * one-question quiz. Stateless apart from the open lesson.
 */
@Composable
fun LessonsContent(
    state: LessonsUiState,
    onSelectLevel: (String?) -> Unit,
    onAnswerQuiz: (key: String, option: String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state.status) {
        LessonsStatus.LOADING -> LoadingState(
            modifier = modifier.fillMaxSize(),
            message = "Loading lessons…",
        )

        LessonsStatus.ERROR -> EmptyState(
            title = state.error ?: "Could not load the lessons.",
            actionLabel = "Try again",
            onAction = onRetry,
            modifier = modifier.fillMaxSize(),
        )

        LessonsStatus.READY -> LessonsList(
            state = state,
            onSelectLevel = onSelectLevel,
            onAnswerQuiz = onAnswerQuiz,
            modifier = modifier,
        )
    }
}

@Composable
private fun LessonsList(
    state: LessonsUiState,
    onSelectLevel: (String?) -> Unit,
    onAnswerQuiz: (String, String) -> Unit,
    modifier: Modifier,
) {
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }

    // der / die / das colors from the lessons file.
    val genderColors = remember(state.file) {
        state.file?.genderColors.orEmpty()
            .mapNotNull { (article, hex) -> parseHexColor(hex)?.let { article to Color(it) } }
            .toMap()
    }
    val lessons = state.lessons

    CompositionLocalProvider(LocalGenderColors provides genderColors) {
        Column(modifier = modifier.fillMaxSize()) {
            LevelFilterRow(
                selected = state.level,
                onSelect = onSelectLevel,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )

            if (lessons.isEmpty()) {
                Text(
                    text = "No lessons for this level yet.",
                    color = WortArtColors.TextSecondary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            } else {
                // An open lesson is split into several list items, so only the parts on screen are
                // built while scrolling (one huge item made the list stutter).
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    lessons.forEach { lesson ->
                        val expanded = expandedId == lesson.id
                        item(key = lesson.id) {
                            Box(modifier = Modifier.padding(bottom = if (expanded) 0.dp else 12.dp)) {
                                LessonHeader(
                                    lesson = lesson,
                                    expanded = expanded,
                                    onToggle = { expandedId = if (expanded) null else lesson.id },
                                )
                            }
                        }
                        if (expanded) {
                            item(key = "${lesson.id}:summary") {
                                LessonBodyItem(isLast = lesson.blocks.isEmpty() && lesson.quiz.isEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(text = lesson.summary.en, color = WortArtColors.TextSecondary, fontSize = 15.sp)
                                        if (LocalShowBengali.current) {
                                            Text(text = lesson.summary.bn, color = WortArtColors.GoldLight, fontSize = 15.sp)
                                        }
                                    }
                                }
                            }
                            itemsIndexed(lesson.blocks, key = { index, _ -> "${lesson.id}:b$index" }) { index, block ->
                                LessonBodyItem(isLast = index == lesson.blocks.lastIndex && lesson.quiz.isEmpty()) {
                                    LessonBlockView(block)
                                }
                            }
                            itemsIndexed(lesson.quiz, key = { index, _ -> "${lesson.id}:q$index" }) { index, quiz ->
                                val key = "${lesson.id}:$index"
                                val question = remember(key) { quiz.toChoiceQuestion() }
                                LessonBodyItem(isLast = index == lesson.quiz.lastIndex) {
                                    if (question != null) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                text = "Quick check",
                                                color = WortArtColors.TextPrimary,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            ChoiceQuestionView(
                                                question = question,
                                                selected = state.answers[key],
                                                onSelect = { option -> onAnswerQuiz(key, option) },
                                            )
                                        }
                                    }
                                }
                            }
                            item(key = "${lesson.id}:gap") { Spacer(Modifier.height(12.dp)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LessonHeader(
    lesson: Lesson,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = if (expanded) 0.dp else 20.dp,
        bottomEnd = if (expanded) 0.dp else 20.dp,
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "lessonChevron",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(WortArtColors.Surface)
            .border(
                width = 1.dp,
                color = WortArtColors.Gold.copy(alpha = if (expanded) 0.5f else 0.25f),
                shape = shape,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse" else "Expand",
                    onClick = onToggle,
                )
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(WortArtColors.Gold.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    name = lesson.title.de.substringBefore(':'),
                    emoji = lessonEmoji(lesson.icon),
                    size = 28.dp,
                )
            }
            Spacer(Modifier.size(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = lesson.title.de,
                    color = WortArtColors.TextPrimary,
                    fontSize = 18.sp,
                    fontFamily = WortArtFonts.Serif,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${lesson.title.en} · ${lesson.title.bn}".noBn(),
                    color = WortArtColors.TextSecondary,
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.size(8.dp))
            LevelBadge(lesson.level)
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = WortArtColors.Gold,
                modifier = Modifier.rotate(chevronRotation),
            )
        }

    }
}

/** One slice of an open lesson, drawn so the slices together look like one card. */
@Composable
private fun LessonBodyItem(isLast: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val shape = if (isLast) RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp) else RectangleShape
    val line = WortArtColors.Gold.copy(alpha = 0.5f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(WortArtColors.Surface)
            .drawBehind {
                val width = 1.dp.toPx()
                drawLine(line, Offset(width / 2, 0f), Offset(width / 2, size.height), width)
                drawLine(line, Offset(size.width - width / 2, 0f), Offset(size.width - width / 2, size.height), width)
                if (isLast) {
                    drawLine(line, Offset(0f, size.height - width / 2), Offset(size.width, size.height - width / 2), width)
                }
            }
            .padding(start = 16.dp, end = 16.dp, top = 7.dp, bottom = if (isLast) 16.dp else 7.dp),
        content = content,
    )
}

@Composable
private fun LessonBlockView(block: LessonBlock) {
    when (block) {
        is LessonBlock.Text -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.title?.let { title ->
                Text(
                    text = title,
                    color = WortArtColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(text = block.en, color = WortArtColors.TextSecondary, fontSize = 15.sp, lineHeight = 22.sp)
            if (LocalShowBengali.current) Text(text = block.bn, color = WortArtColors.GoldLight, fontSize = 15.sp, lineHeight = 22.sp)
        }

        is LessonBlock.Table -> RuleTableView(
            RuleBlock.Table(
                title = block.caption?.let { "${it.en} · ${it.bn}".noBn() },
                headers = block.headers,
                rows = block.rows,
            ),
        )

        is LessonBlock.Examples -> ExampleListView(
            RuleBlock.ExampleList(
                title = null,
                examples = block.items.map { RuleExample(it.de, it.en, it.bn, it.mark) },
            ),
        )

        is LessonBlock.Tip -> Callout(label = "Tip", accent = WortArtColors.Gold) {
            Text(text = block.en, color = WortArtColors.TextPrimary, fontSize = 14.sp)
            if (LocalShowBengali.current) Text(text = block.bn, color = WortArtColors.GoldLight, fontSize = 14.sp)
        }

        is LessonBlock.Mistake -> Callout(label = "Common mistake", accent = WortArtColors.Wrong) {
            Text(
                text = "✗  ${block.wrong}",
                color = WortArtColors.Wrong,
                fontSize = 15.sp,
                textDecoration = TextDecoration.LineThrough,
            )
            Text(text = "✓  ${block.right}", color = WortArtColors.Correct, fontSize = 15.sp)
            Text(text = block.en, color = WortArtColors.TextSecondary, fontSize = 14.sp)
            if (LocalShowBengali.current) Text(text = block.bn, color = WortArtColors.GoldLight, fontSize = 14.sp)
        }
    }
}

/** A tinted box with a small label, used for tips and common mistakes. */
@Composable
private fun Callout(label: String, accent: Color, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.4f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )
        content()
    }
}
