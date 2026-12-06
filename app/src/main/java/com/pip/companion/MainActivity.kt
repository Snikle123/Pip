package com.pip.companion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.pip.companion.audio.VoiceCatalog
import com.pip.companion.audio.VoiceChoice
import com.pip.companion.audio.VoiceGender
import com.pip.companion.data.DEFAULT_EMULATOR_PACKAGES
import com.pip.companion.data.PipPreferences
import com.pip.companion.data.PipSettings
import com.pip.companion.model.AvailableModels
import com.pip.companion.model.HotkeyPreset
import com.pip.companion.service.PipAccessibilityService
import com.pip.companion.shizuku.ShizukuManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.Locale
import kotlin.math.roundToInt

data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val isKnownEmulator: Boolean
)

private enum class AppListFilter(val label: String) {
    ALL("All"),
    EMULATORS("Emulators"),
    CHECKED("Checked")
}

private enum class VoiceGenderFilter(val label: String) {
    ALL("All Voices"),
    MALE("Male"),
    FEMALE("Female")
}

class MainActivity : ComponentActivity() {

    private lateinit var prefs: PipPreferences
    private lateinit var shizuku: ShizukuManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PipPreferences(applicationContext)
        shizuku = ShizukuManager(applicationContext)

        val darkScheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            secondary = Color(0xFFFBBF24),
            background = Color(0xFF0F1420),
            surface = Color(0xFF172033),
            onPrimary = Color(0xFF0F172A),
            onBackground = Color(0xFFF8FAFC),
            onSurface = Color(0xFFF8FAFC)
        )

        setContent {
            MaterialTheme(colorScheme = darkScheme) {
                PipDashboardScreen(prefs = prefs, shizuku = shizuku)
            }
        }
    }
}

@SuppressLint("BatteryLife")
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PipDashboardScreen(
    prefs: PipPreferences,
    shizuku: ShizukuManager
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by prefs.settingsFlow.collectAsState(initial = PipSettings())
    val accessibilityOn by PipAccessibilityService.isRunning.collectAsState()

    val powerManager = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }

    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var batteryUnrestricted by remember {
        mutableStateOf(powerManager.isIgnoringBatteryOptimizations(context.packageName))
    }
    var shizukuAvailable by remember { mutableStateOf(shizuku.isShizukuAvailable()) }
    var shizukuGranted by remember { mutableStateOf(shizuku.hasPermission()) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micGranted = granted
    }

    DisposableEffect(context) {
        val lifecycleOwner = context as? LifecycleOwner
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                batteryUnrestricted = powerManager.isIgnoringBatteryOptimizations(context.packageName)
                shizukuAvailable = shizuku.isShizukuAvailable()
                shizukuGranted = shizuku.hasPermission()
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)

        val shizukuListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            shizukuGranted = (grantResult == PackageManager.PERMISSION_GRANTED)
            shizukuAvailable = shizuku.isShizukuAvailable()
        }
        try {
            Shizuku.addRequestPermissionResultListener(shizukuListener)
        } catch (_: Throwable) {
        }

        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
            try {
                Shizuku.removeRequestPermissionResultListener(shizukuListener)
            } catch (_: Throwable) {
            }
        }
    }

    var voiceChoices by remember { mutableStateOf<List<VoiceChoice>>(emptyList()) }
    var voiceGenderFilter by remember { mutableStateOf(VoiceGenderFilter.ALL) }
    var showVoiceList by remember { mutableStateOf(false) }
    var previewTts by remember { mutableStateOf<TextToSpeech?>(null) }

    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        val googleEngine = "com.google.android.tts"
        val hasGoogleTts = try {
            context.packageManager.getPackageInfo(googleEngine, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine?.language = Locale.US
                val speechAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                engine?.setAudioAttributes(speechAttrs)
                voiceChoices = VoiceCatalog.listChoices(engine?.voices)
                previewTts = engine
            }
        }
        engine = if (hasGoogleTts) {
            TextToSpeech(context, listener, googleEngine)
        } else {
            TextToSpeech(context, listener)
        }
        onDispose {
            try {
                engine?.stop()
                engine?.shutdown()
            } catch (_: Throwable) {
            }
            previewTts = null
        }
    }

    fun previewVoice(voiceId: String) {
        val tts = previewTts ?: return
        val target = when (voiceId) {
            VoiceCatalog.AUTO_MALE -> VoiceCatalog.pickBestVoice(tts.voices, VoiceGender.MALE)
            VoiceCatalog.AUTO_FEMALE -> VoiceCatalog.pickBestVoice(tts.voices, VoiceGender.FEMALE)
            else -> tts.voices?.firstOrNull { it.name == voiceId }
        }
        if (target != null) {
            try {
                tts.voice = target
            } catch (_: Throwable) {
            }
        }
        tts.setSpeechRate(1.05f)
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ACCESSIBILITY.toString())
        }
        tts.speak("Hey, I'm Pip. Ready when you need a hint!", TextToSpeech.QUEUE_FLUSH, params, "pip_preview")
    }

    var apiKeyDraft by remember(settings.apiKey) { mutableStateOf(settings.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var customModelDraft by remember(settings.modelId) { mutableStateOf(settings.modelId) }
    var showCustomModelInput by remember(settings.modelId) {
        mutableStateOf(AvailableModels.presets.none { it.id == settings.modelId })
    }
    var appSearch by remember { mutableStateOf("") }
    var appFilter by remember { mutableStateOf(AppListFilter.ALL) }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }

    LaunchedEffect(Unit) {
        installedApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { app ->
                    app.packageName != context.packageName && (
                        pm.getLaunchIntentForPackage(app.packageName) != null ||
                            app.packageName in DEFAULT_EMULATOR_PACKAGES
                    )
                }
                .map { app ->
                    InstalledAppItem(
                        label = pm.getApplicationLabel(app).toString(),
                        packageName = app.packageName,
                        isKnownEmulator = app.packageName in DEFAULT_EMULATOR_PACKAGES
                    )
                }
                .sortedWith(compareByDescending<InstalledAppItem> { it.isKnownEmulator }.thenBy { it.label.lowercase() })
        }
    }

    val filteredApps = remember(installedApps, appSearch, appFilter, settings.watchedPackages) {
        val q = appSearch.trim().lowercase()
        installedApps
            .filter { app ->
                val matchesFilter = when (appFilter) {
                    AppListFilter.ALL -> true
                    AppListFilter.EMULATORS -> app.isKnownEmulator
                    AppListFilter.CHECKED -> app.packageName in settings.watchedPackages
                }
                val matchesQuery = q.isEmpty() ||
                    app.label.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q)
                matchesFilter && matchesQuery
            }
            .sortedWith(
                compareByDescending<InstalledAppItem> { it.packageName in settings.watchedPackages }
                    .thenByDescending { it.isKnownEmulator }
                    .thenBy { it.label.lowercase() }
            )
    }

    val filteredVoices = remember(voiceChoices, voiceGenderFilter) {
        when (voiceGenderFilter) {
            VoiceGenderFilter.ALL -> voiceChoices
            VoiceGenderFilter.MALE -> voiceChoices.filter { it.gender == VoiceGender.MALE }
            VoiceGenderFilter.FEMALE -> voiceChoices.filter { it.gender == VoiceGender.FEMALE }
        }
    }

    val activeVoiceLabel = remember(settings.voiceName, voiceChoices) {
        when (settings.voiceName) {
            VoiceCatalog.AUTO_MALE -> "Auto (Best English Male)"
            VoiceCatalog.AUTO_FEMALE -> "Auto (Best English Female)"
            else -> voiceChoices.firstOrNull { it.id == settings.voiceName }?.label ?: settings.voiceName
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F1420))
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.pip_mascot),
                        contentDescription = "Pip Mascot",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .border(2.dp, Color(0xFF38BDF8), CircleShape)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Pip v1.3.7", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text("AI Gaming Overlay Companion", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                }

                if (accessibilityOn) {
                    Button(
                        onClick = { PipAccessibilityService.activeInstance?.openPipOverlayNow() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFBBF24), contentColor = Color(0xFF0F172A)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Test Pip", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 1. Permissions & Engine
        item {
            SectionCard(title = "Permissions & Engine", icon = Icons.Rounded.Security) {
                StatusActionRow(
                    title = "Accessibility Service",
                    subtitle = if (accessibilityOn) "Active — prompt-free screenshots & hotkeys ready" else "Required for screen vision, auto-show, and hotkeys",
                    ok = accessibilityOn,
                    actionLabel = if (accessibilityOn) "Settings" else "Enable",
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
                Spacer(Modifier.height(10.dp))
                StatusActionRow(
                    title = "Microphone",
                    subtitle = if (micGranted) "Ready for Push-to-Talk voice questions" else "Needed to ask Pip out loud mid-game",
                    ok = micGranted,
                    actionLabel = if (micGranted) "Granted" else "Allow",
                    onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )
                Spacer(Modifier.height(10.dp))
                StatusActionRow(
                    title = "Battery (Unrestricted)",
                    subtitle = if (batteryUnrestricted) "Unrestricted — stays alive smoothly behind emulators" else "Prevents One UI from sleeping Pip mid-game",
                    ok = batteryUnrestricted,
                    actionLabel = if (batteryUnrestricted) "Allowed" else "Allow",
                    onClick = {
                        try {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        } catch (_: Throwable) {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }
                )
                Spacer(Modifier.height(10.dp))
                StatusActionRow(
                    title = "Shizuku (ROM Auto-Detect)",
                    subtitle = when {
                        shizukuGranted -> "Connected — reads exact ROM names from /Android/data"
                        shizukuAvailable -> "Shizuku running — tap Authorize to link"
                        else -> "Optional — start Shizuku for exact ROM filename hints"
                    },
                    ok = shizukuGranted,
                    actionLabel = if (shizukuGranted) "Auto-Grant" else "Authorize",
                    onClick = {
                        shizukuAvailable = shizuku.isShizukuAvailable()
                        if (shizukuGranted) {
                            scope.launch {
                                val ok = shizuku.grantBasicPermissions()
                                micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                Toast.makeText(context, if (ok) "Permissions granted via Shizuku!" else "Shizuku grant failed", Toast.LENGTH_SHORT).show()
                            }
                        } else if (shizukuAvailable) {
                            shizuku.requestPermission()
                        } else {
                            Toast.makeText(context, "Start Shizuku first, then tap Authorize.", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }

        // 2. Gemini Brain
        item {
            SectionCard(title = "Gemini Brain", icon = Icons.Rounded.Bolt) {
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = {
                        apiKeyDraft = it
                        scope.launch { prefs.setApiKey(it) }
                    },
                    label = { Text("Gemini API Key") },
                    placeholder = { Text("Paste key from aistudio.google.com") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle key visibility"
                            )
                        }
                    },
                    colors = textFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(12.dp))
                Text("Model", color = Color(0xFFCBD5E1), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AvailableModels.presets.forEach { option ->
                        val selected = !showCustomModelInput && settings.modelId == option.id
                        FilterChip(
                            selected = selected,
                            onClick = {
                                showCustomModelInput = false
                                customModelDraft = option.id
                                scope.launch { prefs.setModelId(option.id) }
                            },
                            label = { Text(option.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF38BDF8),
                                selectedLabelColor = Color(0xFF0F172A)
                            )
                        )
                    }
                    FilterChip(
                        selected = showCustomModelInput,
                        onClick = { showCustomModelInput = !showCustomModelInput },
                        label = { Text("Custom", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFFBBF24),
                            selectedLabelColor = Color(0xFF0F172A)
                        )
                    )
                }

                if (showCustomModelInput) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customModelDraft,
                        onValueChange = {
                            customModelDraft = it
                            scope.launch { prefs.setModelId(it) }
                        },
                        label = { Text("Custom Model Endpoint ID") },
                        singleLine = true,
                        colors = textFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(10.dp))
                ToggleRow(
                    title = "Fast Thinking Mode (Recommended)",
                    subtitle = "Sets LOW thinking level to prevent timeouts and speed up replies",
                    checked = settings.fastThinking,
                    onCheckedChange = { scope.launch { prefs.setFastThinking(it) } }
                )
            }
        }

        // 3. Voice, Hints & Controller Hotkey
        item {
            SectionCard(title = "Voice, Hints & Controller Hotkey", icon = Icons.Rounded.Gamepad) {
                ToggleRow(
                    title = "Speak Replies Aloud",
                    subtitle = "Reads Pip's answers out loud on the Accessibility audio stream",
                    checked = settings.voiceEnabled,
                    onCheckedChange = { scope.launch { prefs.setVoiceEnabled(it) } }
                )

                ToggleRow(
                    title = "Lower Game Volume While Listening / Speaking",
                    subtitle = "Lowers game media volume while keeping Pip's voice loud",
                    checked = settings.duckGameVolume,
                    onCheckedChange = { scope.launch { prefs.setDuckGameVolume(it) } }
                )

                if (settings.duckGameVolume) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, bottom = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Game Volume During Speech", color = Color(0xFF94A3B8), fontSize = 12.sp)
                            Text("${settings.duckVolumePercent}%", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = settings.duckVolumePercent.toFloat(),
                            onValueChange = { value ->
                                scope.launch { prefs.setDuckVolumePercent(value.roundToInt()) }
                            },
                            valueRange = 0f..70f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFF38BDF8),
                                activeTrackColor = Color(0xFF38BDF8),
                                inactiveTrackColor = Color(0xFF334155)
                            )
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0F172A))
                        .clickable { showVoiceList = !showVoiceList }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Pip's Voice (English)", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.5f.sp)
                        Text(activeVoiceLabel, color = Color(0xFF94A3B8), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { previewVoice(settings.voiceName) },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("🔊 Test", fontSize = 12.sp)
                    }
                }

                if (showVoiceList) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VoiceGenderFilter.entries.forEach { gf ->
                            FilterChip(
                                selected = voiceGenderFilter == gf,
                                onClick = { voiceGenderFilter = gf },
                                label = { Text(gf.label, fontSize = 11.5.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFFFBBF24),
                                    selectedLabelColor = Color(0xFF0F172A)
                                )
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = settings.voiceName == VoiceCatalog.AUTO_MALE,
                            onClick = {
                                scope.launch { prefs.setVoiceName(VoiceCatalog.AUTO_MALE) }
                                previewVoice(VoiceCatalog.AUTO_MALE)
                            },
                            label = { Text("Auto (Male)", fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF38BDF8),
                                selectedLabelColor = Color(0xFF0F172A)
                            )
                        )
                        FilterChip(
                            selected = settings.voiceName == VoiceCatalog.AUTO_FEMALE,
                            onClick = {
                                scope.launch { prefs.setVoiceName(VoiceCatalog.AUTO_FEMALE) }
                                previewVoice(VoiceCatalog.AUTO_FEMALE)
                            },
                            label = { Text("Auto (Female)", fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF38BDF8),
                                selectedLabelColor = Color(0xFF0F172A)
                            )
                        )
                        filteredVoices.forEach { choice ->
                            FilterChip(
                                selected = settings.voiceName == choice.id,
                                onClick = {
                                    scope.launch { prefs.setVoiceName(choice.id) }
                                    previewVoice(choice.id)
                                },
                                label = { Text(choice.label, fontSize = 11.5.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFF38BDF8),
                                    selectedLabelColor = Color(0xFF0F172A)
                                )
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                ToggleRow(
                    title = "Auto-Minimize Card After Answer",
                    subtitle = "Returns Pip back to the corner bubble once it finishes answering",
                    checked = settings.autoMinimizeAfterReply,
                    onCheckedChange = { scope.launch { prefs.setAutoMinimizeAfterReply(it) } }
                )
                ToggleRow(
                    title = "Auto-Minimize Card When Circling Screen",
                    subtitle = "Briefly hides Pip's window so you clearly see the glowing ring",
                    checked = settings.autoPeekPointer,
                    onCheckedChange = { scope.launch { prefs.setAutoPeekPointer(it) } }
                )
                ToggleRow(
                    title = "Full Walkthrough Mode by Default",
                    subtitle = "Off = spoiler-free gentle hints • On = step-by-step guide",
                    checked = settings.walkthroughMode,
                    onCheckedChange = { scope.launch { prefs.setWalkthroughMode(it) } }
                )
                ToggleRow(
                    title = "Use Shizuku for Exact ROM Detection",
                    subtitle = "Checks recent saves & RetroArch history automatically",
                    checked = settings.shizukuEnabled,
                    onCheckedChange = { scope.launch { prefs.setShizukuEnabled(it) } }
                )
                ToggleRow(
                    title = "Always Show Floating Bubble",
                    subtitle = "Keep Pip visible everywhere (or use the Quick Settings tile)",
                    checked = settings.alwaysShowBubble,
                    onCheckedChange = { scope.launch { prefs.setAlwaysShowBubble(it) } }
                )

                Spacer(Modifier.height(10.dp))
                Text("Controller Voice Hotkey", color = Color(0xFFCBD5E1), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HotkeyPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.hotkeyPreset == preset,
                            onClick = { scope.launch { prefs.setHotkeyPreset(preset) } },
                            label = { Text(preset.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFFFBBF24),
                                selectedLabelColor = Color(0xFF0F172A)
                            )
                        )
                    }
                }
            }
        }

        // 4. Watched Emulators & Games Header
        item {
            SectionCard(title = "Auto-Show In Emulators & Games", icon = Icons.Rounded.TouchApp) {
                OutlinedTextField(
                    value = appSearch,
                    onValueChange = { appSearch = it },
                    placeholder = { Text("Search installed emulators or games...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    colors = textFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AppListFilter.entries.forEach { f ->
                        FilterChip(
                            selected = appFilter == f,
                            onClick = { appFilter = f },
                            label = { Text(f.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF38BDF8),
                                selectedLabelColor = Color(0xFF0F172A)
                            )
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "${settings.watchedPackages.size} checked • Showing ${filteredApps.size} apps (A–Z).",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp
                )
            }
        }

        items(filteredApps, key = { it.packageName }) { app ->
            val checked = app.packageName in settings.watchedPackages
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF172033))
                    .clickable { scope.launch { prefs.toggleWatchedPackage(app.packageName) } }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { scope.launch { prefs.toggleWatchedPackage(app.packageName) } },
                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF38BDF8), checkmarkColor = Color(0xFF0F172A))
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(app.label, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text(app.packageName, color = Color(0xFF64748B), fontSize = 11.sp)
                }
            }
        }

        item { Spacer(Modifier.height(28.dp)) }
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF172033)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun StatusActionRow(
    title: String,
    subtitle: String,
    ok: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = null,
            tint = if (ok) Color(0xFF22C55E) else Color(0xFFFBBF24),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(subtitle, color = Color(0xFF94A3B8), fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = onClick,
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(actionLabel, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ToggleRow(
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
            Text(title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(subtitle, color = Color(0xFF94A3B8), fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF0F172A),
                checkedTrackColor = Color(0xFF38BDF8)
            )
        )
    }
}

@Composable
private fun textFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Color(0xFF38BDF8),
    unfocusedBorderColor = Color(0xFF334155),
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    focusedLabelColor = Color(0xFF38BDF8),
    unfocusedLabelColor = Color(0xFF94A3B8)
)