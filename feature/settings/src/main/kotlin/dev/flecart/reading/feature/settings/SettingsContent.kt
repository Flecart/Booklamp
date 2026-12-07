package dev.flecart.reading.feature.settings

import dev.flecart.reading.data.repo.AiProfiles
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import dev.flecart.reading.ui.ReaderPrefs
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.flecart.reading.data.repo.AiStatus
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.NetworkHint
import dev.flecart.reading.model.AiConfig
import dev.flecart.reading.ui.Brand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal const val DEFAULT_BASE_URL = "https://axon.home.arpa/anthropic"
internal const val EMULATOR_BASE_URL = "http://10.0.2.2:8090/anthropic"
internal const val ANTHROPIC_BASE_URL = "https://api.anthropic.com"
internal const val DEFAULT_MODEL = "claude-sonnet-5-5"
private const val DEFAULT_MAX_TOKENS = 1024
private const val MAX_TOKENS_LIMIT = 64_000

@Composable
internal fun SettingsContent(graph: AppGraph, onOpenVpn: () -> Unit, onRedoPlacement: () -> Unit = {}, modifier: Modifier = Modifier) {
    val snackbar = remember { SnackbarHostState() }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
      Box(Modifier.fillMaxSize()) {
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
            LearningDataSection(graph, onRedoPlacement, snackbar)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            AboutSection()
            Spacer(Modifier.height(24.dp))
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
      }
    }
}

/** A first guess for a new profile's name, from its URL. */
internal fun suggestedProfileName(baseUrl: String): String = when {
    "anthropic.com" in baseUrl -> "Anthropic API"
    "axon" in baseUrl -> "AxonHub"
    "10.0.2.2" in baseUrl -> "Emulator"
    else -> baseUrl.substringAfter("://").substringBefore('/').substringBefore(':').ifBlank { "Profile" }
}

@Composable
private fun ProfileNameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Profile name 配置名称") },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it.replace("\n", "").take(40) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(Tags.PROFILE_NAME),
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }, modifier = Modifier.testTag(Tags.PROFILE_NAME_OK)) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun AiSection(graph: AppGraph, onOpenVpn: () -> Unit) {
    val scope = rememberCoroutineScope()
    val configFlow = remember(graph) { graph.aiSettings.config() }
    val saved by configFlow.collectAsState(initial = null)
    val profiles by remember(graph) { graph.aiSettings.profiles() }.collectAsState(initial = AiProfiles())
    var naming by remember { mutableStateOf(false) }

    // Prefilled with the usual AxonHub address; replaced by the saved config once it loads.
    var baseUrl by rememberSaveable { mutableStateOf(DEFAULT_BASE_URL) }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var model by rememberSaveable { mutableStateOf(DEFAULT_MODEL) }
    var maxTokens by rememberSaveable { mutableStateOf(DEFAULT_MAX_TOKENS.toString()) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var justSaved by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AiStatus?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(graph) {
        if (!loaded) {
            try {
                configFlow.first()?.let { c ->
                    baseUrl = c.baseUrl; model = c.model; maxTokens = c.maxTokens.toString()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saveError = "Couldn't load saved settings: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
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
    /** The config as currently typed: a blank key field means "keep the saved key". */
    fun formConfig() = AiConfig(
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim().ifEmpty { saved?.apiKey.orEmpty() },
        model = model.trim().ifEmpty { DEFAULT_MODEL },
        maxTokens = tokens ?: DEFAULT_MAX_TOKENS,
    )

    /** Puts [c] in the form (after switching profile); the key field stays empty: the saved key is kept. */
    fun fill(c: AiConfig?) {
        if (c == null) return
        baseUrl = c.baseUrl; model = c.model; maxTokens = c.maxTokens.toString()
        apiKey = ""; showKey = false; justSaved = false; result = null; testError = null
    }

    SectionTitle("AI · Claude")
    Text(
        "The AI tutor talks to Claude: through your AxonHub proxy (over VPN) or with an Anthropic API key. " +
            "Save each setup as a profile to switch between them.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (profiles.names.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag(Tags.PROFILES),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            profiles.names.forEach { name ->
                FilterChip(
                    selected = name == profiles.active,
                    onClick = {
                        scope.launch {
                            graph.aiSettings.activate(name)
                            fill(graph.aiSettings.config().first())
                        }
                    },
                    label = { Text(name) },
                    modifier = Modifier.testTag(Tags.profile(name)),
                )
            }
        }
    }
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
    Row {
        TextButton(
            onClick = { baseUrl = ANTHROPIC_BASE_URL; justSaved = false },
            modifier = Modifier.testTag(Tags.ANTHROPIC_URL),
        ) { Text("Anthropic API", style = MaterialTheme.typography.labelMedium) }
        TextButton(
            onClick = { baseUrl = EMULATOR_BASE_URL; justSaved = false },
            modifier = Modifier.testTag(Tags.EMULATOR_URL),
        ) { Text("Emulator dev URL", style = MaterialTheme.typography.labelMedium) }
    }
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
            else Text("Sent as x-api-key")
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
                val cfg = formConfig()
                saveError = null
                scope.launch {
                    try {
                        graph.aiSettings.save(cfg)
                        apiKey = ""; showKey = false
                        baseUrl = cfg.baseUrl; model = cfg.model; maxTokens = cfg.maxTokens.toString()
                        justSaved = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        justSaved = false
                        saveError = "Couldn't save: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
                    }
                }
            },
            modifier = Modifier.testTag(Tags.SAVE),
        ) { Text("Save") }
        OutlinedButton(
            enabled = !testing,
            onClick = {
                val cfg = formConfig()
                testing = true; result = null; testError = null
                scope.launch {
                    try {
                        result = graph.ai.status(cfg)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        testError = "${AiText.OTHER_ERROR}: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
                    } finally {
                        testing = false
                    }
                }
            },
            modifier = Modifier.testTag(Tags.TEST),
        ) { Text("Test connection") }
        if (testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = canSave, onClick = { naming = true }, modifier = Modifier.testTag(Tags.SAVE_PROFILE)) {
            Text("Save as profile 存为配置")
        }
        profiles.active?.let { active ->
            TextButton(
                onClick = { scope.launch { graph.aiSettings.deleteProfile(active) } },
                modifier = Modifier.testTag(Tags.DELETE_PROFILE),
            ) { Text("Delete “$active”", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (naming) {
        ProfileNameDialog(
            initial = profiles.active ?: suggestedProfileName(baseUrl),
            onDismiss = { naming = false },
            onSave = { name ->
                naming = false
                val cfg = formConfig()
                scope.launch {
                    try {
                        graph.aiSettings.saveProfile(name, cfg)
                        fill(cfg)
                        justSaved = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        saveError = "Couldn't save: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
                    }
                }
            },
        )
    }
    if (justSaved) {
        Text("Saved ✓", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(Tags.SAVED_NOTE))
    }
    saveError?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag(Tags.SAVE_ERROR))
    }
    testError?.let {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(hintIcon(NetworkHint.OTHER_ERROR), contentDescription = null, tint = hintColor(NetworkHint.OTHER_ERROR), modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(Tags.TEST_RESULT))
            }
        }
    }

    result?.let { r ->
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(hintIcon(r.hint), contentDescription = null, tint = hintColor(r.hint), modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(settingsHintMessage(r), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(Tags.TEST_RESULT))
                }
                hintDetail(r)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 30.dp).testTag(Tags.TEST_DETAIL))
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
    val scope = rememberCoroutineScope()
    // SharedPreferences' first read hits the disk: load off the main thread, and only show the controls once
    // loaded so a late load can never overwrite a change the user already made.
    val initial by produceState<ReaderPrefs.Values?>(null) { value = withContext(Dispatchers.IO) { ReaderPrefs.read(context) } }

    SectionTitle("Reading · 阅读")
    val loaded = initial
    if (loaded == null) {
        Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    } else {
        ReadingControls(loaded,
            onFont = { sp -> scope.launch(Dispatchers.IO) { ReaderPrefs.setFontSp(context, sp) } },
            onPinyin = { on -> scope.launch(Dispatchers.IO) { ReaderPrefs.setPinyinUnknown(context, on) } })
    }
}

@Composable
private fun ReadingControls(initial: ReaderPrefs.Values, onFont: (Int) -> Unit, onPinyin: (Boolean) -> Unit) {
    var font by remember { mutableFloatStateOf(initial.fontSp.toFloat()) }
    var pinyin by remember { mutableStateOf(initial.pinyinUnknown) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Default font size", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text("${font.roundToInt()} sp", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(Tags.FONT_VALUE))
    }
    Slider(
        value = font,
        onValueChange = { font = it.roundToInt().toFloat() },
        onValueChangeFinished = { onFont(font.roundToInt()) },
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
            onCheckedChange = { pinyin = it; onPinyin(it) },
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

/** A third-party work the app ships or derives from; [url] is shown as a tappable link. */
private data class Attribution(val name: String, val detail: String, val license: String, val url: String)

/** Required credits for the bundled data (see NOTICE). CC BY-SA 4.0 requires naming CC-CEDICT/MDBG and linking the license. */
private val attributions = listOf(
    Attribution("CC-CEDICT", "Chinese–English dictionary by MDBG. The bundled dictionary is derived from it and shared under the same license.",
        "CC BY-SA 4.0", "https://www.mdbg.net/chinese/dictionary?page=cc-cedict"),
    Attribution("complete-hsk-vocabulary", "drkameleon/complete-hsk-vocabulary – HSK 3.0 (2021) levels", "MIT",
        "https://github.com/drkameleon/complete-hsk-vocabulary"),
    Attribution("jieba dict.txt", "fxsjy/jieba – word frequency ranks", "MIT", "https://github.com/fxsjy/jieba"),
    Attribution("chinese-xinhua idiom.json", "pwxcoo/chinese-xinhua – 成语 list", "MIT", "https://github.com/pwxcoo/chinese-xinhua"),
    Attribution("FSRS", "open-spaced-repetition/py-fsrs – Free Spaced Repetition Scheduler (ported)", "MIT",
        "https://github.com/open-spaced-repetition/py-fsrs"),
)

private const val CC_BY_SA_URL = "https://creativecommons.org/licenses/by-sa/4.0/"
private const val APACHE_URL = "https://www.apache.org/licenses/LICENSE-2.0"

/** [label] as a link to [url], in the theme's primary colour. */
@Composable
private fun linkText(label: String, url: String): AnnotatedString {
    val style = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return buildAnnotatedString { withLink(LinkAnnotation.Url(url, style)) { append(label) } }
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val version by produceState("…") { value = withContext(Dispatchers.IO) { appVersion(context) } }
    SectionTitle("About & licenses · 关于")
    Row(verticalAlignment = Alignment.Bottom) {
        Text("书灯", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text("Shudeng", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 3.dp))
    }
    Text("A lamp for reading Chinese novels – tap a word, keep it, see it again.",
        style = MaterialTheme.typography.bodyMedium, lineHeight = 1.5.em)
    Text("Version $version", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(Tags.VERSION))
    Text("Source code · Apache License 2.0", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    Text(linkText("apache.org/licenses/LICENSE-2.0", APACHE_URL), style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(4.dp))
    Text("Data & credits", style = MaterialTheme.typography.labelLarge)
    attributions.forEach { a ->
        Column(Modifier.fillMaxWidth()) {
            Text("${a.name} · ${a.license}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(a.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 1.4.em)
            Text(linkText(a.url.removePrefix("https://").removePrefix("www."), a.url), style = MaterialTheme.typography.bodySmall)
        }
    }
    Text(linkText("CC BY-SA 4.0 license text", CC_BY_SA_URL), style = MaterialTheme.typography.bodySmall)
}
