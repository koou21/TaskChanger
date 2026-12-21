package com.homeup.pixel.ui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.homeup.pixel.BuildConfig
import com.homeup.pixel.R
import com.homeup.pixel.model.ModuleStatus
import com.homeup.pixel.model.PrefsConstants
import com.homeup.pixel.model.TaskChangerConfig
import com.homeup.pixel.model.TaskLayoutType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TaskChangerTheme {
                TaskChangerScreen()
            }
        }
    }
}

@Composable
private fun TaskChangerTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@DrawableRes
private fun TaskLayoutType.previewDrawableRes(): Int = when (this) {
    TaskLayoutType.LIST -> R.drawable.preview_list
    TaskLayoutType.STACK -> R.drawable.preview_stack
    TaskLayoutType.TILT_STACK -> R.drawable.preview_tilt_stack
    TaskLayoutType.GRID -> R.drawable.preview_grid
    TaskLayoutType.CAROUSEL -> R.drawable.preview_carousel
    TaskLayoutType.MINI -> R.drawable.preview_mini
}

@SuppressLint("UnspecifiedRegisterReceiverFlag")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskChangerScreen() {
    val context = LocalContext.current
    val repo = remember(context) { PrefsRepository(context) }
    var config by remember { mutableStateOf(repo.load()) }
    var connectedLauncher by remember { mutableStateOf<String?>(null) }
    var hookGroupCount by remember { mutableStateOf(0) }
    val selfActive = remember { ModuleStatus.isSelfHookActive() || repo.isWorldReadableSupported() }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val layoutListState = rememberLazyListState()

    fun updateConfig(transform: (TaskChangerConfig) -> TaskChangerConfig) {
        val next = transform(config)
        config = next
        repo.saveAndBroadcast(next)
    }

    fun sendPing() {
        try {
            context.sendBroadcast(Intent(PrefsConstants.ACTION_PING))
        } catch (_: Throwable) {
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == PrefsConstants.ACTION_PONG) {
                    connectedLauncher = intent.getStringExtra(PrefsConstants.EXTRA_LAUNCHER_PACKAGE)
                    hookGroupCount = intent.getIntExtra(PrefsConstants.EXTRA_HOOK_COUNT, 0)
                }
            }
        }
        val filter = IntentFilter(PrefsConstants.ACTION_PONG)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        sendPing()
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    LaunchedEffect(Unit) {
        repo.saveAndBroadcast(config)
        val idx = TaskLayoutType.entries.indexOf(config.layoutType)
        if (idx > 0) {
            layoutListState.scrollToItem(idx)
        }
    }

    val cs = MaterialTheme.colorScheme
    val contentAlpha by animateFloatAsState(
        targetValue = if (config.enabled) 1f else 0.48f,
        label = "enabledAlpha"
    )

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = cs.surface,
        topBar = {
            LargeTopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Task Changer",
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                actions = {
                    LiveStatusPill(
                        isLive = connectedLauncher != null,
                        selfActive = selfActive,
                        onClick = {
                            sendPing()
                            scope.launch {
                                val msg = if (connectedLauncher != null) {
                                    "Connected to $connectedLauncher ($hookGroupCount hooks)"
                                } else {
                                    "Checking Pixel Launcher connection…"
                                }
                                snackbarHostState.showSnackbar(msg)
                            }
                        }
                    )
                    Spacer(Modifier.width(12.dp))
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = cs.surface,
                    scrolledContainerColor = cs.surfaceContainer
                ),
                scrollBehavior = scrollBehavior
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Setup notice only when module is not yet active in Pixel Launcher
            if (connectedLauncher == null) {
                item {
                    SetupWarningCard(
                        selfActive = selfActive,
                        onCheck = {
                            sendPing()
                            scope.launch {
                                snackbarHostState.showSnackbar("Checked launcher hook status")
                            }
                        }
                    )
                }
            }

            // 1. Samsung Good Lock-style Master Switch Pill (Material You tinted)
            item {
                val pillBg by animateColorAsState(
                    targetValue = if (config.enabled) cs.primaryContainer else cs.surfaceContainerHigh,
                    label = "masterBg"
                )
                val pillContent by animateColorAsState(
                    targetValue = if (config.enabled) cs.onPrimaryContainer else cs.onSurface,
                    label = "masterContent"
                )

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = pillBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp))
                        .clickable { updateConfig { it.copy(enabled = !it.enabled) } }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (config.enabled) "On" else "Off",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = pillContent
                            )
                            Text(
                                text = if (config.enabled) {
                                    "Changes apply live on your next Recents swipe"
                                } else {
                                    "Disabled • Using stock Pixel Recents"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = pillContent.copy(alpha = 0.8f)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = config.enabled,
                            onCheckedChange = { checked -> updateConfig { it.copy(enabled = checked) } }
                        )
                    }
                }
            }

            // 2. Samsung Good Lock-style Layout Type Selector with Real Screenshot Previews
            item {
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cs.surfaceContainerLow
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(contentAlpha)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Layout Type",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface
                            )
                            Surface(
                                shape = CircleShape,
                                color = cs.secondaryContainer
                            ) {
                                Text(
                                    text = config.layoutType.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                            }
                        }

                        Spacer(Modifier.height(16.dp))

                        LazyRow(
                            state = layoutListState,
                            contentPadding = PaddingValues(horizontal = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            itemsIndexed(TaskLayoutType.entries) { index, layout ->
                                LayoutScreenshotItem(
                                    layout = layout,
                                    selected = config.layoutType == layout,
                                    enabled = config.enabled,
                                    onClick = {
                                        updateConfig { it.copy(layoutType = layout) }
                                        scope.launch {
                                            layoutListState.animateScrollToItem(index)
                                        }
                                    }
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        Text(
                            text = config.layoutType.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                        )
                    }
                }
            }

            // 3. Quick Tweaks Card
            item {
                SectionLabel("Options")
                Spacer(Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cs.surfaceContainerLow
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(contentAlpha)
                ) {
                    Column {
                        ToggleRow(
                            title = "Center currently running app",
                            subtitle = if (config.centerRunningApp) {
                                "Keeps the current app centered when opening Recents"
                            } else {
                                "Auto-shifts to your previous app (One UI quick-switch)"
                            },
                            checked = config.centerRunningApp,
                            enabled = config.enabled,
                            onCheckedChange = { v -> updateConfig { it.copy(centerRunningApp = v) } }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            color = cs.outlineVariant.copy(alpha = 0.45f)
                        )
                        ToggleRow(
                            title = "Quick Close All button",
                            subtitle = "Adds a \"Close all\" pill directly in the bottom Overview bar",
                            checked = config.quickClearAll,
                            enabled = config.enabled,
                            onCheckedChange = { v -> updateConfig { it.copy(quickClearAll = v) } }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            color = cs.outlineVariant.copy(alpha = 0.45f)
                        )
                        ToggleRow(
                            title = "Hide Overview actions",
                            subtitle = "Hides Screenshot, Select & Split buttons for a cleaner look",
                            checked = config.hideOverviewActions,
                            enabled = config.enabled,
                            onCheckedChange = { v -> updateConfig { it.copy(hideOverviewActions = v) } }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            color = cs.outlineVariant.copy(alpha = 0.45f)
                        )
                        ToggleRow(
                            title = "Circular scroll",
                            subtitle = "Loops smoothly when scrolling past the first or last app",
                            checked = config.circularScroll,
                            enabled = config.enabled,
                            onCheckedChange = { v -> updateConfig { it.copy(circularScroll = v) } }
                        )
                    }
                }
            }

            // 4. Card Geometry Fine-Tuning
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionLabel("Card Geometry")
                    TextButton(
                        enabled = config.enabled,
                        onClick = {
                            updateConfig {
                                it.copy(
                                    cardScale = 1.0f,
                                    cardSpacing = 0.0f,
                                    cornerRadiusDp = -1
                                )
                            }
                        }
                    ) {
                        Text("Reset")
                    }
                }
                Card(
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = cs.surfaceContainerLow
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(contentAlpha)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SliderRow(
                            title = "Card scale",
                            valueText = "${(config.cardScale * 100).roundToInt()}%",
                            value = config.cardScale,
                            range = 0.70f..1.15f,
                            enabled = config.enabled,
                            onValueChange = { v ->
                                val snapped = (v * 20f).roundToInt() / 20f
                                updateConfig { it.copy(cardScale = snapped) }
                            }
                        )
                        SliderRow(
                            title = "Card spacing",
                            valueText = run {
                                val pct = (config.cardSpacing * 100).roundToInt()
                                if (pct > 0) "+$pct%" else "$pct%"
                            },
                            value = config.cardSpacing,
                            range = -0.30f..0.40f,
                            enabled = config.enabled,
                            onValueChange = { v ->
                                val snapped = (v * 20f).roundToInt() / 20f
                                updateConfig { it.copy(cardSpacing = snapped) }
                            }
                        )
                        SliderRow(
                            title = "Corner radius",
                            valueText = if (config.cornerRadiusDp < 0) "System" else "${config.cornerRadiusDp} dp",
                            value = if (config.cornerRadiusDp < 0) -1f else config.cornerRadiusDp.toFloat(),
                            range = -1f..40f,
                            enabled = config.enabled,
                            onValueChange = { v ->
                                val r = v.roundToInt()
                                updateConfig { it.copy(cornerRadiusDp = if (r < 0) -1 else r) }
                            }
                        )
                    }
                }
            }

            // 5. Launcher Utilities & Footer
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(vertical = 14.dp),
                        onClick = {
                            scope.launch {
                                val ok = restartLauncherWithRoot()
                                if (ok) {
                                    snackbarHostState.showSnackbar("Pixel Launcher restarted")
                                    delay(900)
                                    sendPing()
                                } else {
                                    snackbarHostState.showSnackbar(
                                        "Root access required to restart launcher automatically"
                                    )
                                }
                            }
                        }
                    ) {
                        Text("Restart Launcher")
                    }
                    OutlinedButton(
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        onClick = {
                            repo.saveAndBroadcast(config)
                            sendPing()
                            scope.launch {
                                snackbarHostState.showSnackbar("Settings synced live")
                            }
                        }
                    ) {
                        Text("Sync Live")
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Task Changer v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun LayoutScreenshotItem(
    layout: TaskLayoutType,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(
        targetValue = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
        label = "borderColor"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.5.dp else 1.dp,
        label = "borderWidth"
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) cs.primary else cs.onSurface,
        label = "labelColor"
    )
    val containerBg by animateColorAsState(
        targetValue = if (selected) cs.primaryContainer.copy(alpha = 0.35f) else cs.surfaceContainer,
        label = "itemBg"
    )

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = containerBg,
        border = BorderStroke(borderWidth, borderColor),
        modifier = Modifier
            .width(146.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(top = 10.dp, start = 10.dp, end = 10.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Real phone-framed Recents screenshot preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(9f / 19.2f)
                    .clip(RoundedCornerShape(16.dp))
                    .border(
                        width = 1.dp,
                        color = cs.outline.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(16.dp)
                    )
            ) {
                Image(
                    painter = painterResource(id = layout.previewDrawableRes()),
                    contentDescription = "${layout.title} layout preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(Modifier.height(6.dp))

            // Radio button + Layout title (Samsung Good Lock Task Changer style)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                RadioButton(
                    selected = selected,
                    onClick = if (enabled) onClick else null,
                    enabled = enabled,
                    colors = RadioButtonDefaults.colors(
                        selectedColor = cs.primary,
                        unselectedColor = cs.onSurfaceVariant
                    ),
                    modifier = Modifier.size(32.dp)
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    text = layout.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LiveStatusPill(
    isLive: Boolean,
    selfActive: Boolean,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val bg = when {
        isLive -> cs.secondaryContainer
        selfActive -> cs.tertiaryContainer
        else -> cs.errorContainer
    }
    val fg = when {
        isLive -> cs.onSecondaryContainer
        selfActive -> cs.onTertiaryContainer
        else -> cs.onErrorContainer
    }
    val label = when {
        isLive -> "Active"
        selfActive -> "Waiting"
        else -> "Inactive"
    }

    Surface(
        shape = CircleShape,
        color = bg,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = fg
            )
        }
    }
}

@Composable
private fun SetupWarningCard(
    selfActive: Boolean,
    onCheck: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val container = if (selfActive) cs.tertiaryContainer else cs.errorContainer
    val onContainer = if (selfActive) cs.onTertiaryContainer else cs.onErrorContainer

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = container,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onCheck)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(onContainer)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (selfActive) {
                        "Module loaded — waiting for Pixel Launcher"
                    } else {
                        "Module not enabled in Vector / LSPosed"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = onContainer
                )
                Text(
                    text = if (selfActive) {
                        "Swipe into Recents once or tap Restart Launcher below"
                    } else {
                        "Enable Task Changer for Pixel Launcher in Vector / LSPosed Manager"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = onContainer.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(14.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            enabled = enabled
        )
    }
}

private suspend fun restartLauncherWithRoot(): Boolean = withContext(Dispatchers.IO) {
    try {
        val process = Runtime.getRuntime().exec(
            arrayOf(
                "su",
                "-c",
                "am force-stop com.google.android.apps.nexuslauncher; am force-stop com.android.launcher3"
            )
        )
        process.waitFor() == 0
    } catch (_: Throwable) {
        false
    }
}
