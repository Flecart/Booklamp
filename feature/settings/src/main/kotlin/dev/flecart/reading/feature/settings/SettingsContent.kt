package dev.flecart.reading.feature.settings

import dev.flecart.reading.ui.ReaderPrefs
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.ui.Brand
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val DEFAULT_MODEL = "claude-sonnet-5-5"
private const val DEFAULT_MAX_TOKENS = 1024
private const val MAX_TOKENS_LIMIT = 64_000

@Composable
internal fun SettingsContent(graph: AppGraph, onOpenVpn: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .testTag(Tags.LIST)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("设置 Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            AiSection(graph, onOpenVpn)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ReadingSection()
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            AboutSection()
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun AiSection(graph: AppGraph, onOpenVpn: () -> Unit) {
    val scope = rememberCoroutineScope()
    val configFlow = remember(graph) { graph.aiSettings.config() }
    val saved by configFlow.collectAsState(initial = null)

    var baseUrl by rememberSaveable { mutableStateOf("") }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var model by rememberSaveable { mutableStateOf(DEFAULT_MODEL) }
    var maxTokens by rememberSaveable { mutableStateOf(DEFAULT_MAX_TOKENS.toString()) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var justSaved by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AiStatus?>(null) }

    LaunchedEffect(graph) {
        if (!loaded) {
            configFlow.first()?.let { c ->
                baseUrl = c.baseUrl; model = c.model; maxTokens = c.maxTokens.toString()
            }
            loaded = true
        }
    }

    val hasSavedKey = saved?.apiKey?.isNotBlank() == true
    val tokens = maxTokens.trim().toIntOrNull()
    val tokensValid = tokens != null && tokens in 1..MAX_TOKENS_LIMIT
    val urlValid = baseUrl.trim().let { it.startsWith("http://") || it.startsWith("https://") }
    val keyValid = apiKey.isNotBlank() || hasSavedKey
    val canSave = urlValid && tokensValid && keyValid
    val s = saved
    val dirty = if (s == null) baseUrl.isNotBlank() || apiKey.isNotBlank()
    else baseUrl.trim() != s.baseUrl || model.trim() != s.model || maxTokens.trim() != s.maxTokens.toString() || apiKey.isNotBlank()

    SectionTitle("AI · AxonHub")
    Text(
        "The AI tutor talks to Claude through your AxonHub proxy.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = baseUrl, onValueChange = { baseUrl = it; justSaved = false },
        label = { Text("Base URL") },
        placeholder = { Text("http://<axonhub-host>:8090/anthropic") },
        singleLine = true,
        isError = baseUrl.isNotBlank() && !urlValid,
        supportingText = { if (baseUrl.isNotBlank() && !urlValid) Text("Must start with http:// or https://") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().testTag(Tags.BASE_URL),
    )
    OutlinedTextField(
        value = apiKey, onValueChange = { apiKey = it; justSaved = false },
        label = { Text("API key") },
        placeholder = { if (hasSavedKey) Text("•••• saved") },
        singleLine = true,
        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            TextButton(onClick = { showKey = !showKey }, modifier = Modifier.testTag(Tags.API_KEY_TOGGLE)) {
                Text(if (showKey) "Hide" else "Show")
            }
        },
        supportingText = {
            if (hasSavedKey) Text("•••• saved – leave empty to keep it", modifier = Modifier.testTag(Tags.KEY_SAVED))
            else Text("Sent to AxonHub as x-api-key")
        },
        modifier = Modifier.fillMaxWidth().testTag(Tags.API_KEY),
    )
    OutlinedTextField(
        value = model, onValueChange = { model = it; justSaved = false },
        label = { Text("Model") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(Tags.MODEL),
    )
    OutlinedTextField(
        value = maxTokens, onValueChange = { v -> maxTokens = v.filter { it.isDigit() }.take(6); justSaved = false },
        label = { Text("Max tokens") },
        singleLine = true,
        isError = !tokensValid,
        supportingText = { if (!tokensValid) Text("1 – $MAX_TOKENS_LIMIT") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().testTag(Tags.MAX_TOKENS),
    )

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            enabled = canSave,
            onClick = {
                val cfg = AiConfig(
                    baseUrl = baseUrl.trim(),
                    apiKey = apiKey.trim().ifEmpty { saved?.apiKey.orEmpty() },
                    model = model.trim().ifEmpty { DEFAULT_MODEL },
                    maxTokens = tokens ?: DEFAULT_MAX_TOKENS,
                )
                scope.launch {
                    graph.aiSettings.save(cfg)
                    apiKey = ""; showKey = false
                    baseUrl = cfg.baseUrl; model = cfg.model; maxTokens = cfg.maxTokens.toString()
                    justSaved = true
                }
            },
            modifier = Modifier.testTag(Tags.SAVE),
        ) { Text("Save") }
        OutlinedButton(
            enabled = !testing,
            onClick = {
                testing = true; result = null
                scope.launch {
                    result = try { graph.ai.status() } finally { testing = false }
                }
            },
            modifier = Modifier.testTag(Tags.TEST),
        ) { Text("Test connection") }
        if (testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
    if (justSaved && !dirty) {
        Text("Saved ✓", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(Tags.SAVED_NOTE))
    } else if (dirty && s != null) {
        Text("Unsaved changes – Test connection uses the saved settings.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(Tags.UNSAVED_NOTE))
    }

    result?.let { r ->
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(hintIcon(r.hint), contentDescription = r.hint.name, tint = hintColor(r.hint), modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(hintMessage(r), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(Tags.TEST_RESULT))
                }
                Text(
                    if (r.vpnActive) AiText.VPN_ACTIVE else AiText.VPN_INACTIVE,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 30.dp).testTag(Tags.TEST_VPN),
                )
            }
        }
    }

    Surface(color = Brand.Flame.copy(alpha = 0.12f), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(AiText.EXPLAINER, style = MaterialTheme.typography.bodyMedium, lineHeight = 1.5.em)
            OutlinedButton(onClick = onOpenVpn, modifier = Modifier.testTag(Tags.VPN_BUTTON)) { Text(AiText.OPEN_VPN) }
        }
    }
}

@Composable
private fun ReadingSection() {
    val context = LocalContext.current
    val initial = remember { ReaderPrefs.read(context) }
    var font by remember { mutableFloatStateOf(initial.fontSp.toFloat()) }
    var pinyin by remember { mutableStateOf(initial.pinyinUnknown) }

    SectionTitle("Reading · 阅读")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Default font size", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text("${font.roundToInt()} sp", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(Tags.FONT_VALUE))
    }
    Slider(
        value = font,
        onValueChange = { font = it.roundToInt().toFloat() },
        onValueChangeFinished = { ReaderPrefs.setFontSp(context, font.roundToInt()) },
        valueRange = ReaderPrefs.MIN_FONT_SP.toFloat()..ReaderPrefs.MAX_FONT_SP.toFloat(),
        steps = ReaderPrefs.MAX_FONT_SP - ReaderPrefs.MIN_FONT_SP - 1,
        modifier = Modifier.testTag(Tags.FONT_SLIDER),
    )
    Text("她坐在酒楼大堂，目送那人远去。", fontSize = font.roundToInt().sp, lineHeight = 1.7.em)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Pinyin over unknown words · 生词注音", style = MaterialTheme.typography.bodyLarge)
            Text("Default for new books; you can change it in the reader.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = pinyin,
            onCheckedChange = { pinyin = it; ReaderPrefs.setPinyinUnknown(context, it) },
            modifier = Modifier.testTag(Tags.PINYIN_SWITCH),
        )
    }
}

internal fun appVersion(context: Context): String = try {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    else @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, 0)
    info.versionName ?: "dev"
} catch (_: PackageManager.NameNotFoundException) {
    "dev"
}

private data class Attribution(val name: String, val detail: String, val license: String)

private val attributions = listOf(
    Attribution("CC-CEDICT", "Chinese–English dictionary, MDBG export (mdbg.net). The bundled dictionary is shared under the same license.", "CC BY-SA 4.0"),
    Attribution("complete-hsk-vocabulary", "drkameleon/complete-hsk-vocabulary – HSK 3.0 (2021) levels", "MIT"),
    Attribution("jieba dict.txt", "fxsjy/jieba – word frequency ranks", "MIT"),
    Attribution("FSRS", "open-spaced-repetition – Free Spaced Repetition Scheduler", "MIT"),
)

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val version = remember { appVersion(context) }
    SectionTitle("About · 关于")
    Row(verticalAlignment = Alignment.Bottom) {
        Text("书灯", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text("Shudeng", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 3.dp))
    }
    Text("A lamp for reading Chinese novels – tap a word, keep it, see it again.",
        style = MaterialTheme.typography.bodyMedium, lineHeight = 1.5.em)
    Text("Version $version", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(Tags.VERSION))
    Spacer(Modifier.height(4.dp))
    Text("Data & credits", style = MaterialTheme.typography.labelLarge)
    attributions.forEach { a ->
        Column(Modifier.fillMaxWidth()) {
            Text("${a.name} · ${a.license}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(a.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 1.4.em)
        }
    }
}
