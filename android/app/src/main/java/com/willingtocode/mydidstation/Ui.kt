package com.willingtocode.mydidstation

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateFormat as AndroidDateFormat
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.TimeZone

/** A pending row older than this is assumed to have never been sent. */
private const val STALE_PENDING_SECONDS = 15L * 60

/**
 * How far a pull at the end of a thread has to travel before it counts as a refresh.
 *
 * Roughly two finger-widths: far enough not to fire while flicking to the bottom, close
 * enough that it feels like a gesture rather than a hold.
 */
private const val PULL_UP_TO_REFRESH = 96

/** "12:34" style countdown to the next background poll. Internal so a test can reach it. */
internal fun countdownText(nextAt: Long?, now: Long): String? {
    if (nextAt == null) return null
    val left = nextAt - now
    if (left <= 0) return "due now"
    val secs = left / 1000
    return if (secs >= 3600) {
        String.format(Locale.US, "%dh %02dm", secs / 3600, (secs % 3600) / 60)
    } else {
        String.format(Locale.US, "%d:%02d", secs / 60, secs % 60)
    }
}

private fun durationText(millis: Long): String = String.format(Locale.US, "%.1f s", millis / 1000.0)

/** "12 Nov", for how far back the stored history actually reaches. */
private fun dayText(millis: Long): String =
    java.text.SimpleDateFormat("d MMM", Locale.US).format(java.util.Date(millis))

/**
 * The status strip, kept at the top of a list so it stays visible however many
 * rows there are. It owns its one-second tick, so only this line recomposes.
 */
@Composable
private fun SyncStatus(
    container: Container,
    summary: String?,
    revision: Long = 0,
    // True while this screen's own pull is running. A pull draws its own indicator, so the
    // corner one stands down: two spinners for one pass said the same thing twice.
    pull: Boolean = false,
) {
    val context = LocalContext.current
    var nextAt by remember { mutableStateOf<Long?>(null) }
    var oldest by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var lastProbe by remember { mutableStateOf(0L) }
    var lastOldestProbe by remember { mutableStateOf(0L) }

    // Keyed on the revision, and probing once before the loop: a pull that re-arms the alarm
    // used to leave the old countdown on screen until the old time ran out.
    LaunchedEffect(revision) {
        nextAt = withContext(Dispatchers.IO) {
            SyncWorker.nextRunMillis(context, container.settings.lastPollAt())
        }
        oldest = withContext(Dispatchers.IO) { container.sync.backfillOldestMillis() }
        lastProbe = System.currentTimeMillis()
        lastOldestProbe = lastProbe
        while (true) {
            val tick = System.currentTimeMillis()
            now = tick
            // The fill moves every poll, so how far back the store reaches is re-read on a
            // slower clock than the countdown.
            if (tick - lastOldestProbe > 30_000) {
                lastOldestProbe = tick
                oldest = withContext(Dispatchers.IO) { container.sync.backfillOldestMillis() }
            }
            val current = nextAt
            val stale = current == null || tick >= current
            // Ask again once the countdown runs out, but no more than every few
            // seconds, so an unknown schedule does not mean a query per second.
            if (stale && tick - lastProbe > 5_000) {
                lastProbe = tick
                nextAt = withContext(Dispatchers.IO) {
                    SyncWorker.nextRunMillis(context, container.settings.lastPollAt())
                }
            }
            delay(1000)
        }
    }

    val countdown = countdownText(nextAt, now)
    // One thing at a time. While a step is running the strip says what it is doing; between
    // steps it says when the next one is. Both at once read as a contradiction: "next in" is
    // about the clock and "backfilling from" is about how far the store reaches.
    val backfilling by container.sync.backfilling.collectAsState()
    val working by container.sync.working.collectAsState()
    // The spinner and the sentence have to come from the same fact. A backfill is a running
    // step, so it gets the spinner too: the strip used to name the work and show nothing
    // moving, which reads as a stalled line rather than as progress.
    val busy = working || backfilling
    val text = when {
        backfilling -> oldest?.let { "backfilling from " + dayText(it) } ?: "backfilling…"
        working -> "checking for new messages…"
        else -> listOfNotNull(summary, countdown?.let { "next in $it" })
            .takeIf { it.isNotEmpty() }
            ?.joinToString("  ·  ")
    }
    if (text != null) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy && !pull) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Whether this screen is actually in front of the user. A foreground poll must
 * stop when the app goes to the background, and Compose keeps the composition
 * alive then, so lifecycle state is the only reliable signal.
 */
@Composable
private fun isResumed(): Boolean {
    val owner = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return resumed
}

@Composable
fun MyDidStationTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}

/** Where the Texts tab is. It is the only stack with depth so far. */
sealed interface Screen {
    data object Dids : Screen
    data class Convs(val did: String) : Screen
    data class Msgs(val did: String, val convId: Long, val contact: String) : Screen
}

/** The app's top-level places. Each keeps its own stack, so Back stays inside a tab. */
enum class Tab(val label: String) {
    Texts("Texts"),
    Calls("Calls"),
    Voicemail("Voicemail"),
    Settings("Settings"),
}

/** Where the Voicemail tab is. Mailboxes first, then one mailbox's recordings. */
sealed interface VmScreen {
    data object Mailboxes : VmScreen
    data class Messages(val mailbox: String, val name: String) : VmScreen
}

/** A conversation a notification wants opened, as read from the intent. */
/** Where a notification tap asked the app to open. A mailbox tap fills [mailbox], not [did]. */
data class Target(val did: String, val contact: String, val mailbox: String = "")

@Composable
fun Root(container: Container, open: Target? = null, onConsumed: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    // Screen capture blocking follows a setting, so it is applied at the top rather than inside
    // one screen. The settings screen applies a change live; this is what makes the stored value
    // hold for texts, calls and voicemail on the next launch.
    val windowContext = LocalContext.current
    LaunchedEffect(windowContext) {
        val window = windowContext.hostActivity()?.window ?: return@LaunchedEffect
        val block = withContext(Dispatchers.IO) { container.settings.blockScreenshots() }
        if (block) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    // A tap on a voicemail notification lands on the mailbox, so the tab and its stack are
    // chosen as initial values rather than corrected after the first frame.
    var tab by remember {
        mutableStateOf(if (open?.mailbox?.isNotEmpty() == true) Tab.Voicemail else Tab.Texts)
    }
    // The Voicemail tab's own stack, so Back inside it returns to the mailbox list
    // instead of leaving the tab.
    var vm by remember {
        mutableStateOf<VmScreen>(
            open?.mailbox?.takeIf { it.isNotEmpty() }
                ?.let { VmScreen.Messages(it, "") }
                ?: VmScreen.Mailboxes,
        )
    }
    // A notification tap starts at the thread it is about, rather than flashing the
    // numbers list on the way.
    var screen by remember {
        mutableStateOf<Screen>(
            if (open != null && open.mailbox.isEmpty()) {
                Screen.Msgs(open.did, 0L, open.contact)
            } else {
                Screen.Dids
            },
        )
    }
    // Whether the Calls tab is showing the line settings rather than the history. Held here
    // because the app's own Settings page has a button that opens it, and a tab that owned
    // the flag would have to be told to switch before it could show the right page.
    var callsLines by remember { mutableStateOf(false) }
    // The thread lives in the Texts stack, so the tab has to be selected as well or it
    // would open behind whichever tab was showing.
    LaunchedEffect(open) {
        if (open != null) {
            if (open.mailbox.isNotEmpty()) {
                tab = Tab.Voicemail
                vm = VmScreen.Messages(open.mailbox, "")
            } else {
                tab = Tab.Texts
                screen = Screen.Msgs(open.did, 0L, open.contact)
            }
            onConsumed()
        }
    }

    // Lines come up on launch when calls are set up, so a call can arrive without anyone
    // having opened the Calls tab first. Nothing starts before numbers were chosen: an
    // account that only sends texts should not read the SIP side or ask for a microphone.
    var voiceReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val configured = withContext(Dispatchers.IO) {
            val settings = container.voice.apiSettings
            settings.credentials() != null && settings.numbersConfirmed
        }
        voiceReady = configured
        if (configured) container.voice.startUp()
    }
    // The microphone is asked for as soon as a call can arrive, not at the first outbound
    // call: an incoming call on a fresh install is the path that never reaches a screen
    // which would ask, and it arrived with no audio in either direction.
    MicrophonePermission(enabled = voiceReady)

    Box {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == Tab.Texts,
                        onClick = { tab = Tab.Texts },
                        icon = { Icon(Icons.Filled.Email, contentDescription = null) },
                        label = { Text(Tab.Texts.label) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Calls,
                        onClick = { tab = Tab.Calls },
                        icon = { Icon(painterResource(R.drawable.ic_dialpad), contentDescription = null) },
                        label = { Text(Tab.Calls.label) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Voicemail,
                        onClick = {
                            tab = Tab.Voicemail
                            // One mailbox means there is nothing to choose, so the tab opens its
                            // recordings directly. Back still returns to the list, and a tap from
                            // there opens it again. The store is read, not the network: on a first
                            // run with nothing stored, the list is what appears.
                            if (vm is VmScreen.Mailboxes) {
                                scope.launch {
                                    val only = withContext(Dispatchers.IO) {
                                        container.store.mailboxes()
                                    }
                                    if (only.size == 1 && vm is VmScreen.Mailboxes) {
                                        vm = VmScreen.Messages(only[0].mailbox, only[0].name)
                                    }
                                }
                            }
                        },
                        icon = { Icon(Icons.Filled.Phone, contentDescription = null) },
                        label = { Text(Tab.Voicemail.label) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Settings,
                        onClick = { tab = Tab.Settings },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text(Tab.Settings.label) },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                when (tab) {
                    Tab.Texts -> when (val current = screen) {
                        Screen.Dids -> {
                            BackHandler(enabled = false) {}
                            DidListScreen(
                                container = container,
                                onOpen = { screen = Screen.Convs(it) },
                            )
                        }

                        is Screen.Convs -> {
                            BackHandler { screen = Screen.Dids }
                            ConversationsScreen(
                                container = container,
                                did = current.did,
                                onBack = { screen = Screen.Dids },
                                onOpen = { convId, contact ->
                                    screen = Screen.Msgs(current.did, convId, contact)
                                },
                                onNew = { screen = Screen.Msgs(current.did, 0L, "") },
                            )
                        }

                        is Screen.Msgs -> {
                            // Keyed, because a notification tap can go from one thread straight
                            // to another, and the screen would otherwise keep the previous
                            // conversation's remembered state and show the wrong messages.
                            key(current.did, current.convId, current.contact) {
                                BackHandler { screen = Screen.Convs(current.did) }
                                MessagesScreen(
                                    container = container,
                                    did = current.did,
                                    conversationId = current.convId,
                                    contact = current.contact,
                                    onBack = { screen = Screen.Convs(current.did) },
                                )
                            }
                        }
                    }

                    Tab.Voicemail -> when (val current = vm) {
                        VmScreen.Mailboxes -> VoicemailScreen(
                            container = container,
                            onOpen = { mailbox, name -> vm = VmScreen.Messages(mailbox, name) },
                        )

                        is VmScreen.Messages -> {
                            BackHandler { vm = VmScreen.Mailboxes }
                            MailboxScreen(
                                container = container,
                                mailbox = current.mailbox,
                                name = current.name,
                                onBack = { vm = VmScreen.Mailboxes },
                            )
                        }
                    }

                    Tab.Calls -> VoiceCallsTab(
                        voice = container.voice,
                        showLines = callsLines,
                        onShowLines = { callsLines = it },
                    )

                    Tab.Settings -> SettingsScreen(
                        container = container,
                        onShowNumbers = { tab = Tab.Texts },
                        onOpenVoice = {
                            callsLines = true
                            tab = Tab.Calls
                        },
                    )
                }
            }
        }
        // Above the tabs, because a call is above everything: a call screen inside one tab
        // would sit under a navigation bar it cannot hang up.
        VoiceCallOverlay(container.voice)
    }
}

/**
 * The app's own chrome: the icon and the name, the same on every page.
 *
 * The section used to be named up here as well as by the selected item at the bottom, and the
 * app's identity was on one page only. A single line, 48 dp tall, so the content below starts
 * where the bar ends. The old two-line title did not fit the 64 dp it was given: it overflowed
 * and the first row of content sat 230 dp from the top of the screen.
 */
@Composable
fun AppTopBar(
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                TextButton(onClick = onBack) { Text("Back") }
                Spacer(Modifier.width(4.dp))
            }
            Box(
                modifier = Modifier.size(24.dp).clip(RoundedCornerShape(6.dp))
                    .background(colorResource(R.color.ic_launcher_background)),
                contentAlignment = Alignment.Center,
            ) {
                // The launcher foreground carries its own safe-zone padding, so it is drawn
                // larger than the box and clipped back to it.
                Image(
                    painter = painterResource(R.mipmap.ic_launcher_foreground),
                    contentDescription = null,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text("My DID Station", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            actions()
        }
    }
}

/**
 * Mailboxes, not numbers. A box can be fed by several numbers or by none, so this list
 * comes from getVoicemails and never from the DID list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicemailScreen(container: Container, onOpen: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<MailboxRow>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }

    suspend fun loadCached() {
        rows = withContext(Dispatchers.IO) { container.store.mailboxes() }
        loaded = true
    }

    suspend fun refresh() {
        // Same line the numbers list writes on a pull, so a drag can be told apart from the
        // refresh this screen does when it opens.
        android.util.Log.i("Sync", "voicemail pulled")
        busy = true
        status = null
        try {
            container.sync.refreshMailboxes()
        } catch (e: Exception) {
            status = e.message ?: "could not reach VoIP.ms"
        }
        rows = withContext(Dispatchers.IO) { container.store.mailboxes() }
        loaded = true
        busy = false
    }

    // Cached rows first, network after. The mailbox list is one request per screen open,
    // and waiting for it before drawing made a screen the app already has the data for
    // feel like it was starting from nothing every time.
    LaunchedEffect(Unit) {
        loadCached()
        refresh()
    }

    Scaffold(contentWindowInsets = WindowInsets(0),
        topBar = {
            // No refresh action here. The list pulls like every other list in the app, and a
            // button that did the same thing was the one screen that disagreed.
            AppTopBar()
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = busy,
            onRefresh = { scope.launch { refresh() } },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                status?.let {
                    Text(
                        it,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (loaded && rows.isEmpty()) {
                    Text(
                        "No mailboxes yet. They appear once the account reports them.",
                        modifier = Modifier.padding(16.dp),
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(rows, key = { it.mailbox }) { row ->
                        MailboxRowItem(row, onClick = { onOpen(row.mailbox, row.name) })
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
internal fun MailboxRowItem(row: MailboxRow, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.name.ifBlank { "Mailbox ${row.mailbox}" },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (row.newCount > 0) {
                Text(
                    if (row.newCount == 1) "1 new" else "${row.newCount} new",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        Text(
            buildString {
                append("Mailbox ")
                append(row.mailbox)
                // Numbers, plural: a box is fed by however many are routed to it, and zero
                // is a normal state rather than a bug.
                when (row.dids) {
                    0 -> append(" · no number routed")
                    1 -> append(" · 1 number")
                    else -> append(" · ${row.dids} numbers")
                }
                if (row.transcription) append(" · transcriptions on")
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * A download arrow: shaft, head and a floor line.
 *
 * Drawn here rather than pulled from `material-icons-extended`, which is a large dependency
 * for one glyph, and rather than copying Material's path data into an MIT repository. The
 * fill is black and the tint comes from [Icon], which is how the theme decides its color.
 */
private val DownloadGlyph: ImageVector by lazy {
    ImageVector.Builder(
        name = "Download",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            // The shaft.
            moveTo(10.6f, 3f)
            lineTo(13.4f, 3f)
            lineTo(13.4f, 12f)
            lineTo(10.6f, 12f)
            close()
            // The head.
            moveTo(6.8f, 10.4f)
            lineTo(12f, 16.4f)
            lineTo(17.2f, 10.4f)
            close()
            // The floor the arrow lands on.
            moveTo(5f, 18.6f)
            lineTo(19f, 18.6f)
            lineTo(19f, 21f)
            lineTo(5f, 21f)
            close()
        }
    }.build()
}

/**
 * One mailbox's recordings.
 *
 * A tap downloads a recording into the cache, and a tap on one that is already there plays it.
 * The two used to be one gesture, which meant a poke at a long recording started it out loud.
 * Export and the mark-listened write come next.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MailboxScreen(container: Container, mailbox: String, name: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<VoiceMailRow>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    // The same row the list drew to open this screen. The counts live in the store, not in the
    // navigation arguments, which is why this header used to show the name and the mailbox
    // number and nothing else.
    var summary by remember(mailbox) { mutableStateOf<MailboxRow?>(null) }
    // Which numbers this box answers for. Stored locally by discovery, so naming them costs no
    // request and cannot disagree with the account's routing.
    var handledBy by remember(mailbox) { mutableStateOf<List<String>>(emptyList()) }
    // Two flags, not one: the bar's "Checking…" and the load-more's "Loading…" are different
    // jobs, and a single flag made both appear for one action.
    var checking by remember { mutableStateOf(false) }
    var loadingOlder by remember { mutableStateOf(false) }
    val busy = checking || loadingOlder
    var loaded by remember { mutableStateOf(false) }

    // "folder/number" rather than the number alone: the API moves a message between
    // folders when it is marked listened, so the number is not an identity on its own.
    var playing by remember { mutableStateOf<String?>(null) }
    var fetching by remember { mutableStateOf<String?>(null) }
    var plan by remember { mutableStateOf(LookBack(days = 0, more = false)) }
    var paused by remember { mutableStateOf(false) }
    var playingLabel by remember { mutableStateOf("") }
    // Which recordings are already on the device. Derived from the cache rather than stored,
    // so a file the OS evicted stops claiming to be here without anything having to notice.
    var downloaded by remember { mutableStateOf<Set<String>>(emptySet()) }
    // A recording that will not play is that recording's problem, not the screen's, so the
    // failure is kept against its own row instead of being shown at the top of the list.
    var failures by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val player = remember { VoicemailPlayer() }

    // Leaving the screen has to stop the audio. Nothing else owns the player, so without
    // this a recording keeps playing over the mailbox list.
    DisposableEffect(Unit) { onDispose { player.stop() } }

    /**
     * Works out which recordings are already on the device.
     *
     * The cache is the OS's to empty, so this is recomputed rather than remembered
     * permanently: a file evicted between two visits stops showing as downloaded.
     */
    suspend fun noteDownloaded(source: List<VoiceMailRow>) {
        downloaded = withContext(Dispatchers.IO) {
            source
                .filter {
                    container.voicemailCache.existing(it.mailbox, it.date, it.callerId) != null
                }
                .map { "${it.folder}/${it.messageNum}" }
                .toSet()
        }
    }

    suspend fun loadSummary() {
        withContext(Dispatchers.IO) {
            summary = container.store.mailboxes().firstOrNull { it.mailbox == mailbox }
            handledBy = container.store.didsInMailbox(mailbox)
        }
    }

    suspend fun loadCached() {
        rows = withContext(Dispatchers.IO) { container.store.voicemails(mailbox) }
        loadSummary()
        plan = container.sync.voicemailLookBackPlan(mailbox)
        noteDownloaded(rows)
        loaded = true
    }

    suspend fun refresh() {
        // Attributable in logcat, so a drag can be told apart from the refresh that runs when
        // the screen opens.
        android.util.Log.i("Sync", "recordings pulled")
        checking = true
        status = null
        try {
            container.sync.refreshVoicemails(mailbox)
        } catch (e: Exception) {
            status = e.message ?: "could not reach VoIP.ms"
        }
        rows = withContext(Dispatchers.IO) { container.store.voicemails(mailbox) }
        plan = container.sync.voicemailLookBackPlan(mailbox)
        noteDownloaded(rows)
        loaded = true
        loadSummary()
        checking = false
    }

    /** Marks a recording heard or unheard, then re-reads the list so the marker and count move. */
    suspend fun setListened(row: VoiceMailRow, listened: Boolean) {
        // Each failure says where to look, because they are not the same problem: one means the
        // recording is gone, one means the mailbox would not answer, one means the account said no.
        when (container.sync.markVoicemailListened(row, listened)) {
            MarkOutcome.MARKED -> status = null
            MarkOutcome.NOT_IN_ANY_FOLDER ->
                status = "that recording is not in any mailbox folder now"
            MarkOutcome.MAILBOX_UNREADABLE ->
                status = "the mailbox could not be read, so nothing was marked"
            MarkOutcome.REFUSED ->
                status = "the account would not change that recording"
        }
        if (status != null) return
        // A local re-read only. The marker and the unread count come from the store, and the
        // folder move the server makes is left to the next fetch so a row that is still playing
        // keeps its identity while it plays.
        rows = withContext(Dispatchers.IO) { container.store.voicemails(row.mailbox) }
        noteDownloaded(rows)
        loadSummary()
    }

    fun toggle(row: VoiceMailRow) {
        val key = "${row.folder}/${row.messageNum}"
        if (playing == key) {
            player.stop()
            playing = null
            paused = false
            return
        }
        // Already on the device: the tap is the play. Not on the device: the tap is the
        // download, and playing is the next tap. One gesture for both meant every tap played.
        if (key in downloaded) {
            val file = container.voicemailCache.existing(row.mailbox, row.date, row.callerId)
            if (file != null) {
                player.stop()
                playing = null
                paused = false
                player.play(file) {
                    if (playing == key) {
                        playing = null
                        paused = false
                    }
                }
                playing = key
                playingLabel = row.callerId.ifBlank { "Unknown caller" }
                // A play is a read. The account is told once, here, and the same row can be
                // marked unread again by long-pressing it.
                scope.launch { setListened(row, true) }
                return
            }
            // The OS evicted it since the list was drawn, so this tap downloads it again.
            downloaded = downloaded - key
        }
        if (fetching != null) return
        player.stop()
        playing = null
        paused = false
        fetching = key
        scope.launch {
            try {
                container.sync.voicemailAudioFile(container.voicemailCache, row)
                failures = failures - key
                downloaded = downloaded + key
            } catch (e: Exception) {
                failures = failures + (key to (e.message ?: "could not fetch that recording"))
            }
            fetching = null
        }
    }

    fun loadOlder() {
        if (busy) return
        scope.launch {
            loadingOlder = true
            try {
                container.sync.voicemailLookBack(mailbox)
                rows = withContext(Dispatchers.IO) { container.store.voicemails(mailbox) }
                plan = container.sync.voicemailLookBackPlan(mailbox)
                noteDownloaded(rows)
                status = null
            } catch (e: Exception) {
                status = e.message ?: "could not load older recordings"
            }
            loadingOlder = false
        }
    }

    // Looking at a mailbox is reading it: the notification has nothing left to say, and a
    // poll that raises the count while it is on screen must not buzz about it.
    DisposableEffect(mailbox) {
        VisibleMailbox.key = mailbox
        container.notifier.cancel(mailbox)
        onDispose { if (VisibleMailbox.key == mailbox) VisibleMailbox.key = null }
    }

    LaunchedEffect(mailbox) {
        loadCached()
        refresh()
    }

    Scaffold(contentWindowInsets = WindowInsets(0),
        topBar = {
            // Back only. The recordings pull to refresh like every other list, so the button
            // that did the same thing is gone.
            AppTopBar(onBack = onBack)
        },
        bottomBar = {
            // Only while something is loaded. Skip buttons are here because a long message
            // otherwise has to be replayed from the top to hear one part of it again.
            if (playing != null) {
                Surface(tonalElevation = 3.dp) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                playingLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).padding(start = 8.dp),
                            )
                            TextButton(onClick = { player.seekBy(-5) }) { Text("−5s") }
                            TextButton(
                                onClick = {
                                    if (paused) player.resume() else player.pause()
                                    paused = !paused
                                },
                            ) {
                                Text(if (paused) "Play" else "Pause")
                            }
                            TextButton(onClick = { player.seekBy(5) }) { Text("+5s") }
                            TextButton(
                                onClick = {
                                    player.stop()
                                    playing = null
                                    paused = false
                                },
                            ) {
                                Text("Stop")
                            }
                        }
                        // The controls sat flush against the tab strip and read as part of
                        // it. A rule between them keeps the two things separate.
                        HorizontalDivider()
                    }
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = checking,
            onRefresh = { scope.launch { refresh() } },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                // Two counts, two facts. "new in mailbox" is what the provider says the whole box
                // holds, and it moves with a mailbox poll. "unread of total" is what this screen
                // has loaded, which is what the rows below can act on and what changes the moment
                // a recording is played.
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        (summary?.name ?: name).ifBlank { "Mailbox $mailbox" },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val unread = rows.count { !it.listened }
                    val oldest = rows.lastOrNull()?.date?.take(10)
                    Text(
                        buildString {
                            summary?.let { row ->
                                if (row.newCount > 0) {
                                    append(
                                        if (row.newCount == 1) "1 new" else "${row.newCount} new",
                                    )
                                    append(" in mailbox")
                                }
                            }
                            if (rows.isNotEmpty()) {
                                if (isNotEmpty()) append(" · ")
                                append("$unread unread of ${rows.size}")
                                if (oldest != null) append(" since $oldest")
                            }
                        }.ifBlank { "no recordings loaded" },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        buildString {
                            append("Mailbox ")
                            append(mailbox)
                            when (handledBy.size) {
                                0 -> append(" · no number routed")
                                1 -> append(" handles ${handledBy[0]}")
                                else -> {
                                    // Named rather than counted: the count told you a number
                                    // existed somewhere else and left you to go find it.
                                    append(" handles ")
                                    append(handledBy.joinToString(", "))
                                }
                            }
                            if (summary?.transcription == true) append(" · transcriptions on")
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                status?.let {
                    Text(
                        it,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (loaded && rows.isEmpty()) {
                    Text("No recordings in this mailbox.", modifier = Modifier.padding(16.dp))
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    // The key cannot be the message number alone. Marking a message listened
                    // moves it from INBOX to Old, so (INBOX, 1) and (Old, 1) can both exist
                    // and a bare number would give the list two identical keys.
                    items(rows, key = { "${it.folder}/${it.messageNum}" }) { row ->
                        val key = "${row.folder}/${row.messageNum}"
                        VoiceMailItem(
                            row = row,
                            playing = playing == key,
                            fetching = fetching == key,
                            downloaded = key in downloaded,
                            failure = failures[key],
                            onClick = { toggle(row) },
                            onSetListened = { listened ->
                                scope.launch { setListened(row, listened) }
                            },
                        )
                        HorizontalDivider()
                    }
                    item {
                        // Same control as the thread screen, deliberately: one window size,
                        // one label, one behaviour.
                        if (plan.more) {
                            TextButton(
                                onClick = { loadOlder() },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (loadingOlder) "Loading…" else "Load ${plan.days} more days",
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One attachment, fetched when it comes into view.
 *
 * This is what makes the fetcher real on a device: the byte cap, the type sniffing and the
 * cache all run here, against whatever the server actually sends. Drawing the image is the
 * next step; until then the line states what arrived, so a failure is legible rather than an
 * empty space where a picture should be.
 *
 * Nothing is downloaded for a bubble that is never shown, which is what keeps a poll that
 * discovers ten photos from pulling twenty megabytes.
 */
@Composable
private fun AttachmentLine(container: Container, url: String) {
    var result by remember(url) { mutableStateOf<MediaResult?>(null) }
    var expanded by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) { result = container.media.fetch(url) }

    val loaded = result as? MediaResult.Loaded
    if (loaded == null) {
        val label = when (val state = result) {
            null -> "attachment…"
            is MediaResult.Failed -> state.reason
            // Terminal, so there is no ellipsis and nothing to wait for. This is what a voice
            // note from the real account says: the vendor stored no media behind the link.
            is MediaResult.Unavailable -> state.reason
            // Only Loaded reaches the branch above, so this is unreachable but harmless.
            is MediaResult.Loaded -> "attachment"
        }
        Text(label, style = MaterialTheme.typography.labelSmall)
        return
    }

    // Images are drawn here. Audio plays here, because a voice note is the one non-image
    // attachment worth hearing in place. Everything else is handed to another app rather than
    // being reimplemented: whoever sent a video probably already has something that plays it,
    // and the system already knows what that is.
    when (loaded.type.kind) {
        MediaKind.Audio -> {
            AudioAttachmentRow(loaded)
            return
        }
        MediaKind.Video, MediaKind.Other -> {
            OpenAttachmentRow(loaded)
            return
        }
        MediaKind.Image -> Unit
    }

    // Height-capped so one tall photo cannot fill the screen and hide the conversation, and
    // fitted rather than cropped: a crop hides part of what someone sent, which is worse than
    // a smaller picture. A tap opens it whole for detail.
    AsyncImage(
        model = loaded.file,
        contentDescription = "Attachment",
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .heightIn(max = 240.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable { expanded = true },
    )
    if (expanded) {
        Dialog(
            onDismissRequest = { expanded = false },
            // Without this the dialog is inset from the screen edges, which defeats the point
            // of opening a picture larger: the margins are pixels the image cannot use.
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            // Three ways out, because each covers a case the others do not: the button is
            // visible, the background tap is what people try first, and back is what the
            // system promises. An image that fills the width leaves no background to tap.
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AsyncImage(
                    model = loaded.file,
                    contentDescription = "Attachment",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { expanded = false },
                )
                TextButton(
                    onClick = { expanded = false },
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                ) {
                    Text("Close", color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun AudioAttachmentRow(loaded: MediaResult.Loaded) {
    val player = remember { VoicemailPlayer() }
    var playing by remember { mutableStateOf(false) }
    // Nothing else owns this player, so leaving the screen has to stop it.
    DisposableEffect(Unit) { onDispose { player.stop() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = {
                if (playing) {
                    player.stop()
                    playing = false
                } else {
                    player.play(loaded.file) { playing = false }
                    playing = true
                }
            },
        ) {
            Text(if (playing) "Stop" else "Play")
        }
        Text(
            "audio · ${(loaded.file.length() + 1023) / 1024} KB",
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/**
 * Anything this app will not draw or play, offered to whatever can.
 *
 * A `content://` URI is required: passing a `file://` to another app throws on Android 7 and
 * later, and the read permission has to travel with the intent or the receiving app gets a
 * handle it is not allowed to open.
 */
@Composable
private fun OpenAttachmentRow(loaded: MediaResult.Loaded) {
    val context = LocalContext.current
    val mime = when (loaded.type) {
        MediaType.Mp4 -> "video/mp4"
        MediaType.ThreeGp -> "video/3gpp"
        MediaType.Midi -> "audio/midi"
        MediaType.Pdf -> "application/pdf"
        else -> "application/octet-stream"
    }
    val label = when (loaded.type.kind) {
        MediaKind.Video -> "video"
        else -> loaded.type.name.lowercase()
    }
    TextButton(
        onClick = {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.files",
                loaded.file,
            )
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // No handler is possible on a phone with nothing installed for the type, and that
            // is not an error worth a dialog.
            runCatching { context.startActivity(intent) }
        },
    ) {
        Text("Open $label · ${(loaded.file.length() + 1023) / 1024} KB")
    }
}

/**
 * What the caches are holding, and a way to empty them.
 *
 * Two rows because the two caches answer different questions — "can I hear that recording
 * again" and "is that picture still here" — and the sizes are read from disk rather than
 * remembered, since the OS may empty either at any time without telling us.
 */
@Composable
private fun StorageSection(container: Container) {
    val scope = rememberCoroutineScope()
    var voicemail by remember { mutableStateOf(0L to 0) }
    var attachments by remember { mutableStateOf(0L to 0) }
    var messages by remember { mutableStateOf(0 to 0L) }
    var confirmClear by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            val vm = withContext(Dispatchers.IO) {
                container.voicemailCache.sizeBytes() to container.voicemailCache.count()
            }
            val media = withContext(Dispatchers.IO) {
                container.media.sizeBytes() to container.media.count()
            }
            val stored = withContext(Dispatchers.IO) {
                container.store.messageCount() to container.store.databaseSizeBytes()
            }
            voicemail = vm
            attachments = media
            messages = stored
        }
    }

    LaunchedEffect(Unit) { reload() }

    /** Bytes as themselves, in KB, or in MB. A recording rounded to "0.0 MB" reads as empty. */
    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> {
            val megabytes = bytes / (1024.0 * 1024.0)
            if (megabytes < 10.0) {
                String.format(Locale.getDefault(), "%.1f MB", megabytes)
            } else {
                "${megabytes.toLong()} MB"
            }
        }
    }

    fun label(pair: Pair<Long, Int>): String {
        val (bytes, files) = pair
        if (files == 0) return "nothing cached"
        val count = if (files == 1) "1 file" else "$files files"
        return "${size(bytes)} · $count"
    }

    Column(Modifier.fillMaxWidth()) {
        Text("Storage", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Voicemail audio", style = MaterialTheme.typography.bodyMedium)
                Text(
                    label(voicemail),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { container.voicemailCache.clear() }
                        reload()
                    }
                },
                enabled = voicemail.second > 0,
            ) {
                Text("Clear")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Attachments", style = MaterialTheme.typography.bodyMedium)
                Text(
                    label(attachments),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { container.media.clear() }
                        reload()
                    }
                },
                enabled = attachments.second > 0,
            ) {
                Text("Clear")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Messages", style = MaterialTheme.typography.bodyMedium)
                Text(
                    when {
                        messages.first == 0 -> "nothing stored"
                        messages.first == 1 -> "1 message · ${size(messages.second)}"
                        else ->
                            "${String.format(Locale.getDefault(), "%,d", messages.first)} " +
                                "messages · ${size(messages.second)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { confirmClear = true }, enabled = messages.first > 0) {
                Text("Clear")
            }
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Clear stored messages?") },
                text = {
                    Text(
                        "Every stored message and each number's history position is deleted. " +
                            "The account, the chosen numbers and every setting stay, and the " +
                            "next poll starts a fresh first window.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmClear = false
                            scope.launch {
                                withContext(Dispatchers.IO) { container.store.clearMessages() }
                                reload()
                            }
                        },
                    ) { Text("Clear") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceMailItem(
    row: VoiceMailRow,
    playing: Boolean,
    fetching: Boolean,
    downloaded: Boolean,
    failure: String?,
    onClick: () -> Unit,
    onSetListened: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .fillMaxWidth()
                // Long press, not a button: the row already carries a tap and a download glyph,
                // and the flag is something you reach for rarely and on purpose.
                .combinedClickable(onClick = onClick, onLongClick = { menu = true })
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.callerId.ifBlank { "Unknown caller" },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                // A download glyph before the duration means the audio is on the device, so this
                // tap will be instant and will work with no network. The subtitle already
                // carries "new", so the position next to the duration keeps the two apart.
                if (downloaded) {
                    Icon(
                        DownloadGlyph,
                        contentDescription = "Downloaded",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    when {
                        fetching -> "Downloading…"
                        playing -> "Playing…"
                        failure != null -> "Can't play"
                        else -> row.duration
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                buildString {
                    append(row.date)
                    if (row.urgent) append(" · urgent")
                    if (!row.listened) append(" · new")
                    if (row.folder.isNotBlank() && row.folder != "INBOX") append(" · ${row.folder}")
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (failure != null) {
                Text(
                    failure,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (row.transcript.isNotBlank()) {
                Text(row.transcript, style = MaterialTheme.typography.bodyMedium)
            }
        }
        // The only per-recording action for now, and the one the account's own portals carry: a
        // mark that can be taken back, because a play is a read and sometimes a play is a mistake.
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(if (row.listened) "Mark unread" else "Mark listened") },
                onClick = {
                    menu = false
                    onSetListened(!row.listened)
                },
            )
        }
    }
}

/**
 * The settings the home screen needs, read once and off the main thread.
 *
 * Each of these goes through the Keystore: a binder round trip into the key store plus a file
 * read. Done inside composition, as they were, the first frame waits on hardware, and on a
 * device with a slow or unhappy Keystore that is an ANR rather than jank.
 */
private data class HomeSettings(
    val hasCredentials: Boolean,
    val customEndpoint: Boolean,
    val notificationsEnabled: Boolean,
    val notifyAsked: Boolean,
)

private suspend fun readHomeSettings(settings: Settings): HomeSettings =
    withContext(Dispatchers.IO) {
        HomeSettings(
            hasCredentials = settings.credentials() != null,
            customEndpoint = settings.usingCustomEndpoint(),
            notificationsEnabled = settings.notificationsEnabled(),
            notifyAsked = settings.notifyAsked(),
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DidListScreen(container: Container, onOpen: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val time = rememberTimeStyle()
    val now = System.currentTimeMillis() / 1000
    var rows by remember { mutableStateOf<List<DidRow>>(emptyList()) }
    var refreshing by remember { mutableStateOf(false) }
    // Bumped when a pull re-arms the background clock, so the countdown re-reads it.
    var scheduleRevision by remember { mutableStateOf(0L) }
    var status by remember { mutableStateOf<String?>(null) }
    // Read once, off the main thread. Null until it arrives, which is why every use below is
    // written to tolerate it.
    var home by remember { mutableStateOf<HomeSettings?>(null) }
    LaunchedEffect(Unit) { home = readHomeSettings(container.settings) }
    val configured = home?.hasCredentials == true

    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* the system is the record of the answer; it is re-read where it matters */ }

    suspend fun reload() {
        rows = withContext(Dispatchers.IO) { container.store.didsWithCounts() }
    }

    LaunchedEffect(Unit) {
        reload()
        if (configured && rows.isEmpty()) {
            runCatching { container.sync.discoverDids() }
            reload()
        }
    }

    // Asked once, on the first run. A messaging app that silently never notifies
    // reads as broken rather than as quiet, and Android 13 will not ask on its own.
    LaunchedEffect(home) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
        val known = home ?: return@LaunchedEffect
        if (!known.notificationsEnabled || known.notifyAsked) return@LaunchedEffect
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return@LaunchedEffect
        // One write, off the main thread: it goes through the Keystore like the reads.
        withContext(Dispatchers.IO) { container.settings.setNotifyAsked() }
        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Scaffold(contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar()
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    val started = System.currentTimeMillis()
                    android.util.Log.i("Sync", "pull started")
                    try {
                        // No discovery call here. refreshAll re-reads the numbers before it
                        // walks them, so asking first spent a second getDIDsInfo on every
                        // pull. At the API's own pace that was the longest wait of the
                        // whole gesture, and it found nothing the pass would not find.
                        val added = container.sync.refreshAll(verify = false)
                        reload()
                        // A pull is a poll, so the automatic one is spaced from the start of this
                        // gesture rather than from the clock that was already running. A gesture
                        // that took four minutes leaves five, not nine.
                        if (container.settings.backgroundCadence() ==
                            BackgroundCadence.AsOftenAsAllowed
                        ) {
                            PollAlarm.armFrom(context, started)
                            scheduleRevision++
                        }
                        status = "Refreshed ${plural(rows.size, "number")}, $added new in " +
                            durationText(System.currentTimeMillis() - started)
                    } catch (e: Exception) {
                        status = e.message ?: "refresh failed"
                    } finally {
                        // A pull abandoned by leaving the screen used to leave the indicator
                        // spinning with no work behind it.
                        refreshing = false
                        android.util.Log.i(
                            "Sync",
                            "pull finished in ${System.currentTimeMillis() - started} ms",
                        )
                    }
                }
            },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                item { SyncStatus(container, status, scheduleRevision, pull = refreshing) }
                if (!configured) {
                    item {
                        Text(
                            "Add your VoIP.ms API credentials in Settings to get started. " +
                                "SMS and MMS from every DID on your account arrive here, " +
                                "one row per number.",
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(rows, key = { it.did }) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { onOpen(row.did) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(row.did, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (!row.opened) {
                                    // Nothing is fetched until you open a number,
                                    // so there is no count to show yet, and a
                                    // zero would be a lie.
                                    "Tap to load"
                                } else {
                                    plural(row.total, "message") +
                                        if (row.unread > 0) "  ·  ${row.unread} unread" else ""
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (row.opened && row.unread > 0) {
                                    FontWeight.SemiBold
                                } else {
                                    FontWeight.Normal
                                },
                            )
                        }
                        Text(
                            if (row.lastAt > 0) {
                                When.row(row.lastAt, now, time.tz, time.locale, time.use24Hour)
                            } else {
                                ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

internal fun plural(count: Int, noun: String): String =
    if (count == 1) "1 $noun" else "$count ${noun}s"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationsScreen(
    container: Container,
    did: String,
    onBack: () -> Unit,
    onOpen: (Long, String) -> Unit,
    onNew: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val time = rememberTimeStyle()
    val now = System.currentTimeMillis() / 1000
    var rows by remember { mutableStateOf<List<ConvRow>>(emptyList()) }
    var refreshing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var older by remember { mutableStateOf(LookBack(days = 0, more = false)) }
    var loadingOlder by remember { mutableStateOf(false) }

    suspend fun reload() {
        rows = withContext(Dispatchers.IO) { container.store.conversations(did) }
    }

    suspend fun refreshOlder() {
        older = withContext(Dispatchers.IO) { container.sync.lookBackPlan(did) }
    }

    // Opening a number enrols it and pulls its first window. A number you never
    // open costs nothing, which is what keeps the first launch quick.
    LaunchedEffect(did) {
        val firstTime = withContext(Dispatchers.IO) { container.store.windowEnd(did) == 0L }
        withContext(Dispatchers.IO) { container.store.markOpened(did) }
        if (firstTime) {
            refreshing = true
            try {
                container.sync.refreshDidOrLog(did, verify = false)
            } finally {
                refreshing = false
            }
        }
        reload()
        refreshOlder()
    }

    // Foreground cadence: poll only the number you are looking at, and only while
    // this screen is in front of you. The setting is read on each tick, so a change
    // takes effect without leaving the screen.
    val resumed = isResumed()
    LaunchedEffect(did, resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) {
            val seconds = withContext(Dispatchers.IO) { container.settings.foregroundSeconds() }
            if (seconds <= 0) break
            delay(seconds * 1000L)
            val started = System.currentTimeMillis()
            val added = container.sync.refreshDidOrLog(did, verify = false)
            reload()
            refreshOlder()
            if (added > 0) {
                status = "Refreshed, $added new in " +
                    durationText(System.currentTimeMillis() - started)
            }
        }
    }

    Scaffold(contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(onBack = onBack)
        },
        floatingActionButton = {
            // Compose lives here, not in the top-level list: you are always
            // sending *from* a specific number.
            androidx.compose.material3.ExtendedFloatingActionButton(
                onClick = onNew,
                content = { Text("New message") },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    val started = System.currentTimeMillis()
                    try {
                        val added = container.sync.refreshDid(did, verify = false)
                        reload()
                        status = "Refreshed, $added new in " +
                            durationText(System.currentTimeMillis() - started)
                    } catch (e: Exception) {
                        status = e.message ?: "refresh failed"
                    } finally {
                        refreshing = false
                    }
                }
            },
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                item { SyncStatus(container, status, pull = refreshing) }
                item {
                    // The number these conversations belong to, now the bar names the app.
                    Text(
                        did,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (rows.isEmpty()) {
                    item {
                        Text(
                            "No conversations on this number yet. Pull down to check, " +
                                "or start one below.",
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(rows, key = { it.id }) { row ->
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { onOpen(row.id, row.contact) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(row.contact, style = MaterialTheme.typography.titleMedium)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (row.lastAt > 0) {
                                    Text(
                                        When.row(
                                            row.lastAt,
                                            now,
                                            time.tz,
                                            time.locale,
                                            time.use24Hour,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (row.unread > 0) {
                                    Text(
                                        "${row.unread}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (row.preview.isNotBlank()) {
                            Text(
                                row.preview,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                            )
                        }
                    }
                    HorizontalDivider()
                }
                if (older.days > 0) {
                    // Says exactly how much the tap will pull, and disappears
                    // once the two year floor is reached.
                    item {
                        TextButton(
                            enabled = !loadingOlder,
                            onClick = {
                                scope.launch {
                                    loadingOlder = true
                                    status = try {
                                        "${container.sync.lookBack(did, verify = false)} older"
                                    } catch (e: Exception) {
                                        e.message ?: "could not load older"
                                    }
                                    reload()
                                    refreshOlder()
                                    loadingOlder = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                when {
                                    loadingOlder -> "Loading…"
                                    older.more -> "Load ${older.days} more days"
                                    else -> "Load the last ${older.days} days"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The thread screen, and the composer with it: you always type in a text box at
 * the bottom while the previous messages stay visible above (the standard SMS
 * shape). A new message is the same screen with an empty thread and a "To" field
 * at the top, so nothing is lost when you start writing before choosing a
 * recipient.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesScreen(
    container: Container,
    did: String,
    conversationId: Long,
    contact: String,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val time = rememberTimeStyle()
    val now = System.currentTimeMillis() / 1000
    var to by remember { mutableStateOf(contact) }
    var resolvedContact by remember { mutableStateOf(contact) }
    var resolvedId by remember { mutableStateOf(conversationId) }
    var messages by remember { mutableStateOf<List<MsgRow>>(emptyList()) }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // A picture that has been picked and shrunk, ready to send. Held as bytes rather than as a
    // URI so the size on screen is the size that goes, and so sending does not read the file
    // again on the way out.
    var picture by remember { mutableStateOf<ByteArray?>(null) }
    var pictureUri by remember { mutableStateOf<Uri?>(null) }
    var pictureNote by remember { mutableStateOf<String?>(null) }
    // Whether the last refused send might nonetheless have reached the server. It decides the
    // wording of the card and whether trying again needs asking first.
    var errorIsUnknown by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val pickPicture = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { picked ->
        if (picked == null) return@rememberLauncherForActivityResult
        scope.launch {
            pictureNote = "preparing…"
            val encoded = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(picked)?.use { MmsEncoder.encode(it) }
                }.getOrNull()
            }
            if (encoded == null) {
                picture = null
                pictureUri = null
                pictureNote = "that picture could not be reduced to a size that sends"
            } else {
                picture = encoded
                pictureUri = picked
                pictureNote = "${encoded.size / 1024} KB"
            }
        }
    }

    suspend fun reload() {
        messages = if (resolvedId == 0L) emptyList() else withContext(Dispatchers.IO) {
            container.store.markConversationRead(resolvedId)
            container.store.messages(resolvedId)
        }
        // Pictures are only kept for rows that still exist, so a send that failed takes its
        // picture with it instead of leaving it in a map for the life of the process.
        PendingMedia.retain(messages.map { it.id }.toSet())
        // Reading it here is what makes its notification pointless.
        if (resolvedContact.isNotEmpty()) container.notifier.cancel(did, resolvedContact)
    }

    // One refresh action, used by the pull at the top and by the pull up at the end. Two
    // copies of this would drift apart the first time either grew a status message.
    val refreshNow: () -> Unit = {
        if (!refreshing) {
            scope.launch {
                refreshing = true
                // Cleared before the attempt, so a refresh that works answers whatever the last
                // one complained about. A send that timed out on this side and landed on the
                // other is exactly that case: the thread fills in and the complaint has to go
                // with it, or the pane argues with the messages under it.
                error = null
                try {
                    container.sync.refreshDid(did, verify = false)
                } catch (e: Exception) {
                    error = e.message
                } finally {
                    refreshing = false
                    reload()
                }
            }
        }
    }

    // While this thread is on screen its own arrivals stay quiet, so reading is
    // not interrupted by a notification for the thing already in front of you.
    DisposableEffect(did, resolvedContact) {
        val key = VisibleThread.of(did, resolvedContact)
        VisibleThread.key = key
        onDispose { if (VisibleThread.key == key) VisibleThread.key = null }
    }

    // A thread opens at its newest message. Keyed on the newest id rather than
    // on the list size, so rows that land above the fold never pull the view
    // away from where you are reading.
    val newestId = messages.lastOrNull()?.id
    LaunchedEffect(newestId) {
        if (newestId != null) listState.scrollToItem(messages.lastIndex)
    }

    // Same foreground cadence as the conversation list, for when you are reading a
    // thread rather than scanning it.
    val resumed = isResumed()
    LaunchedEffect(did, resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) {
            val seconds = withContext(Dispatchers.IO) { container.settings.foregroundSeconds() }
            if (seconds <= 0) break
            delay(seconds * 1000L)
            container.sync.refreshDidOrLog(did, verify = false)
            reload()
        }
    }

    // Typing a number that already has history should reveal it, not wait for send.
    // A notification tap arrives with the contact but no conversation id, so the
    // same lookup is what fills the thread in that case too.
    LaunchedEffect(to) {
        if (resolvedId != 0L) {
            reload()
            return@LaunchedEffect
        }
        val normalized = PhoneNumbers.normalizePhone(to)
        // No length rule here. A query is local, and history is the strongest evidence that a
        // destination is real: a shortcode that can reach us is a shortcode we can answer.
        if (normalized.isNotEmpty()) {
            val existing = withContext(Dispatchers.IO) {
                container.store.conversationId(did, normalized)
            }
            if (existing != 0L) {
                resolvedId = existing
                resolvedContact = normalized
            }
        }
        reload()
    }

    val sendableContact = PhoneNumbers.normalizePhone(to)
    // Existing history settles it. Something arrived from this number, so the number works,
    // and the app has no business refusing to answer it because it is shorter than a phone
    // number. The length rule only covers a destination typed into an empty thread.
    // A picture can go without a caption, and a caption can go without a picture, but not
    // neither. The API requires the message field even when there is media, so a picture sent
    // with nothing typed carries a single space rather than an empty value.
    val canSend = (resolvedId != 0L || PhoneNumbers.isSendable(to)) &&
        (draft.isNotBlank() || picture != null)

    fun send() {
        if (!canSend || sending) return
        val jpeg = picture
        val pickedUri = pictureUri
        val pickedNote = pictureNote
        val typed = draft.trim()
        val body = if (typed.isEmpty() && jpeg != null) " " else typed
        val toContact = sendableContact
        scope.launch {
            sending = true
            error = null
            errorIsUnknown = false
            draft = ""
            resolvedContact = toContact
            val now = System.currentTimeMillis() / 1000
            val pendingId = withContext(Dispatchers.IO) {
                container.store.dropStalePending(now - STALE_PENDING_SECONDS)
                container.store.insertPending(did, toContact, body, now)
            }
            resolvedId = withContext(Dispatchers.IO) {
                container.store.ensureConversation(did, toContact)
            }
            // The bubble is in the thread before the request goes out, and it can draw the
            // picture straight away because the file is registered against the row.
            if (jpeg != null && pickedUri != null) PendingMedia.put(pendingId, pickedUri)
            reload()
            try {
                if (jpeg != null) {
                    container.sync.deliverMms(did, toContact, body, jpeg, pendingId)
                } else {
                    container.sync.deliver(did, toContact, body, pendingId)
                }
                picture = null
                pictureUri = null
                pictureNote = null
            } catch (e: Exception) {
                error = e.message ?: "send failed"
                // A send that may have arrived has to say so. The row is gone either way, so
                // without this the only evidence of the attempt is a line of error text, and
                // tapping Send again could pay for the picture twice.
                errorIsUnknown = SendFailure.verdict(e) == SendVerdict.UNKNOWN
                // All of it comes back so the retry is one tap, not a re-pick. The picture has
                // to return too: Remove is refused while a send is in flight now, but a
                // failure must not depend on that to keep its own retry honest.
                draft = typed
                picture = jpeg
                pictureUri = pickedUri
                pictureNote = pickedNote
            } finally {
                reload()
                sending = false
            }
        }
    }

    Scaffold(contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(onBack = onBack)
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            // Who this thread is with. The bar used to say it, and now says the app.
            if (resolvedContact.isNotEmpty()) {
                Text(
                    resolvedContact,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (resolvedContact.isEmpty()) {
                OutlinedTextField(
                    value = to,
                    onValueChange = { to = it },
                    label = { Text("To") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                )
                Text(
                    "From $did",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = refreshNow,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                // Pull up at the end of a long thread to refresh as well. Reaching the top of
                // a conversation hundreds of messages deep just to drag it down again is a
                // long way to travel for one request, so the same action is offered where the
                // eye already is. The gesture only starts once the list is at its end, which
                // is what keeps it from firing during ordinary scrolling.
                val pullUpThreshold = with(LocalDensity.current) { PULL_UP_TO_REFRESH.dp.toPx() }
                val pullUp = remember(listState) {
                    var pulled = 0f
                    object : NestedScrollConnection {
                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            if (listState.canScrollForward || available.y >= 0f) {
                                pulled = 0f
                                return Offset.Zero
                            }
                            pulled += -available.y
                            if (pulled >= pullUpThreshold) {
                                pulled = 0f
                                refreshNow()
                            }
                            return Offset.Zero
                        }

                        override suspend fun onPreFling(available: Velocity): Velocity {
                            pulled = 0f
                            return Velocity.Zero
                        }
                    }
                }
                LazyColumn(
                    Modifier
                        .fillMaxSize()
                        .nestedScroll(pullUp)
                        .padding(horizontal = 12.dp),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                        // The day is stated once, above the first message of that day,
                        // so each bubble only has to carry a clock.
                        val day = When.day(message.sentAt, now, time.tz, time.locale)
                        val newDay = index == 0 ||
                            day != When.day(
                                messages[index - 1].sentAt,
                                now,
                                time.tz,
                                time.locale,
                            )
                        if (newDay) {
                            Text(
                                day,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (message.incoming)
                                Arrangement.Start else Arrangement.End,
                        ) {
                            Surface(
                                color = if (message.incoming)
                                    MaterialTheme.colorScheme.surfaceVariant
                                else MaterialTheme.colorScheme.primaryContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth(0.8f),
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    if (message.body.isNotBlank()) {
                                        MessageBody(
                                            text = message.body,
                                            linkColor = MaterialTheme.colorScheme.primary,
                                        )
                                    } else if (message.media.isEmpty()) {
                                        // A message that arrived with no text and no attachment is
                                        // still a message, and saying so is itself the test: an
                                        // empty bubble cannot distinguish "the API sent nothing"
                                        // from "we failed to draw it".
                                        Text(
                                            "(empty message body)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    // A picture on its way out has no server URL yet, so it is
                                    // drawn from the local file the composer registered against
                                    // this row. The guard is the absence of media rather than the
                                    // pending flag, because the row stops being pending the
                                    // moment the API answers and the server's copy only arrives
                                    // with the next poll. Until then this is what there is.
                                    if (message.media.isEmpty()) {
                                        val localPicture = PendingMedia.of(message.id)
                                        if (localPicture != null) {
                                            AsyncImage(
                                                model = localPicture,
                                                contentDescription = "Attachment being sent",
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .padding(top = 4.dp)
                                                    .heightIn(max = 240.dp)
                                                    .clip(MaterialTheme.shapes.small),
                                            )
                                        }
                                    }
                                    message.media.forEach { url ->
                                        AttachmentLine(container, url)
                                    }
                                    val status = message.carrierStatus.trim().takeIf {
                                        // Only sent messages have a meaningful status. The
                                        // vendor doc only ever attaches the field to type 0,
                                        // and on a received message "undelivered" reads as a
                                        // lie about a message you are looking at.
                                        !message.incoming &&
                                            it.isNotEmpty() &&
                                            !it.equals("Information not available", ignoreCase = true)
                                    }
                                    Text(
                                        buildString {
                                            append(
                                                if (message.pending) "Sending…"
                                                else When.clock(
                                                    message.sentAt,
                                                    time.tz,
                                                    time.locale,
                                                    time.use24Hour,
                                                )
                                            )
                                            if (status != null) append("  ·  ").append(status)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (status != null &&
                                            (status.contains("undeliver", true) ||
                                                status.contains("fail", true))
                                        ) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            Color.Unspecified
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // What went wrong, in the two shapes that call for different things. A failure
            // that cannot have reached the server offers a retry outright. One that might
            // have reached it says so, and offers the check before the resend, because the
            // pending row is already gone and a second send costs another message.
            error?.let { message ->
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        if (errorIsUnknown) {
                            "No answer from the server  ·  it may have arrived"
                        } else {
                            "Not sent  ·  nothing left the phone"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { send() },
                            enabled = canSend && !sending,
                        ) { Text(if (errorIsUnknown) "Send again" else "Retry") }
                        if (errorIsUnknown) {
                            TextButton(onClick = { refreshNow() }, enabled = !refreshing) {
                                Text("Refresh")
                            }
                        }
                    }
                }
            }

            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                // The picked picture, with the way to take it back out. The note is also where
                // a picture that would not shrink reports itself.
                if (picture != null || pictureNote != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (picture != null) "Picture ready  ·  $pictureNote" else pictureNote.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (picture != null) {
                            // Refused while the send is in flight. The bytes were captured when
                            // Send was tapped, so taking the picture back here cannot call it
                            // off: it only makes the composer disagree with the request that is
                            // already out, which is what a Remove tap during a send did on
                            // 2026-11-09. Same rule as Photo.
                            TextButton(
                                enabled = !sending,
                                onClick = {
                                    picture = null
                                    pictureUri = null
                                    pictureNote = null
                                },
                            ) { Text("Remove") }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // No storage permission: PickVisualMedia hands back a readable URI, which
                    // is the whole reason the app can attach a picture without asking for one.
                    TextButton(
                        onClick = {
                            pickPicture.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        enabled = !sending,
                    ) { Text("Photo") }
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("Message") },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                    )
                    Button(onClick = { send() }, enabled = canSend && !sending) {
                        if (sending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Sending")
                        } else {
                            Text("Send")
                        }
                    }
                }

                if (picture != null) {
                    val over = !MmsCaption.fits(draft)
                    Text(
                        "${draft.length} / ${MmsCaption.LIMIT} characters" +
                            if (over) "  ·  past the limit and the end will not arrive" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (over) MaterialTheme.colorScheme.error else Color.Unspecified,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                }
                val analysis = if (picture != null) null else Sms.analyze(draft)
                if (analysis != null) Text(
                    buildString {
                        append(analysis.units).append(" / ").append(analysis.budget)
                        if (analysis.segments > 1) append("  ·  ").append(analysis.segments).append(" parts")
                        if (analysis.encoding == SmsEncoding.UCS2) append("  ·  Unicode")
                        if (analysis.hardBreak) append("  ·  splits inside a long word")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
                if (analysis != null && analysis.segments > 1) {
                    val parts = Sms.parts(draft, analysis)
                    parts.dropLast(1).take(3).forEachIndexed { index, part ->
                        Text(
                            "${index + 1}→${index + 2}: …" +
                                part.takeLast(12).trim() + "  |  " +
                                parts[index + 1].take(12).trim() + "…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * A message body, with its links tappable and its text selectable.
 *
 * Selection is the outer container on purpose: a long press starts a selection, so
 * the handles, Copy and Select all come from the platform. A tap still reaches a
 * link inside it, because Compose resolves the link annotation before the gesture
 * becomes a selection.
 */
@Composable
private fun MessageBody(text: String, linkColor: Color) {
    val linkStyles = TextLinkStyles(
        style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
    )
    val annotated = remember(text, linkStyles) {
        buildAnnotatedString {
            append(text)
            TextLinks.find(text).forEach { range ->
                val url = TextLinks.toUrl(text.substring(range.first, range.last + 1))
                addLink(
                    LinkAnnotation.Url(url = url, styles = linkStyles),
                    range.first,
                    range.last + 1,
                )
            }
        }
    }
    SelectionContainer { Text(annotated) }
}

/** Zone, locale and the 24-hour habit, gathered once per screen. */
private data class TimeStyle(val tz: TimeZone, val locale: Locale, val use24Hour: Boolean)

@Composable
private fun rememberTimeStyle(): TimeStyle {
    val context = LocalContext.current
    return remember(context) {
        TimeStyle(
            tz = TimeZone.getDefault(),
            locale = Locale.getDefault(),
            use24Hour = AndroidDateFormat.is24HourFormat(context),
        )
    }
}

/** A label and a row of mutually exclusive choices, used for the sync cadence. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, Int>>,
    selected: Int,
    onPick: (Int) -> Unit,
    info: String? = null,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            info?.let { InfoTip(it) }
        }
        // Wrapped rather than clipped: "as often as allowed" is longer than an interval, and a
        // fourth choice that fell off the edge of the screen would be worse than none.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { (text, value) ->
                val chosen = value == selected
                TextButton(onClick = { onPick(value) }) {
                    Text(
                        text,
                        fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                        color = if (chosen) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

/**
 * The small (i) that keeps the reasoning off the screen.
 *
 * A tap opens the tooltip and a tap anywhere else closes it, because a long press is the only
 * gesture a hover-less tooltip answers to and nobody guesses that. Persistent so a paragraph stays
 * readable instead of vanishing under a thumb.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoTip(text: String) {
    val state = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = {
            PlainTooltip {
                Text(text, style = MaterialTheme.typography.bodySmall)
            }
        },
        state = state,
    ) {
        IconButton(
            onClick = { scope.launch { state.show() } },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                Icons.Outlined.Info,
                contentDescription = "About this setting",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** The activity hosting this composition. Null in a preview, where there is none. */
private fun Context.hostActivity(): Activity? {
    var context: Context? = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        val next = context.baseContext
        if (next === context) return null
        context = next
    }
    return context as? Activity
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: Container,
    onShowNumbers: () -> Unit,
    onOpenVoice: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Seeded from a snapshot read off the main thread. These six values all come out of the
    // Keystore, so initialising them during composition made the settings screen wait on
    // hardware before it could draw a single field.
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    // Both fields hold something worth keeping off a shoulder or a screenshot, so
    // they start hidden and each has its own reveal.
    var revealEmail by remember { mutableStateOf(false) }
    var revealPassword by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<Int?>(null) }
    // Bumped when a save makes the account name in the voice section stale.
    var voiceRevision by remember { mutableStateOf(0) }
    val viewFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current

    // A screenshot, a screen recording or the recents card would show which account is
    // configured and who wrote what. On unless the person turns it off, and applied live so
    // flipping the switch is the whole action.
    var blockShots by remember { mutableStateOf(true) }
    DisposableEffect(blockShots, context) {
        val window = context.hostActivity()?.window
        if (blockShots) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        // Leaving settings does not unblock: the value applies to the rest of the app too, and
        // the root screen re-applies it on the next launch.
        onDispose { }
    }
    var foreground by remember { mutableStateOf(0) }
    var background by remember { mutableStateOf(BackgroundCadence.MINUTES_FLOOR) }
    var asOftenAsAllowed by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf("") }
    // What the app is actually pointed at. It only changes when an edit is finished, so
    // a poll cannot fire at a half-typed URL.
    var activeEndpoint by remember { mutableStateOf("") }
    var showEndpoint by remember { mutableStateOf(false) }
    var notifyOn by remember { mutableStateOf(false) }
    var settingsLoaded by remember { mutableStateOf(false) }
    // Set when a stored credential was dropped because it would not open, so the fields can say
    // why the person is seeing them empty instead of appearing to have forgotten.
    var dropped by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val settings = container.settings
        val snapshot = withContext(Dispatchers.IO) {
            listOf(
                settings.email(),
                settings.foregroundSeconds().toString(),
                settings.backgroundCadence().encode(),
                settings.endpoint(),
                settings.notificationsEnabled().toString(),
                settings.blockScreenshots().toString(),
                settings.credentialsDropped().toString(),
            )
        }
        email = snapshot[0]
        foreground = snapshot[1].toInt()
        asOftenAsAllowed = snapshot[2] == BackgroundCadence.AsOftenAsAllowed.encode()
        background = snapshot[2].toIntOrNull() ?: BackgroundCadence.MINUTES_FLOOR
        endpoint = snapshot[3]
        activeEndpoint = snapshot[3]
        notifyOn = snapshot[4].toBoolean()
        blockShots = snapshot[5].toBoolean()
        dropped = snapshot[6].toBoolean()
        settingsLoaded = true
    }
    var notifyAllowed by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { notifyAllowed = it }

    fun askToNotify() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // When numbers turn up, hand focus to the button that goes to see them. That
    // also drops it from the credential fields, and the keyboard closes.
    LaunchedEffect(found) { if (found != null) viewFocus.requestFocus() }

    Scaffold(contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar()
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                // Storage's inset, kept for every section: the page reads as one column with a
                // margin wide enough that section titles and their rows line up together.
                .padding(horizontal = 32.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Sync",
                style = MaterialTheme.typography.titleMedium,
                // Hidden on purpose: long-press to reveal the endpoint override, so
                // this stays out of the way of ordinary use but is reachable when
                // pointing the app at the mock server.
                modifier = Modifier.pointerInput(Unit) {
                    detectTapGestures(onLongPress = { showEndpoint = !showEndpoint })
                },
            )
            if (showEndpoint) {
                val focus = LocalFocusManager.current
                // The store normalizes what it is given: it trims, and an empty or
                // default value clears the override. Showing what is in force rather
                // than what was typed keeps that honest.
                fun commitEndpoint() {
                    if (!settingsLoaded) return
                    if (endpoint == activeEndpoint) return
                    // The write and the read-back both go through the Keystore, so neither
                    // belongs on the thread that is drawing the screen.
                    val typed = endpoint
                    scope.launch {
                        val stored = withContext(Dispatchers.IO) {
                            container.settings.setEndpoint(typed)
                            container.settings.endpoint()
                        }
                        activeEndpoint = stored
                        endpoint = stored
                    }
                }
                // Back or leaving the screen can happen without the field losing focus
                // first, so the edit is written on the way out too. The state below has
                // to be the latest value, not the one from the composition that created
                // this effect.
                val latest = rememberUpdatedState(endpoint)
                DisposableEffect(Unit) {
                    onDispose { container.settings.setEndpoint(latest.value) }
                }
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("API endpoint") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { if (!it.isFocused) commitEndpoint() },
                )
                Text(
                    if (activeEndpoint == Settings.DEFAULT_ENDPOINT) "In force: VoIP.ms"
                    else "In force: $activeEndpoint",
                    style = MaterialTheme.typography.bodySmall,
                )
                // Focus loss alone is not enough: tapping plain text does not take focus
                // away from a text field, so an edit would sit uncommitted while the app
                // kept using the old endpoint. The button is the deliberate commit.
                TextButton(
                    onClick = {
                        commitEndpoint()
                        focus.clearFocus()
                    },
                    enabled = endpoint != activeEndpoint,
                ) {
                    Text("Use this endpoint")
                }
                Text(
                    "For the mock server, use http://10.0.2.2:8765/rest.php on an " +
                        "emulator. Only a debug build talks cleartext, and only to that " +
                        "host. Clearing the field puts it back to VoIP.ms. Credentials " +
                        "are sent to whatever is in here, so treat it as a development " +
                        "control.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                "One request per number per poll.",
                style = MaterialTheme.typography.bodySmall,
            )
            // Read before the row is built, because the timer is offered only when the grant
            // exists. A disabled fourth choice with a paragraph under it read as a broken
            // control, and a choice that is not there cannot be mistaken for one.
            var exactAlarms by remember { mutableStateOf(ExactAlarms.allowed(context)) }
            LifecycleResumeEffect(Unit) {
                val now = ExactAlarms.allowed(context)
                if (now != exactAlarms) {
                    exactAlarms = now
                    // Taking the grant away deletes the pending exact alarm, and giving it back
                    // does not restore it, so the clock has to be set again either way.
                    if (asOftenAsAllowed) SyncWorker.schedule(context, rearm = true)
                }
                onPauseOrDispose { }
            }
            // The timer is the fourth choice in this row rather than a control underneath it, so
            // it reads as another way to do the background poll and not as a separate feature.
            val asOften = -1
            ChoiceRow(
                label = "While a number is open",
                options = listOf("30 s" to 30, "60 s" to 60, "2 min" to 120, "off" to 0),
                selected = foreground,
                onPick = {
                    foreground = it
                    container.settings.setForegroundSeconds(it)
                },
                info = "Only the number on screen is polled, one request per tick, and only " +
                    "while that screen is in front of you.",
            )
            ChoiceRow(
                label = "In the background",
                // Fastest first: the timer is the reason this row exists, and the intervals read
                // as the fallbacks they are.
                options = listOfNotNull(
                    ("as often as allowed" to asOften).takeIf { exactAlarms },
                    "15 min" to 15,
                    "30 min" to 30,
                    "60 min" to 60,
                ),
                selected = if (asOftenAsAllowed) asOften else background,
                onPick = { picked ->
                    if (picked == asOften) {
                        asOftenAsAllowed = true
                        container.settings.setBackgroundCadence(
                            BackgroundCadence.AsOftenAsAllowed,
                        )
                    } else {
                        asOftenAsAllowed = false
                        background = picked
                        container.settings.setBackgroundCadence(BackgroundCadence.Minutes(picked))
                    }
                    // Re-arm so a new choice applies now, not after the interval already running.
                    SyncWorker.schedule(context, rearm = true)
                },
                info = "Polling tries every 9 minutes, which is the floor Android sets for alarms. " +
                    "The 15, 30 and 60 minute choices are WorkManager jobs, and WorkManager will " +
                    "not run one more often than every 15 minutes. Doze can still hold a wake-up " +
                    "back, so a poll can land a quarter of an hour or more after the one before. " +
                    "The timer needs the exact-alarm permission and uses more battery.",
            )
            if (!exactAlarms) {
                Text(
                    if (asOftenAsAllowed) {
                        "Exact alarms were turned off, so the next poll will be deferred."
                    } else {
                        "As often as allowed needs Android's exact-alarm permission."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { ExactAlarms.openSettings(context) }) {
                    Text("Allow exact alarms")
                }
            }

            HorizontalDivider()
            Text("Notifications", style = MaterialTheme.typography.titleMedium)
            Text(
                "One notification per conversation, replaced as more messages arrive. " +
                    "The thread you are reading never notifies, and opening a thread " +
                    "clears its notification.",
                style = MaterialTheme.typography.bodySmall,
            )
            ChoiceRow(
                label = "When a poll finds new messages",
                options = listOf("on" to 1, "off" to 0),
                selected = if (notifyOn) 1 else 0,
                onPick = {
                    notifyOn = it == 1
                    container.settings.setNotificationsEnabled(notifyOn)
                    if (notifyOn) askToNotify()
                },
            )
            if (notifyOn && !notifyAllowed) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Android is blocking notifications for this app.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { askToNotify() }) { Text("Allow") }
                }
            }

            HorizontalDivider()
            Text("Screen capture", style = MaterialTheme.typography.titleMedium)
            Text(
                "On by default. The app is hidden from screenshots, screen recordings and the " +
                    "recent-apps card, which is what stops an app you have never opened from " +
                    "capturing what is on screen. Turn it off to take a screenshot yourself, " +
                    "and turn it back on after: while it is off, anything on screen can be " +
                    "captured.",
                style = MaterialTheme.typography.bodySmall,
            )
            ChoiceRow(
                label = "Hide the app from screenshots",
                options = listOf("on" to 1, "off" to 0),
                selected = if (blockShots) 1 else 0,
                onPick = {
                    blockShots = it == 1
                    container.settings.setBlockScreenshots(blockShots)
                },
            )

            HorizontalDivider()
            StorageSection(container)

            // Calls after the sections that change often, and credentials after calls: the
            // bottom of this page is the once-only setup. The status is the same one the
            // Calls tab shows, so the two pages cannot disagree.
            HorizontalDivider()
            // Keyed so saving a new account recomposes the section instead of leaving it
            // with the previous account's name until the tab is reopened.
            key(voiceRevision) {
                VoiceSection(container, onOpenVoice, flat = true)
            }

            // Last on purpose. Credentials are entered once and then left alone, while everything
            // above is something a person adjusts. This sat at the top, which made the one section
            // that never changes the first thing on the screen.
            HorizontalDivider()
            Text("VoIP.ms API credentials", style = MaterialTheme.typography.titleMedium)
            if (dropped) {
                Text(
                    "Saved credentials could not be read, so they were cleared. Enter them again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                "Main Menu → SOAP & REST/JSON API. Enable the API, set an API password, " +
                    "and allow this device's IP if your account restricts it.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("API username (email)") },
                singleLine = true,
                visualTransformation = if (revealEmail) VisualTransformation.None
                else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                trailingIcon = {
                    TextButton(onClick = { revealEmail = !revealEmail }) {
                        Text(if (revealEmail) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("API password") },
                singleLine = true,
                visualTransformation = if (revealPassword) VisualTransformation.None
                else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(onClick = { revealPassword = !revealPassword }) {
                        Text(if (revealPassword) "Hide" else "Show")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = email.isNotBlank() && password.isNotBlank() && !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        status = null
                        found = null
                        try {
                            // commit() writes synchronously, so it belongs off the main
                            // thread. Sealing can fail when the device has no usable
                            // Keystore, so this shares the try with the network call.
                            withContext(Dispatchers.IO) {
                                container.settings.save(email, password)
                                // The call side reads the same account. When numbers were
                                // already chosen for calls, saving the credentials is what
                                // brings the lines back without opening the Calls tab.
                                if (container.voice.apiSettings.numbersConfirmed) {
                                    container.voice.startUp()
                                }
                            }
                            val count = container.sync.discoverDids()
                            found = count
                            // The voice section read the account name once. A new account
                            // is exactly when that read is stale.
                            voiceRevision++
                            status = if (count == 1) "Found 1 number." else "Found $count numbers."
                            keyboard?.hide()
                        } catch (e: Exception) {
                            status = e.message ?: "could not reach VoIP.ms"
                        }
                        busy = false
                    }
                },
            ) {
                Text(if (busy) "Checking…" else "Save and find numbers")
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            found?.let { count ->
                Button(
                    onClick = onShowNumbers,
                    modifier = Modifier.focusRequester(viewFocus),
                ) {
                    Text(if (count == 1) "View the number" else "View $count numbers")
                }
            }
        }
    }
}
