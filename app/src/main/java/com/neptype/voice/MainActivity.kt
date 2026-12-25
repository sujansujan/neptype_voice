package com.neptype.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.neptype.voice.data.ComputeBackend
import com.neptype.voice.data.PunctuationSensitivity
import com.neptype.voice.data.RamPolicy
import com.neptype.voice.data.TranscriptEntry
import com.neptype.voice.engine.EngineState
import com.neptype.voice.engine.LocalModelFile
import com.neptype.voice.engine.ModelStorage
import com.neptype.voice.engine.PerfCoreDetector
import com.neptype.voice.intent.OverlayIntentActivity
import com.neptype.voice.intent.OverlayIntents
import com.neptype.voice.model.NepaliMode
import com.neptype.voice.overlay.OverlayCoordinator
import com.neptype.voice.overlay.TextInserter
import com.neptype.voice.service.NepTypeAccessibilityService
import com.neptype.voice.ui.NepalFlagColorScheme
import com.neptype.voice.ui.NepalPalette
import com.neptype.voice.ui.NepaliFlagHeroBanner
import com.neptype.voice.ui.NepaliModeTriSelector
import com.neptype.voice.ui.PennantSectionCard
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class HomeTab(val label: String) {
    DICTATE("Dictate"),
    HISTORY("History"),
    SETUP("Setup")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = NepalFlagColorScheme) {
                NepTypeAppRoot()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NepTypeAppRoot() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val app = remember { NepTypeApplication.instance }
    val settings by app.settingsRepository.settings.collectAsState()
    val engineState by app.engineManager.state.collectAsState()
    val overlayState by OverlayCoordinator.state.collectAsState()
    val history by app.historyRepository.entries.collectAsState()
    val dictionaryRules by app.dictionaryRepository.rules.collectAsState()

    var activeTab by rememberSaveable { mutableStateOf(HomeTab.DICTATE) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var testText by rememberSaveable { mutableStateOf("") }
    var dictFrom by rememberSaveable { mutableStateOf("") }
    var dictTo by rememberSaveable { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var importProgress by remember { mutableFloatStateOf(0f) }
    var importLabel by remember { mutableStateOf("") }
    var optimizing by remember { mutableStateOf(false) }
    var optimizeProgress by remember { mutableFloatStateOf(0f) }
    var optimizeLabel by remember { mutableStateOf("") }
    var showOptimizeDialog by remember { mutableStateOf(false) }
    var installedModels by remember(refreshTick) { mutableStateOf(ModelStorage.listInstalledModels(context)) }
    var installedPunctuators by remember(refreshTick) { mutableStateOf(ModelStorage.listInstalledPunctuators(context)) }
    val bundledPunctuatorBytes = remember { ModelStorage.bundledPunctuatorSizeBytes(context) }
    var readinessExpanded by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
                val best = ModelStorage.findBestAvailableModel(context, app.settingsRepository.current.modelPath)
                if (best != null && app.settingsRepository.current.modelPath.isBlank()) {
                    app.settingsRepository.setModelPath(best.absolutePath)
                }
                val bestPunct = ModelStorage.findBestAvailablePunctuator(context, app.settingsRepository.current.punctuatorPath)
                if (bestPunct != null && app.settingsRepository.current.punctuatorPath.isBlank()) {
                    app.settingsRepository.setPunctuatorPath(bestPunct.absolutePath)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasMicPermission = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val hasNotifPermission = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val hasOverlayPermission = remember(refreshTick) {
        Settings.canDrawOverlays(context)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshTick++ }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                importing = true
                importProgress = 0f
                importLabel = "Copying GGUF model to app storage…"
                try {
                    val imported = ModelStorage.importModelFromUri(context, uri) { copied, total ->
                        if (total > 0) {
                            importProgress = (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            importLabel = "${ModelStorage.formatBytes(copied)} / ${ModelStorage.formatBytes(total)}"
                        } else {
                            importLabel = "Copied ${ModelStorage.formatBytes(copied)}…"
                        }
                    }
                    if (imported.name.contains("cadence", ignoreCase = true) || imported.name.contains("punct", ignoreCase = true)) {
                        app.settingsRepository.setPunctuatorPath(imported.absolutePath)
                    } else {
                        app.settingsRepository.setModelPath(imported.absolutePath)
                    }
                    refreshTick++
                    Toast.makeText(context, "Imported ${imported.name}", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    importing = false
                }
            }
        }
    }

    val selectedFile = remember(settings.modelPath, installedModels) {
        ModelStorage.findBestAvailableModel(context, settings.modelPath)
    }
    val selectedPunctuator = remember(settings.punctuatorPath, installedPunctuators) {
        ModelStorage.findBestAvailablePunctuator(context, settings.punctuatorPath)
    }
    val coreReady = selectedFile != null && hasMicPermission && overlayState.accessibilityConnected

    Scaffold(
        containerColor = NepalPalette.HimalayanNight,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            NavigationBar(
                containerColor = NepalPalette.HimalayanDeep,
                contentColor = NepalPalette.SnowWhite,
                modifier = Modifier.border(1.dp, NepalPalette.HimalayanBorder.copy(alpha = 0.55f))
            ) {
                NavigationBarItem(
                    selected = activeTab == HomeTab.DICTATE,
                    onClick = { activeTab = HomeTab.DICTATE },
                    icon = { Icon(painterResource(R.drawable.ic_mic), contentDescription = "Dictate", modifier = Modifier.size(22.dp)) },
                    label = { Text("Dictate", fontSize = 11.5.sp) },
                    colors = navBarColors()
                )
                NavigationBarItem(
                    selected = activeTab == HomeTab.HISTORY,
                    onClick = { activeTab = HomeTab.HISTORY },
                    icon = { Icon(painterResource(R.drawable.ic_history), contentDescription = "History", modifier = Modifier.size(22.dp)) },
                    label = {
                        Text(
                            if (history.isEmpty()) "History" else "History (${history.size})",
                            fontSize = 11.5.sp
                        )
                    },
                    colors = navBarColors()
                )
                NavigationBarItem(
                    selected = activeTab == HomeTab.SETUP,
                    onClick = { activeTab = HomeTab.SETUP },
                    icon = { Icon(painterResource(R.drawable.ic_tune), contentDescription = "Setup", modifier = Modifier.size(22.dp)) },
                    label = { Text("Setup", fontSize = 11.5.sp) },
                    colors = navBarColors()
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(NepalPalette.HimalayanNight)
                .padding(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                NepaliFlagHeroBanner(
                    engineState = engineState,
                    overlayVisible = overlayState.overlayVisible,
                    keyboardActive = overlayState.keyboardActive,
                    onLoadOrUnload = {
                        if (engineState is EngineState.Ready) {
                            app.engineManager.unloadAsync()
                        } else {
                            scope.launch {
                                val res = app.engineManager.ensureModelLoaded()
                                if (res.isFailure) {
                                    Toast.makeText(
                                        context,
                                        res.exceptionOrNull()?.message ?: "Load failed",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            }

            when (activeTab) {
                HomeTab.DICTATE -> {
                    // Compact 1-row Readiness Strip (auto-expands if anything needs attention)
                    item {
                        val showDetails = readinessExpanded || !coreReady
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(NepalPalette.HimalayanCard)
                                .border(
                                    1.dp,
                                    if (coreReady) NepalPalette.EmeraldOk.copy(alpha = 0.45f)
                                    else NepalPalette.AmberWarn.copy(alpha = 0.65f),
                                    RoundedCornerShape(16.dp)
                                )
                                .clickable { readinessExpanded = !readinessExpanded }
                                .padding(horizontal = 14.dp, vertical = 11.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (coreReady) Icons.Default.CheckCircle else Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = if (coreReady) NepalPalette.EmeraldOk else NepalPalette.AmberWarn,
                                    modifier = Modifier.size(19.dp)
                                )
                                Spacer(Modifier.width(9.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (coreReady) "All systems ready" else "Setup required",
                                        color = NepalPalette.SnowWhite,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.5.sp
                                    )
                                    Text(
                                        text = selectedFile?.let { buildModelSummaryLine(it, engineState) }
                                            ?: "Import indic-transcribe-flex-Q8_0.gguf in Setup",
                                        color = NepalPalette.IceSlate,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = if (showDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Toggle details",
                                    tint = NepalPalette.IceSlate
                                )
                            }
                            AnimatedVisibility(visible = showDetails) {
                                Column(modifier = Modifier.padding(top = 10.dp)) {
                                    HorizontalDivider(color = NepalPalette.HimalayanBorder.copy(alpha = 0.5f))
                                    Spacer(Modifier.height(8.dp))
                                    PermissionRow(
                                        title = "GGUF Model",
                                        subtitle = selectedFile?.name ?: "Missing model file",
                                        granted = selectedFile != null,
                                        actionLabel = "Setup",
                                        onAction = { activeTab = HomeTab.SETUP }
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    PermissionRow(
                                        title = "Microphone",
                                        subtitle = "16 kHz offline audio capture",
                                        granted = hasMicPermission,
                                        actionLabel = "Grant",
                                        onAction = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    PermissionRow(
                                        title = "Accessibility Service",
                                        subtitle = "Auto-show above keyboard & direct insert",
                                        granted = overlayState.accessibilityConnected,
                                        actionLabel = "Enable",
                                        onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                                    )
                                }
                            }
                        }
                    }

                    // Mode selector + Live test pad
                    item {
                        PennantSectionCard(
                            title = "Voice Language & Style",
                            subtitle = when {
                                settings.activeMode == NepaliMode.ROMANIZED && settings.smartRomanizedPipeline ->
                                    "Smart Romanized · High-accuracy Mix engine → English letters"
                                settings.activeMode == NepaliMode.ENGLISH ->
                                    "English · Tuned for Nepali & South Asian accents (-l en)"
                                else -> "Flags: ${settings.activeMode.subtitle}"
                            }
                        ) {
                            NepaliModeTriSelector(
                                activeMode = settings.activeMode,
                                onSelect = { app.settingsRepository.setActiveMode(it) }
                            )

                            Spacer(Modifier.height(10.dp))
                            SettingToggleRow(
                                title = "Auto Punctuation (Cadence-Fast)",
                                subtitle = when {
                                    selectedPunctuator != null -> "Restores ।, ?, !, , offline via ${selectedPunctuator.name}"
                                    bundledPunctuatorBytes > 0L -> "Built into app · zero extra storage (KleidiAI accelerated)"
                                    else -> "Import cadence-fast-q8_0.gguf in Setup to enable"
                                },
                                checked = settings.punctuationEnabled,
                                onCheckedChange = { app.settingsRepository.setPunctuationEnabled(it) }
                            )
                            if (settings.activeMode == NepaliMode.ROMANIZED) {
                                SettingToggleRow(
                                    title = "Smart Romanized (high accuracy)",
                                    subtitle = "Uses the sharper Nepali engine then converts cleanly to English letters",
                                    checked = settings.smartRomanizedPipeline,
                                    onCheckedChange = { app.settingsRepository.setSmartRomanizedPipeline(it) }
                                )
                                if (settings.punctuationEnabled) {
                                    SettingToggleRow(
                                        title = "Punctuate Romanized (Rom)",
                                        subtitle = "Uses regular full stops (.) instead of Nepali danda",
                                        checked = settings.punctuateRomanized,
                                        onCheckedChange = { app.settingsRepository.setPunctuateRomanized(it) }
                                    )
                                }
                                if (!settings.smartRomanizedPipeline) {
                                    SettingToggleRow(
                                        title = "Clean Romanized chandrabindu",
                                        subtitle = "Removes unwanted trailing 'n' in legacy ne-Latn output",
                                        checked = settings.cleanRomanized,
                                        onCheckedChange = { app.settingsRepository.setCleanRomanized(it) }
                                    )
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = testText,
                                onValueChange = { testText = it },
                                label = { Text("Tap to open keyboard & test hold-to-talk") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 3,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = NepalPalette.SimrikCrimson,
                                    unfocusedBorderColor = NepalPalette.HimalayanBorder,
                                    focusedContainerColor = NepalPalette.HimalayanDeep,
                                    unfocusedContainerColor = NepalPalette.HimalayanDeep,
                                    focusedTextColor = NepalPalette.SnowWhite,
                                    unfocusedTextColor = NepalPalette.SnowWhite,
                                    focusedLabelColor = NepalPalette.SuryaGold,
                                    unfocusedLabelColor = NepalPalette.IceSlate
                                )
                            )

                            Spacer(Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val i = Intent(OverlayIntents.ACTION_TOGGLE_OVERLAY).apply {
                                            setClass(context, OverlayIntentActivity::class.java)
                                        }
                                        context.startActivity(i)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NepalPalette.SimrikCrimson,
                                        contentColor = NepalPalette.SnowWhite
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(if (overlayState.overlayVisible) "Hide Overlay" else "Summon Overlay")
                                }
                                OutlinedButton(
                                    onClick = { pinSummonShortcut(context) },
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_shortcut),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text("Shortcut")
                                }
                            }
                        }
                    }

                    // Quick peek at latest 3 transcriptions
                    if (history.isNotEmpty()) {
                        item {
                            PennantSectionCard(
                                title = "Latest Dictation",
                                subtitle = "Tap any entry to copy"
                            ) {
                                history.take(3).forEachIndexed { idx, entry ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                            modifier = Modifier.padding(vertical = 8.dp)
                                        )
                                    }
                                    CompactHistoryItem(entry) {
                                        TextInserter.copyToClipboard(context, entry.text)
                                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }

                HomeTab.HISTORY -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recent Transcriptions",
                                color = NepalPalette.SnowWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (history.isNotEmpty()) {
                                IconButton(onClick = { app.historyRepository.clear() }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Clear history",
                                        tint = NepalPalette.IceSlate
                                    )
                                }
                            }
                        }
                    }
                    if (history.isEmpty()) {
                        item {
                            PennantSectionCard(title = "No dictations yet") {
                                Text(
                                    text = "Hold the crimson mic button on the floating overlay to speak Nepali. Your transcripts appear here for 1-tap copy.",
                                    color = NepalPalette.IceSlate,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    } else {
                        items(history, key = { it.id }) { entry ->
                            HistoryCard(entry) {
                                TextInserter.copyToClipboard(context, entry.text)
                                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }

                HomeTab.SETUP -> {
                    // 1. Model card
                    item {
                        PennantSectionCard(title = "GGUF Model") {
                            if (selectedFile != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = NepalPalette.EmeraldOk,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = selectedFile.name,
                                            color = NepalPalette.SnowWhite,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildModelSummaryLine(selectedFile, engineState),
                                            color = NepalPalette.IceSlate,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = "1. Tap Download Indic GGUF below to get indic-transcribe-flex-Q8_0.gguf from Hugging Face.\n2. Tap Import .gguf and select the downloaded file.",
                                    color = NepalPalette.IceSlate,
                                    fontSize = 12.5.sp
                                )
                            }

                            if (importing || optimizing) {
                                Spacer(Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = { if (optimizing) optimizeProgress else importProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = if (optimizing) NepalPalette.SuryaGold else NepalPalette.SimrikCrimson,
                                    trackColor = NepalPalette.HimalayanRaised
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = if (optimizing) optimizeLabel else importLabel,
                                    color = NepalPalette.IceSlate,
                                    fontSize = 12.sp
                                )
                            }

                            Spacer(Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                                    enabled = !importing && !optimizing,
                                    colors = ButtonDefaults.buttonColors(containerColor = NepalPalette.SimrikCrimson),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(painterResource(R.drawable.ic_folder_open), contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import .gguf")
                                }
                                OutlinedButton(
                                    onClick = {
                                        refreshTick++
                                        val found = ModelStorage.listInstalledModels(context)
                                        val foundP = ModelStorage.listInstalledPunctuators(context)
                                        if (found.isNotEmpty()) {
                                            app.settingsRepository.setModelPath(found.first().file.absolutePath)
                                        }
                                        if (foundP.isNotEmpty()) {
                                            app.settingsRepository.setPunctuatorPath(foundP.first().file.absolutePath)
                                        }
                                        val msg = when {
                                            found.isNotEmpty() && foundP.isNotEmpty() -> "Found ASR + custom punctuator"
                                            found.isNotEmpty() -> "Found ${found.first().name}"
                                            foundP.isNotEmpty() -> "Found ${foundP.first().name}"
                                            else -> "No .gguf found in models folder"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    },
                                    enabled = !importing && !optimizing,
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Scan")
                                }
                            }

                            if (selectedFile != null && ModelStorage.canOptimizeToQ4_0(selectedFile)) {
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { showOptimizeDialog = true },
                                    enabled = !importing && !optimizing,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_bolt),
                                        contentDescription = null,
                                        tint = NepalPalette.SuryaGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Optimize for Phone (Q4_0 · ~50% less RAM & faster)",
                                        color = NepalPalette.SuryaGold,
                                        fontSize = 12.sp
                                    )
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    val url = "https://huggingface.co/TheAnimatrix/indic-transcribe-flex-gguf/tree/main"
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                },
                                enabled = !importing && !optimizing,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Download Indic-Transcribe-Flex GGUF (Hugging Face)", fontSize = 12.sp)
                            }

                            if (installedModels.size > 1) {
                                Spacer(Modifier.height(10.dp))
                                installedModels.forEach { item: LocalModelFile ->
                                    val active = item.file.absolutePath == selectedFile?.absolutePath
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) NepalPalette.HimalayanRaised else Color.Transparent)
                                            .clickable {
                                                app.settingsRepository.setModelPath(item.file.absolutePath)
                                                app.engineManager.unloadAsync()
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = item.name,
                                            color = if (active) NepalPalette.SnowWhite else NepalPalette.IceSlate,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(ModelStorage.formatBytes(item.sizeBytes), color = NepalPalette.IceSlate, fontSize = 11.sp)
                                    }
                                }
                            }

                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 10.dp)
                            )
                            val hasPunctuator = selectedPunctuator != null || bundledPunctuatorBytes > 0L
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (hasPunctuator) Icons.Default.CheckCircle else Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = if (hasPunctuator) NepalPalette.EmeraldOk else NepalPalette.AmberWarn,
                                    modifier = Modifier.size(19.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = selectedPunctuator?.name ?: "Cadence-Fast Punctuator (Built-in)",
                                        color = NepalPalette.SnowWhite,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = when {
                                            selectedPunctuator != null ->
                                                "${ModelStorage.formatBytes(selectedPunctuator.length())} · Custom imported punctuator (KleidiAI)"
                                            bundledPunctuatorBytes > 0L ->
                                                "${ModelStorage.formatBytes(bundledPunctuatorBytes)} · Zero-copy APK mmap (0 MB extra storage)"
                                            else -> "Unavailable"
                                        },
                                        color = NepalPalette.IceSlate,
                                        fontSize = 11.5.sp
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            val adbPath = remember { ModelStorage.adbPushTargetPath(context) }
                            CopyCodeRow(label = "ADB push target", value = adbPath) {
                                TextInserter.copyToClipboard(context, adbPath)
                                Toast.makeText(context, "Copied model path", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    // 2. Permissions card
                    item {
                        PennantSectionCard(title = "Android Permissions") {
                            PermissionRow(
                                title = "Microphone",
                                subtitle = "16 kHz offline voice recording",
                                granted = hasMicPermission,
                                actionLabel = "Grant",
                                onAction = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                            )
                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                            PermissionRow(
                                title = "Accessibility Service",
                                subtitle = "Detects keyboard to auto-show overlay & inserts text directly",
                                granted = overlayState.accessibilityConnected,
                                actionLabel = "Enable",
                                onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            )
                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                            PermissionRow(
                                title = "Display Over Other Apps",
                                subtitle = "Fallback for App Intents if Accessibility is disabled",
                                granted = hasOverlayPermission,
                                actionLabel = "Allow",
                                onAction = {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                HorizontalDivider(
                                    color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                                PermissionRow(
                                    title = "Notifications",
                                    subtitle = "Keeps microphone capture alive on Android 13+",
                                    granted = hasNotifPermission,
                                    actionLabel = "Allow",
                                    onAction = { notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                )
                            }
                        }
                    }

                    // 3. Overlay & Performance settings
                    item {
                        PennantSectionCard(title = "Overlay & Engine") {
                            SettingToggleRow(
                                title = "Auto-show when keyboard is active",
                                subtitle = "Shows floating pill above keyboard and hides when closed",
                                checked = settings.autoShowWithKeyboard,
                                onCheckedChange = {
                                    app.settingsRepository.setAutoShowWithKeyboard(it)
                                    NepTypeAccessibilityService.instance?.refreshOverlayVisibility()
                                }
                            )
                            SettingToggleRow(
                                title = "Auto-hide after App Intent dictation",
                                subtitle = "Dismisses manually summoned overlay after one dictation",
                                checked = settings.autoHideAfterIntentDictation,
                                onCheckedChange = { app.settingsRepository.setAutoHideAfterIntentDictation(it) }
                            )
                            SettingToggleRow(
                                title = "Auto-fade floating pill when idle",
                                subtitle = "Gently dims after 3 seconds while you type and wakes instantly on touch",
                                checked = settings.autoFadeOverlay,
                                onCheckedChange = { app.settingsRepository.setAutoFadeOverlay(it) }
                            )
                            SettingToggleRow(
                                title = "Snap floating pill to screen edge",
                                subtitle = "Smoothly docks the pill to the left or right edge when you finish dragging",
                                checked = settings.edgeSnapOverlay,
                                onCheckedChange = { app.settingsRepository.setEdgeSnapOverlay(it) }
                            )
                            SettingToggleRow(
                                title = "Quiet-speech auto boost",
                                subtitle = "Gently boosts soft or whispered voice clips so they still transcribe cleanly",
                                checked = settings.quietSpeechBoost,
                                onCheckedChange = { app.settingsRepository.setQuietSpeechBoost(it) }
                            )
                            SettingToggleRow(
                                title = "Haptic feedback",
                                subtitle = "Pulse on hold, mode switch, cancel, and insert",
                                checked = settings.hapticsEnabled,
                                onCheckedChange = { app.settingsRepository.setHapticsEnabled(it) }
                            )
                            SettingToggleRow(
                                title = "Smart spacing on insert",
                                subtitle = "Adds a space when inserting beside existing words",
                                checked = settings.smartSpacing,
                                onCheckedChange = { app.settingsRepository.setSmartSpacing(it) }
                            )
                            SettingToggleRow(
                                title = "Restore clipboard after fallback paste",
                                subtitle = "Preserves clipboard when an app uses paste fallback",
                                checked = settings.restoreClipboardAfterPaste,
                                onCheckedChange = { app.settingsRepository.setRestoreClipboardAfterPaste(it) }
                            )
                            SettingToggleRow(
                                title = "Memory-map GGUF weights (mmap)",
                                subtitle = "Faster loads & friendly to Android's low-memory killer",
                                checked = settings.useMmap,
                                onCheckedChange = {
                                    app.settingsRepository.setUseMmap(it)
                                    app.engineManager.unloadAsync()
                                }
                            )

                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 10.dp)
                            )
                            Text("Punctuation Sensitivity", color = NepalPalette.SnowWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(settings.punctuationSensitivity.description, color = NepalPalette.IceSlate, fontSize = 11.5.sp)
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                PunctuationSensitivity.entries.forEach { sens ->
                                    FilterChip(
                                        selected = settings.punctuationSensitivity == sens,
                                        onClick = { app.settingsRepository.setPunctuationSensitivity(sens) },
                                        label = { Text(sens.label, fontSize = 12.sp) },
                                        colors = flagChipColors()
                                    )
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            SettingToggleRow(
                                title = "Smart Romanized (high accuracy)",
                                subtitle = "Uses the sharper Nepali engine then converts cleanly to English letters — much better spelling & punctuation",
                                checked = settings.smartRomanizedPipeline,
                                onCheckedChange = { app.settingsRepository.setSmartRomanizedPipeline(it) }
                            )
                            SettingToggleRow(
                                title = "Nepali grammar polisher",
                                subtitle = "Fixes false '?' on statements/exclamations and catches casual Nepali questions",
                                checked = settings.smartNepaliPolisher,
                                onCheckedChange = { app.settingsRepository.setSmartNepaliPolisher(it) }
                            )

                            Spacer(Modifier.height(8.dp))
                            Text("Split Clauses on Pause", color = NepalPalette.SnowWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                text = "Splits a long hold into separate sentences when you pause mid-speech",
                                color = NepalPalette.IceSlate,
                                fontSize = 11.5.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(0 to "Off", 500 to "500 ms", 650 to "650 ms", 900 to "900 ms").forEach { (ms, label) ->
                                    FilterChip(
                                        selected = settings.pauseSplitMs == ms,
                                        onClick = { app.settingsRepository.setPauseSplitMs(ms) },
                                        label = { Text(label, fontSize = 12.sp) },
                                        colors = flagChipColors()
                                    )
                                }
                            }

                            Spacer(Modifier.height(6.dp))
                            SettingToggleRow(
                                title = "Live pause-pipelined dictation",
                                subtitle = "Transcribes completed sentences during pauses while you keep holding the mic",
                                checked = settings.livePausePipeline,
                                onCheckedChange = { app.settingsRepository.setLivePausePipeline(it) }
                            )

                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 10.dp)
                            )
                            Text("Compute Backend (GPU / CPU)", color = NepalPalette.SnowWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            val gpuName = remember { app.engineManager.detectedGpuName }
                            Text(
                                text = if (gpuName.isNotBlank()) {
                                    "Detected GPU: $gpuName · ${settings.computeBackend.description}"
                                } else {
                                    "No Vulkan GPU detected · using optimized ARM64 CPU"
                                },
                                color = NepalPalette.IceSlate,
                                fontSize = 11.5.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ComputeBackend.entries.forEach { backend ->
                                    FilterChip(
                                        selected = settings.computeBackend == backend,
                                        onClick = {
                                            app.settingsRepository.setComputeBackend(backend)
                                            app.engineManager.unloadAsync()
                                        },
                                        label = { Text(backend.label, fontSize = 12.sp) },
                                        colors = flagChipColors()
                                    )
                                }
                            }

                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 10.dp)
                            )
                            Text("Model RAM Lifecycle", color = NepalPalette.SnowWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(settings.ramPolicy.description, color = NepalPalette.IceSlate, fontSize = 12.sp)
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                RamPolicy.entries.forEach { policy ->
                                    FilterChip(
                                        selected = settings.ramPolicy == policy,
                                        onClick = { app.settingsRepository.setRamPolicy(policy) },
                                        label = { Text(policy.label, fontSize = 12.sp) },
                                        colors = flagChipColors()
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            Text("CPU Threads", color = NepalPalette.SnowWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                text = "Auto selects ${PerfCoreDetector.topology.summary} (skips slow E-cores)",
                                color = NepalPalette.IceSlate,
                                fontSize = 11.5.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(0, 2, 4, 6, 8).forEach { count ->
                                    FilterChip(
                                        selected = settings.cpuThreads == count,
                                        onClick = {
                                            app.settingsRepository.setCpuThreads(count)
                                            app.engineManager.unloadAsync()
                                        },
                                        label = { Text(if (count == 0) "Auto (${PerfCoreDetector.topology.perfCores})" else "$count", fontSize = 12.sp) },
                                        colors = flagChipColors()
                                    )
                                }
                            }
                        }
                    }

                    // 4. Personal Dictionary
                    item {
                        PennantSectionCard(
                            title = "Personal Dictionary",
                            subtitle = "Automatically fixes names, slang, or misheard words after dictation"
                        ) {
                            SettingToggleRow(
                                title = "Auto-learn from your edits",
                                subtitle = "Automatically remembers words you fix twice after voice typing — stays 100% private on your phone",
                                checked = settings.autoLearnWords,
                                onCheckedChange = { app.settingsRepository.setAutoLearnWords(it) }
                            )
                            HorizontalDivider(
                                color = NepalPalette.HimalayanBorder.copy(alpha = 0.45f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = dictFrom,
                                    onValueChange = { dictFrom = it },
                                    label = { Text("Heard", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = NepalPalette.SimrikCrimson,
                                        unfocusedBorderColor = NepalPalette.HimalayanBorder,
                                        focusedContainerColor = NepalPalette.HimalayanDeep,
                                        unfocusedContainerColor = NepalPalette.HimalayanDeep,
                                        focusedTextColor = NepalPalette.SnowWhite,
                                        unfocusedTextColor = NepalPalette.SnowWhite
                                    )
                                )
                                OutlinedTextField(
                                    value = dictTo,
                                    onValueChange = { dictTo = it },
                                    label = { Text("Replace with", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = NepalPalette.SimrikCrimson,
                                        unfocusedBorderColor = NepalPalette.HimalayanBorder,
                                        focusedContainerColor = NepalPalette.HimalayanDeep,
                                        unfocusedContainerColor = NepalPalette.HimalayanDeep,
                                        focusedTextColor = NepalPalette.SnowWhite,
                                        unfocusedTextColor = NepalPalette.SnowWhite
                                    )
                                )
                                IconButton(
                                    onClick = {
                                        if (app.dictionaryRepository.addRule(dictFrom, dictTo)) {
                                            dictFrom = ""
                                            dictTo = ""
                                        }
                                    },
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(NepalPalette.SimrikCrimson)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Add rule", tint = NepalPalette.SnowWhite)
                                }
                            }
                            if (dictionaryRules.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    dictionaryRules.forEach { rule ->
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(NepalPalette.HimalayanRaised)
                                                .border(1.dp, NepalPalette.HimalayanBorder, RoundedCornerShape(10.dp))
                                                .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${rule.from} → ${rule.to}",
                                                color = NepalPalette.SnowWhite,
                                                fontSize = 12.sp
                                            )
                                            if (rule.autoLearned) {
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    text = "Auto",
                                                    color = NepalPalette.SuryaGold,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(NepalPalette.SuryaGold.copy(alpha = 0.16f))
                                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { app.dictionaryRepository.removeRule(rule.from) },
                                                modifier = Modifier.size(22.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Remove",
                                                    tint = NepalPalette.IceSlate,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 5. App Intents
                    item {
                        PennantSectionCard(
                            title = "App Intents & Automation",
                            subtitle = "Tasker · MacroDroid · Side Button · Quick Settings"
                        ) {
                            listOf(
                                "Show Overlay" to OverlayIntents.ACTION_SHOW_OVERLAY,
                                "Toggle Overlay" to OverlayIntents.ACTION_TOGGLE_OVERLAY,
                                "Hide Overlay" to OverlayIntents.ACTION_HIDE_OVERLAY,
                                "Cycle Mode" to OverlayIntents.ACTION_CYCLE_MODE,
                                "Deep Link" to "neptype://overlay/show?mode=romanized"
                            ).forEach { (label, value) ->
                                CopyCodeRow(label = label, value = value) {
                                    TextInserter.copyToClipboard(context, value)
                                    Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
                                }
                                Spacer(Modifier.height(5.dp))
                            }
                            Text(
                                text = "Extras: extra_mode = mixed | pure | romanized | english · extra_auto_hide_after_dictation = true/false",
                                color = NepalPalette.IceSlate,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }

    if (showOptimizeDialog && selectedFile != null) {
        val srcFile = selectedFile
        val startOptimization = { deleteOriginal: Boolean ->
            showOptimizeDialog = false
            scope.launch {
                optimizing = true
                optimizeProgress = 0f
                optimizeLabel = "Optimizing ${srcFile.name} to Q4_0 on-device…"
                val res = app.engineManager.optimizeModelToQ4_0(
                    srcFile = srcFile,
                    deleteOriginal = deleteOriginal
                ) { done, total ->
                    if (total > 0L) {
                        val pct = ((done * 100L) / total).coerceIn(0L, 100L)
                        optimizeProgress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        optimizeLabel = "Optimizing to Q4_0… $pct%"
                    }
                }
                optimizing = false
                refreshTick++
                res.onSuccess { dst ->
                    Toast.makeText(
                        context,
                        "Optimized: ${dst.name} (${ModelStorage.formatBytes(dst.length())})",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "Optimization failed: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        AlertDialog(
            onDismissRequest = { showOptimizeDialog = false },
            containerColor = NepalPalette.HimalayanCard,
            titleContentColor = NepalPalette.SnowWhite,
            textContentColor = NepalPalette.IceSlate,
            title = { Text("Optimize Model for Phone (Q4_0)?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Converts your Q8_0 voice model right on your phone (~5–10 seconds) so it uses ~50% less RAM (~500 MB saved), ~540 MB less storage, and runs faster on ARM processors while keeping Mix, शुद्ध, Rom, and EN modes intact.\n\nYou can either keep both models to compare accuracy or delete the old Q8_0 copy after optimization succeeds.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { startOptimization(true) },
                    colors = ButtonDefaults.buttonColors(containerColor = NepalPalette.SimrikCrimson)
                ) {
                    Text("Optimize & Free ~540 MB")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { startOptimization(false) }) {
                        Text("Keep Both", color = NepalPalette.SuryaGold)
                    }
                    TextButton(onClick = { showOptimizeDialog = false }) {
                        Text("Cancel", color = NepalPalette.IceSlate)
                    }
                }
            }
        )
    }
}

@Composable
private fun navBarColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = NepalPalette.SnowWhite,
    selectedTextColor = NepalPalette.SnowWhite,
    indicatorColor = NepalPalette.SimrikCrimson,
    unselectedIconColor = NepalPalette.IceSlate,
    unselectedTextColor = NepalPalette.IceSlate
)

@Composable
private fun flagChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = NepalPalette.SimrikCrimson,
    selectedLabelColor = NepalPalette.SnowWhite,
    containerColor = NepalPalette.HimalayanRaised,
    labelColor = NepalPalette.IceSlate
)

@Composable
private fun CopyCodeRow(label: String, value: String, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(NepalPalette.HimalayanDeep)
            .border(1.dp, NepalPalette.HimalayanBorder.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .clickable { onCopy() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = NepalPalette.IceSlate, fontSize = 11.sp)
            Text(
                text = value,
                color = NepalPalette.SnowWhite,
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(painterResource(R.drawable.ic_content_copy), contentDescription = "Copy", tint = NepalPalette.IceSlate, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (granted) NepalPalette.EmeraldOk else NepalPalette.AmberWarn,
            modifier = Modifier.size(19.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = NepalPalette.SnowWhite, fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
            Text(subtitle, color = NepalPalette.IceSlate, fontSize = 11.5.sp)
        }
        Spacer(Modifier.width(8.dp))
        if (granted) {
            Text("OK", color = NepalPalette.EmeraldOk, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        } else {
            OutlinedButton(onClick = onAction, shape = RoundedCornerShape(10.dp)) {
                Text(actionLabel, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = NepalPalette.SnowWhite, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = NepalPalette.IceSlate, fontSize = 11.5.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = NepalPalette.SnowWhite,
                checkedTrackColor = NepalPalette.SimrikCrimson,
                uncheckedThumbColor = NepalPalette.IceSlate,
                uncheckedTrackColor = NepalPalette.HimalayanRaised
            )
        )
    }
}

@Composable
private fun CompactHistoryItem(entry: TranscriptEntry, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCopy() },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(NepalPalette.HimalayanRaised)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(entry.mode.shortBadge, color = NepalPalette.SuryaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = entry.text,
            color = NepalPalette.SnowWhite,
            fontSize = 13.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(6.dp))
        Icon(painterResource(R.drawable.ic_content_copy), contentDescription = "Copy", tint = NepalPalette.IceSlate, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun HistoryCard(entry: TranscriptEntry, onCopy: () -> Unit) {
    val timeStr = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMs))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(NepalPalette.HimalayanCard)
            .border(1.dp, NepalPalette.HimalayanBorder.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
            .clickable { onCopy() }
            .padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.text, color = NepalPalette.SnowWhite, fontSize = 14.5.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(NepalPalette.SimrikCrimson.copy(alpha = 0.25f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(entry.mode.shortBadge, color = NepalPalette.SuryaGold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = "$timeStr · ${String.format("%.1fs", entry.inferenceMs / 1000.0)} · ${if (entry.insertedDirectly) "Inserted" else "Clipboard"}",
                    color = NepalPalette.IceSlate,
                    fontSize = 11.sp
                )
            }
        }
        IconButton(onClick = onCopy) {
            Icon(painterResource(R.drawable.ic_content_copy), contentDescription = "Copy", tint = NepalPalette.IceSlate, modifier = Modifier.size(18.dp))
        }
    }
}

private fun buildModelSummaryLine(file: File, state: EngineState): String {
    val size = ModelStorage.formatBytes(file.length())
    return when (state) {
        is EngineState.Ready -> {
            val maxSec = if (state.info.maxAudioMs > 0) " · max ${state.info.maxAudioMs / 1000}s" else ""
            "$size · ${state.info.arch} (${state.info.backend})$maxSec"
        }
        else -> "$size · ready on disk"
    }
}

private fun pinSummonShortcut(context: android.content.Context) {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
        Toast.makeText(context, "Launcher does not support pinned shortcuts", Toast.LENGTH_SHORT).show()
        return
    }
    val intent = Intent(OverlayIntents.ACTION_TOGGLE_OVERLAY).apply {
        setClass(context, OverlayIntentActivity::class.java)
    }
    val shortcut = ShortcutInfoCompat.Builder(context, "neptype_summon_overlay")
        .setShortLabel(context.getString(R.string.shortcut_summon_short))
        .setLongLabel(context.getString(R.string.shortcut_summon_long))
        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
        .setIntent(intent)
        .build()

    ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
}
