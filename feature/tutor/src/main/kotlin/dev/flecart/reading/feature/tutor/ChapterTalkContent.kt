package dev.flecart.reading.feature.tutor

import androidx.compose.ui.text.AnnotatedString
import dev.flecart.reading.ui.aiText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.feature.settings.AiStatusBanner
import dev.flecart.reading.model.ChatRole
import dev.flecart.reading.model.SkillMap
import dev.flecart.reading.ui.Brand

internal object TalkTags {
    const val LIST = "talk_list"
    const val TUTOR = "talk_tutor_bubble"
    const val LEARNER = "talk_learner_bubble"
    const val TYPING = "talk_typing"
    const val ERROR = "talk_error"
    const val RETRY = "talk_retry"
    const val INPUT = "talk_input"
    const val SEND = "talk_send"
    const val SKILLS = "talk_skills"
    const val SKILL_SHEET = "talk_skill_sheet"
    const val SKILL_CHANGE = "talk_skill_change"
    const val BACK = "talk_back"
    const val LOAD_ERROR = "talk_load_error"
    fun chip(i: Int) = "talk_chip_$i"
    fun skill(id: String) = "talk_skill_$id"
}

internal object TalkText {
    const val TITLE = "Chapter talk 聊聊这一章"
    const val SKILLS = "Skills"
    const val SKILL_TITLE = "Skill map 技能"
    const val PLACEHOLDER = "用中文回答…"
    const val RETRY = "Retry"
    const val TYPING = "老师在想…"
    /** Quick commands: label shown on the chip, text sent to the tutor. */
    val COMMANDS = listOf(
        "show progress / 进度" to "show progress / 进度",
        "harder / 难一点" to "harder / 难一点",
        "easier / 简单一点" to "easier / 简单一点",
        "just tell me / 直接告诉我" to "just tell me / 直接告诉我",
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChapterTalkContent(graph: AppGraph, bookId: Long, chapterIndex: Int, onBack: () -> Unit) {
    val vm: ChapterTalkViewModel = viewModel(
        key = "talk-${System.identityHashCode(graph)}-$bookId-$chapterIndex",
        factory = remember(graph, bookId, chapterIndex) { ChapterTalkViewModel.Factory(graph, bookId, chapterIndex) },
    )
    val ui by vm.ui.collectAsStateWithLifecycle()
    val leave = {
        vm.saveSession()
        onBack()
    }
    BackHandler(onBack = leave)
    var showSkills by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(TalkText.TITLE, style = MaterialTheme.typography.titleMedium)
                        if (ui.chapterTitle.isNotEmpty()) {
                            Text(ui.chapterTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = leave, modifier = Modifier.testTag(TalkTags.BACK)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { showSkills = true }, modifier = Modifier.testTag(TalkTags.SKILLS)) {
                        Text(TalkText.SKILLS)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            when {
                ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                ui.loadError != null -> Text(
                    ui.loadError!!,
                    Modifier.padding(24.dp).testTag(TalkTags.LOAD_ERROR),
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Conversation(ui, onSend = vm::send, onRetry = vm::retry, onCheckStatus = vm::checkStatus)
            }
        }
    }

    if (showSkills) {
        ModalBottomSheet(onDismissRequest = { showSkills = false }, sheetState = rememberModalBottomSheetState()) {
            SkillSheet(ui.skills)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Conversation(
    ui: ChapterTalkUi,
    onSend: (String) -> Boolean,
    onRetry: () -> Unit,
    onCheckStatus: () -> Unit,
) {
    if (ui.status != null && !ui.aiReady) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { AiStatusBanner(ui.status, onCheckStatus) }
    }
    val listState = rememberLazyListState()
    val itemCount = ui.bubbles.size + (if (ui.typing) 1 else 0) + (if (ui.error != null) 1 else 0)
    LaunchedEffect(itemCount) { if (itemCount > 0) listState.animateScrollToItem(itemCount - 1) }
    // Keep the bottom of a growing streamed reply in view.
    LaunchedEffect(ui.streamed.length) { if (ui.streamed.isNotEmpty()) listState.scrollToItem(itemCount - 1, Int.MAX_VALUE) }
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth().testTag(TalkTags.LIST),
        state = listState,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (ui.status == null) {
            item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        }
        itemsIndexed(ui.bubbles) { _, b -> ChatBubble(b) }
        if (ui.typing) item { TypingBubble(ui.streamed) }
        if (ui.error != null) item { ErrorBubble(ui.error, onRetry) }
    }
    ui.skillChange?.let { change ->
        SuggestionChip(
            onClick = {},
            label = { Text(change) },
            modifier = Modifier.padding(horizontal = 12.dp).testTag(TalkTags.SKILL_CHANGE),
        )
    }
    InputArea(enabled = ui.canSend, onSend = onSend)
}

@Composable
private fun ChatBubble(b: Bubble) {
    val tutor = b.role == ChatRole.ASSISTANT
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (tutor) Arrangement.Start else Arrangement.End) {
        Surface(
            color = if (tutor) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.primary,
            contentColor = if (tutor) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(
                topStart = 16.dp, topEnd = 16.dp,
                bottomStart = if (tutor) 4.dp else 16.dp, bottomEnd = if (tutor) 16.dp else 4.dp,
            ),
            modifier = Modifier.widthIn(max = 320.dp).semantics(mergeDescendants = true) {}.testTag(if (tutor) TalkTags.TUTOR else TalkTags.LEARNER),
        ) {
            Text(if (tutor) aiText(b.text) else AnnotatedString(b.text), Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun TypingBubble(streamed: String) {
    if (streamed.isNotEmpty()) {
        Box(Modifier.testTag(TalkTags.TYPING)) { ChatBubble(Bubble(ChatRole.ASSISTANT, streamed)) }
        return
    }
    Row(Modifier.fillMaxWidth()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.testTag(TalkTags.TYPING),
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Brand.Flame)
                Spacer(Modifier.width(8.dp))
                Text(TalkText.TYPING, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ErrorBubble(message: String, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 320.dp).semantics(mergeDescendants = true) {}.testTag(TalkTags.ERROR),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onRetry, modifier = Modifier.testTag(TalkTags.RETRY)) { Text(TalkText.RETRY) }
            }
        }
    }
}

@Composable
private fun InputArea(enabled: Boolean, onSend: (String) -> Boolean) {
    var text by rememberSaveable { mutableStateOf("") }
    val submit = { if (onSend(text)) text = "" }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(TalkText.PLACEHOLDER) },
                modifier = Modifier.weight(1f).testTag(TalkTags.INPUT),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, hintLocales = LocaleList("zh-CN")),
                keyboardActions = KeyboardActions(onSend = { submit() }),
            )
            IconButton(onClick = submit, enabled = enabled && text.isNotBlank(), modifier = Modifier.testTag(TalkTags.SEND)) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send",
                    tint = if (enabled && text.isNotBlank()) Brand.Flame else MaterialTheme.colorScheme.outline)
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TalkText.COMMANDS.forEachIndexed { i, (label, send) ->
                AssistChip(
                    onClick = { onSend(send) },
                    label = { Text(label) },
                    enabled = enabled,
                    modifier = Modifier.testTag(TalkTags.chip(i)),
                )
            }
        }
    }
}

@Composable
internal fun SkillSheet(map: SkillMap) {
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp).testTag(TalkTags.SKILL_SHEET),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(TalkText.SKILL_TITLE, style = MaterialTheme.typography.titleLarge)
        if (map.skills.isEmpty()) Text("No skills yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (s in map.skills) {
            Column(Modifier.testTag(TalkTags.skill(s.id))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${s.level}/5", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 1..5) {
                        Box(
                            Modifier.weight(1f).height(10.dp).clip(CircleShape)
                                .background(if (i <= s.level) Brand.Flame else MaterialTheme.colorScheme.surfaceContainerHighest),
                        )
                    }
                }
            }
        }
        Text("0 = not seen yet · 5 = automatic. Levels change only on evidence from your answers.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
