package com.eggplant.fgo

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: EggplantViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        model.refreshGames()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = amoledColors) {
                EggplantApp(model)
            }
        }
    }
}

private val PureBlack = Color(0xFF000000)
private val Hairline = Color(0xFF22222A)
private val MutedText = Color(0xFF9A9AA6)
private val IceLavender = Color(0xFFEDE9FE)
private val DeepIndigo = Color(0xFF1E1B4B)
private val DrawerWhite = Color(0xFFFFFFFF)
private val DrawerButtonBlack = Color(0xFF0A0A0A)
private val SubpageCard = Color(0xFF101014)

private val amoledColors = darkColorScheme(
    primary = IceLavender,
    onPrimary = DeepIndigo,
    primaryContainer = Color(0xFF262335),
    onPrimaryContainer = IceLavender,
    background = PureBlack,
    onBackground = Color.White,
    surface = PureBlack,
    onSurface = Color.White,
    surfaceContainer = SubpageCard,
    surfaceContainerHigh = Color(0xFF18181F),
    onSurfaceVariant = MutedText,
    outlineVariant = Hairline
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EggplantApp(model: EggplantViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val home = state.page == Page.HOME

    var pendingStorageAction by remember { mutableStateOf<PendingAction?>(null) }
    val storageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        pendingStorageAction?.let { action ->
            pendingStorageAction = null
            model.onStoragePermissionResult(action, granted)
        }
    }

    BackHandler(!home && drawer.isClosed) { model.open(Page.HOME) }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = home || drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = DrawerWhite,
                drawerContentColor = DrawerButtonBlack,
                drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                modifier = Modifier.width(290.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 16.dp)
                    ) {
                        Image(
                            painterResource(R.drawable.mashu_icon),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(38.dp).clip(CircleShape)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Eggplant",
                            color = DrawerButtonBlack,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    for (page in Page.entries.drop(1)) {
                        Button(
                            onClick = {
                                scope.launch { drawer.close() }
                                model.open(page)
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = DrawerButtonBlack,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                page.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    Button(
                        onClick = {
                            scope.launch { drawer.close() }
                            if (runCatching { uriHandler.openUri(DONATE_URL) }.isFailure) {
                                model.prompt(Prompt.Message("Donate", "Open ko-fi.com/eggplantfgo in your browser."))
                            }
                        },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DrawerButtonBlack,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Donate",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    ) {
        Scaffold(
            containerColor = PureBlack,
            topBar = {
                Column(Modifier.background(PureBlack)) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = PureBlack,
                            titleContentColor = Color.White,
                            navigationIconContentColor = Color.White,
                            actionIconContentColor = Color.White
                        ),
                        title = {
                            Text(
                                state.page.title,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        navigationIcon = {
                            if (home) {
                                IconButton(onClick = { scope.launch { drawer.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Open menu")
                                }
                            } else {
                                IconButton(onClick = { model.open(Page.HOME) }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            }
                        },
                        actions = {
                            if (home) {
                                IconButton(
                                    onClick = { model.refreshManifest(showError = true) },
                                    enabled = !state.refreshing && !state.busy
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Refresh languages")
                                }
                                IconButton(onClick = { model.open(Page.ABOUT) }) {
                                    Icon(Icons.Outlined.Info, contentDescription = "About & Credits")
                                }
                            }
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = Hairline)
                }
            }
        ) { insets ->
            key(state.page) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(PureBlack)
                        .padding(insets),
                    contentAlignment = Alignment.TopCenter
                ) {
                    if (home) {
                        val lang = state.selectedLang
                        val langSuffix = lang?.let { " (${it.label})" }.orEmpty()
                        val uiTitle = when (lang?.code) {
                            "fr" -> "UI & données du jeu$langSuffix"
                            "es" -> "UI y datos del juego$langSuffix"
                            else -> "UI & Game data$langSuffix"
                        }
                        val storyTitle = when (lang?.code) {
                            "fr" -> "Histoire$langSuffix"
                            "es" -> "Historia$langSuffix"
                            else -> "Story$langSuffix"
                        }
                        val storySubtitle = when {
                            lang == null -> "Loading available languages…"
                            !lang.hasStory -> "Not available for ${lang.label} yet"
                            lang.code == "fr" -> "Singularités 1–7, Partie 1.5, Lostbelts 1–7, OC 1–4, Chapitre Final, After-Time, Interludes & Événements"
                            lang.code == "es" -> "Singularidades 1–7, Parte 1.5, Lostbelts 1–7, OC 1–4, Capítulo Final, After-Time, Interludios y Eventos"
                            else -> "Singularities 1–7, Part 1.5, Lostbelts 1–7, OC 1–4, Final Chapter, After-Time, Interludes & Events"
                        }
                        val uiSubtitle = when {
                            lang == null -> if (state.offline) "Offline · pull or tap refresh when connected" else "Loading available languages…"
                            lang.code == "fr" -> "Infos Servants, CEs, missions, menus, etc."
                            lang.code == "es" -> "Info de Servants, CEs, misiones, menús, etc."
                            else -> "Servant info, CEs, missions, menus, etc."
                        }
                        Column(
                            Modifier
                                .widthIn(max = 580.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        ) {
                            if (state.games.size > 1) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                                    state.games.forEach { game ->
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = !state.busy) { model.selectGame(game) },
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            RadioButton(
                                                selected = game == state.game,
                                                onClick = { model.selectGame(game) },
                                                enabled = !state.busy
                                            )
                                            Text(GAME_TARGETS.getValue(game), color = Color.White, fontSize = 14.sp)
                                        }
                                    }
                                }
                                HorizontalDivider(thickness = 1.dp, color = Hairline)
                            }
                            if (state.languages.size > 1) {
                                var langExpanded by remember { mutableStateOf(false) }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 12.dp)
                                ) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(24.dp))
                                            .clickable(enabled = !state.busy) { langExpanded = !langExpanded },
                                        shape = RoundedCornerShape(24.dp),
                                        color = SubpageCard,
                                        border = BorderStroke(1.dp, Hairline)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 18.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = lang?.label ?: "Select language",
                                                color = Color.White,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Icon(
                                                imageVector = if (langExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                                contentDescription = if (langExpanded) "Hide languages" else "Show languages",
                                                tint = MutedText
                                            )
                                        }
                                    }
                                    AnimatedVisibility(visible = langExpanded) {
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 8.dp),
                                            shape = RoundedCornerShape(16.dp),
                                            color = SubpageCard,
                                            border = BorderStroke(1.dp, Hairline)
                                        ) {
                                            Column(Modifier.fillMaxWidth()) {
                                                state.languages.forEachIndexed { index, entry ->
                                                    val selected = entry.code == lang?.code
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clickable(enabled = !state.busy) {
                                                                model.selectLanguage(entry.code)
                                                                langExpanded = false
                                                            }
                                                            .padding(horizontal = 18.dp, vertical = 13.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(
                                                            text = entry.label,
                                                            color = if (selected) IceLavender else Color.White,
                                                            fontSize = 14.sp,
                                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                                        )
                                                        if (selected) {
                                                            Icon(
                                                                imageVector = Icons.Default.Check,
                                                                contentDescription = "Selected",
                                                                tint = IceLavender,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        }
                                                    }
                                                    if (index < state.languages.lastIndex) {
                                                        HorizontalDivider(thickness = 1.dp, color = Hairline)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(thickness = 1.dp, color = Hairline)
                            }
                            if (state.offline && state.manifest != null) {
                                Text(
                                    "Offline · showing saved language list",
                                    color = MutedText,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                                )
                                HorizontalDivider(thickness = 1.dp, color = Hairline)
                            }
                            PackRow(
                                pack = Pack.UI,
                                title = uiTitle,
                                subtitle = uiSubtitle,
                                state = state,
                                onAction = { model.install(Pack.UI) }
                            )
                            HorizontalDivider(thickness = 1.dp, color = Hairline)
                            if (lang == null || lang.hasStory) {
                                PackRow(
                                    pack = Pack.STORY,
                                    title = storyTitle,
                                    subtitle = storySubtitle,
                                    state = state,
                                    onAction = { model.install(Pack.STORY) }
                                )
                                HorizontalDivider(thickness = 1.dp, color = Hairline)
                            } else {
                                PackRow(
                                    pack = Pack.STORY,
                                    title = storyTitle,
                                    subtitle = storySubtitle,
                                    state = state,
                                    onAction = {}
                                )
                                HorizontalDivider(thickness = 1.dp, color = Hairline)
                            }
                        }
                    } else {
                        Column(
                            Modifier
                                .widthIn(max = 580.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            when (state.page) {
                                Page.GUIDE -> Guide()
                                Page.RESTORE -> Restore(state.busy) { model.prompt(Prompt.ConfirmRestore) }
                                Page.ABOUT -> About()
                                Page.HOME -> Unit
                            }
                        }
                    }
                }
            }
        }
    }

    state.prompt?.let {
        DialogFor(
            prompt = it,
            model = model,
            onRequestStorage = { action ->
                model.prompt(null)
                pendingStorageAction = action
                storageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        )
    }
}

@Composable
private fun PackRow(
    pack: Pack,
    title: String,
    subtitle: String,
    state: ScreenState,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 22.sp
                )
                Text(
                    subtitle,
                    color = MutedText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
            Spacer(Modifier.width(14.dp))
            Button(
                onClick = onAction,
                enabled = state.buttonEnabled(pack),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = IceLavender,
                    contentColor = DeepIndigo,
                    disabledContainerColor = Color(0xFF23222B),
                    disabledContentColor = MutedText
                ),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                modifier = Modifier.defaultMinSize(minWidth = 88.dp, minHeight = 40.dp)
            ) {
                Text(
                    state.buttonLabel(pack),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (state.active == pack) {
            Text(
                state.stage,
                color = IceLavender,
                fontSize = 12.sp
            )
            val value = state.progress
            if (value == null) {
                LinearProgressIndicator(
                    color = IceLavender,
                    trackColor = Hairline,
                    modifier = Modifier.fillMaxWidth().height(3.dp)
                )
            } else {
                val animated by animateFloatAsState(value, label = "Install progress")
                LinearProgressIndicator(
                    progress = { animated },
                    color = IceLavender,
                    trackColor = Hairline,
                    modifier = Modifier.fillMaxWidth().height(3.dp)
                )
            }
        }
    }
}

@Composable
internal fun Panel(body: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SubpageCard,
        border = androidx.compose.foundation.BorderStroke(1.dp, Hairline),
        modifier = Modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = body
        )
    }
}

@Composable
internal fun Detail(text: String) {
    Text(text, color = MutedText, fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable
internal fun Action(text: String, enabled: Boolean, action: () -> Unit) {
    Button(
        onClick = action,
        enabled = enabled,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = IceLavender,
            contentColor = DeepIndigo
        ),
        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
    ) {
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
private fun DialogFor(
    prompt: Prompt,
    model: EggplantViewModel,
    onRequestStorage: (PendingAction) -> Unit
) {
    fun close() = model.prompt(null)
    when (prompt) {
        is Prompt.Message -> AlertDialog(
            containerColor = SubpageCard,
            onDismissRequest = ::close,
            title = { Text(prompt.title, color = Color.White) },
            text = { Text(prompt.text, color = MutedText) },
            confirmButton = { TextButton(::close) { Text("OK", color = IceLavender) } }
        )
        Prompt.ConfirmRestore -> AlertDialog(
            containerColor = SubpageCard,
            onDismissRequest = ::close,
            title = { Text("Reset to Original?", color = Color.White) },
            text = {
                Text(
                    "Eggplant will close Fate/Grand Order and put back your original Japanese files.",
                    color = MutedText
                )
            },
            confirmButton = {
                TextButton({ model.restoreOriginal() }) { Text("Reset", color = IceLavender) }
            },
            dismissButton = {
                TextButton(::close) { Text("Cancel", color = MutedText) }
            }
        )
        is Prompt.StoragePermission -> AlertDialog(
            containerColor = SubpageCard,
            onDismissRequest = ::close,
            title = { Text("Storage access needed", color = Color.White) },
            text = {
                Text(
                    "Allow storage access so Eggplant can copy translation files into Fate/Grand Order.",
                    color = MutedText
                )
            },
            confirmButton = {
                TextButton({ onRequestStorage(prompt.action) }) { Text("Allow", color = IceLavender) }
            },
            dismissButton = {
                TextButton(::close) { Text("Cancel", color = MutedText) }
            }
        )
        is Prompt.Setup -> AlertDialog(
            containerColor = SubpageCard,
            onDismissRequest = ::close,
            title = { Text("Set up Shizuku", color = Color.White) },
            text = {
                Text(
                    if (prompt.authorize) "Allow Eggplant in Shizuku so it can install translations without root."
                    else "Install and start Shizuku to install translations without root.",
                    color = MutedText
                )
            },
            confirmButton = {
                TextButton({
                    if (prompt.authorize) model.authorize(prompt.action) else model.open(Page.GUIDE)
                }) {
                    Text(
                        if (prompt.authorize) "Authorize Shizuku" else "Open How to Use",
                        color = IceLavender
                    )
                }
            },
            dismissButton = {
                TextButton(::close) { Text("Cancel", color = MutedText) }
            }
        )
    }
}
