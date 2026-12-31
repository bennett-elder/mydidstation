package com.willingtocode.mydidstation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A destination inside the Settings tab, each a page of its own with Back returning here. */
enum class SettingsPage {
    Wakefulness,
    Notifications,
    Privacy,
    Storage,
    Numbers,
    Lines,
    Account,
}

/**
 * The Settings tab, reorganized into second-level pages.
 *
 * The old single scrolling page was a wall of unrelated settings. Each of these pages answers
 * one question: how often to wake, what may notify, what is private, what is stored, which
 * numbers answer, and which account is connected. Back returns to the menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: Container,
    onShowNumbers: () -> Unit,
    onOpenVoice: () -> Unit,
) {
    var page by remember { mutableStateOf<SettingsPage?>(null) }
    val context = LocalContext.current

    Scaffold(contentWindowInsets = WindowInsets(0), topBar = {
        AppTopBar(onBack = if (page != null) ({ page = null }) else null) { }
    }) { padding ->
        val current = page
        if (current == null) {
            SettingsMenu(
                onOpen = { page = it },
                modifier = Modifier.padding(padding),
            )
        } else {
            // Back closes the sub-page to the menu, matching the other tab stacks.
            BackHandler { page = null }
            SettingsSubPage(
                page = current,
                container = container,
                context = context,
                onShowNumbers = onShowNumbers,
                onOpenVoice = onOpenVoice,
                onOpenPage = { page = it },
                modifier = Modifier.padding(padding),
            )
        }
    }
}

@Composable
private fun SettingsMenu(
    onOpen: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)

        SettingsRow("Wakefulness and traffic", "How often the app wakes and what Android may do to the line") { onOpen(SettingsPage.Wakefulness) }
        SettingsRow("Notifications", "Whether texts, voicemails and incoming calls may notify") { onOpen(SettingsPage.Notifications) }
        SettingsRow("Privacy", "Whether the app is hidden from screenshots") { onOpen(SettingsPage.Privacy) }
        SettingsRow("Storage", "What the caches are holding and a way to empty them") { onOpen(SettingsPage.Storage) }
        SettingsRow("Numbers", "The DIDs on the account and where each one routes") { onOpen(SettingsPage.Numbers) }
        SettingsRow("Lines", "The sub-accounts that answer and their registrations") { onOpen(SettingsPage.Lines) }
        SettingsRow("Account", "The VoIP.ms account and resetting the app") { onOpen(SettingsPage.Account) }

        HorizontalDivider()
        Text(
            "An account connected for texts and calls is the same account everywhere. " +
                "It is managed here, under Account.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsRow(title: String, subtitle: String, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsSubPage(
    page: SettingsPage,
    container: Container,
    context: Context,
    onShowNumbers: () -> Unit,
    onOpenVoice: () -> Unit,
    onOpenPage: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(page.title(), style = MaterialTheme.typography.titleLarge)
        when (page) {
            SettingsPage.Wakefulness -> WakefulnessAndTrafficPage(container, context)
            SettingsPage.Notifications -> NotificationsPage(container, context)
            SettingsPage.Privacy -> PrivacyPage(container)
            SettingsPage.Storage -> StoragePage(container)
            SettingsPage.Numbers -> NumbersPage(container, onOpenPage)
            SettingsPage.Lines -> LinesPage(container, onOpenVoice)
            SettingsPage.Account -> AccountPage(container, onShowNumbers)
        }
    }
}

private fun SettingsPage.title(): String = when (this) {
    SettingsPage.Wakefulness -> "Wakefulness and traffic"
    SettingsPage.Notifications -> "Notifications"
    SettingsPage.Privacy -> "Privacy"
    SettingsPage.Storage -> "Storage"
    SettingsPage.Numbers -> "Numbers"
    SettingsPage.Lines -> "Lines"
    SettingsPage.Account -> "Account"
}

/** The current Sync section, plus the battery and refresh-alarm rows that are also wakefulness. */
@Composable
private fun WakefulnessAndTrafficPage(container: Container, context: Context) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SyncSection(container, context)
        HorizontalDivider()
        Text("Line wakefulness", style = MaterialTheme.typography.titleMedium)
        WakefulnessRows(container.voice)
    }
}

/** Three independent toggles, each separate from the OS permission. */
@Composable
private fun NotificationsPage(container: Container, context: Context) {
    val settings = container.settings
    var texts by remember { mutableStateOf(settings.notificationsEnabled()) }
    var voicemails by remember { mutableStateOf(settings.voicemailNotificationsEnabled()) }
    var calls by remember { mutableStateOf(settings.incomingCallNotificationsEnabled()) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Each kind of notification can be muted here, independently of the others and of " +
                "Android's own notification permission.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ToggleRow(
            "Texts",
            "New messages, one notification per conversation.",
            checked = texts,
            onChecked = {
                texts = it
                container.settings.setNotificationsEnabled(it)
            },
        )
        ToggleRow(
            "Voicemails",
            "New recordings in your mailboxes.",
            checked = voicemails,
            onChecked = {
                voicemails = it
                container.settings.setVoicemailNotificationsEnabled(it)
            },
        )
        ToggleRow(
            "Incoming calls",
            "Ringing and the call screen. Off means calls are not announced at all: no ring, " +
                "no call dialog, no microphone prompt. The caller hears it ring out. Outbound " +
                "calls are unaffected.",
            checked = calls,
            onChecked = {
                calls = it
                container.settings.setIncomingCallNotificationsEnabled(it)
            },
        )
    }
}

@Composable
private fun ToggleRow(label: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = checked, onCheckedChange = onChecked)
            Column(Modifier.padding(start = 12.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
/** The polling cadence and the API endpoint, which decide how often the app wakes and talks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SyncSection(container: Container, context: Context) {
    val scope = rememberCoroutineScope()
    var foreground by remember { mutableStateOf(container.settings.foregroundSeconds()) }
    var background by remember { mutableStateOf(BackgroundCadence.MINUTES_FLOOR) }
    var asOftenAsAllowed by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf("") }
    var activeEndpoint by remember { mutableStateOf("") }
    var showEndpoint by remember { mutableStateOf(false) }
    var settingsLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val settings = container.settings
        val snapshot = withContext(Dispatchers.IO) {
            listOf(
                settings.foregroundSeconds().toString(),
                settings.backgroundCadence().encode(),
                settings.endpoint(),
            )
        }
        foreground = snapshot[0].toInt()
        asOftenAsAllowed = snapshot[1] == BackgroundCadence.AsOftenAsAllowed.encode()
        background = snapshot[1].toIntOrNull() ?: BackgroundCadence.MINUTES_FLOOR
        endpoint = snapshot[2]
        activeEndpoint = snapshot[2]
        settingsLoaded = true
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "One request per number per poll.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    }
}

/** The account: credentials, and returning the app to its original state. */
@Composable
internal fun AccountSection(container: Container, onShowNumbers: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var revealEmail by remember { mutableStateOf(false) }
    var revealPassword by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<Int?>(null) }
    var dropped by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val settings = container.settings
        val snapshot = withContext(Dispatchers.IO) {
            listOf(settings.email(), settings.credentialsDropped().toString())
        }
        email = snapshot[0]
        dropped = snapshot[1].toBoolean()
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "The API password is the only stored secret, sealed with this device's Keystore.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        withContext(Dispatchers.IO) {
                            container.settings.save(email, password)
                            if (container.voice.apiSettings.linesConfirmed) {
                                container.voice.startUp()
                            }
                        }
                        val count = container.sync.discoverDids()
                        found = count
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
            Button(onClick = onShowNumbers, modifier = Modifier.fillMaxWidth()) {
                Text(if (count == 1) "View the number" else "View $count numbers")
            }
        }
        // Back to the very first launch: removes the account, the chosen numbers and every
        // registration, and clears the fields below so the screen shows what actually happened.
        TextButton(
            onClick = {
                container.voice.resetToOutOfBox()
                email = ""
                password = ""
                status = null
                found = null
                dropped = false
            },
        ) { Text("Reset app to its original state") }
    }
}

@Composable
private fun PrivacyPage(container: Container) {
    var blockShots by remember { mutableStateOf(container.settings.blockScreenshots()) }
    var namesOnly by remember { mutableStateOf(container.voice.namesOnly.value) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ToggleRow(
            "Block screen capture",
            "Hides the app from screenshots, screen recordings and the recent-apps card.",
            checked = blockShots,
            onChecked = {
                blockShots = it
                container.settings.setBlockScreenshots(it)
            },
        )
        ToggleRow(
            "Show names without numbers",
            "Hides numbers behind their local names and descriptions everywhere in the app. " +
                "A number with no name still shows the number. The same names Contacts provide " +
                "later appear here automatically.",
            checked = namesOnly,
            onChecked = {
                namesOnly = it
                container.voice.setNamesOnly(it)
            },
        )
    }
}

@Composable
private fun StoragePage(container: Container) {
    StorageSection(container)
}

@Composable
private fun NumbersPage(container: Container, onOpenPage: (SettingsPage) -> Unit) {
    val voice = container.voice
    val settings = voice.apiSettings
    val dids by voice.dids.collectAsState()
    val accounts by voice.accounts.collectAsState()
    val resolved by voice.resolvedPop.collectAsState()
    val working = voice.provision.collectAsState().value as? ProvisionState.Working
    // Per-DID incoming-POP drafts. Blank means "leave the account's assigned POP alone".
    var popDrafts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "These are DIDs (direct inward dialing numbers) on the account. Each one routes " +
                "somewhere: to a line that answers here, to voicemail, or elsewhere. The name " +
                "shown is local to this phone and never written to the account. Set each " +
                "number's incoming POP below, then Apply once to write them all.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { voice.refreshAccount() }) { Text("Reload") }

        if (dids.isEmpty()) {
            Text(
                "This account has no numbers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        dids.forEach { did ->
            NumbersSection(
                container = container,
                did = did,
                accounts = accounts,
                resolved = resolved,
                pop = popDrafts[did.number] ?: "",
                onPop = { pop ->
                    popDrafts = if (pop.isBlank()) popDrafts - did.number else popDrafts + (did.number to pop)
                },
            )
        }

        // One Apply commits every per-DID incoming-POP draft as a single serialized server
        // action. The selectors are drafts until this is pressed.
        TextButton(
            onClick = { voice.applyDidPops(popDrafts) },
            enabled = working == null && popDrafts.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Apply") }

        HorizontalDivider()

        TextButton(onClick = { onOpenPage(SettingsPage.Lines) }) {
            Text("Manage the lines these route to")
        }
    }
}

@Composable
private fun LinesPage(container: Container, onOpenVoice: () -> Unit) {
    val voice = container.voice
    val accounts by voice.accounts.collectAsState()
    val accountState by voice.accountState.collectAsState()

    // The lines list is loaded on demand: nothing else in this flow guarantees the
    // sub-accounts have been read before this page opens. Same for the POP list, so the
    // connection-POP pickers have choices even when no line has registered yet.
    LaunchedEffect(Unit) {
        if (voice.accounts.value.isEmpty()) voice.loadAccounts()
        if (voice.servers.value.isEmpty()) voice.loadServers()
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        VoiceSection(container, onOpenVoice, flat = false)
        HorizontalDivider()
        when {
            accounts.isNotEmpty() -> Unit
            accountState is AccountListState.Loading ->
                Text(
                    "Reading the sub-accounts…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            accountState is AccountListState.Failed -> {
                val reason = (accountState as AccountListState.Failed).reason
                Text(
                    // A failed read is not an empty account, so the page says that
                    // instead of pretending the sub-accounts do not exist.
                    "Could not reach VoIP.ms to list the sub-accounts ($reason)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            else -> Text(
                "No sub-accounts on this account yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinesContent(voice)
        Text(
            "New lines are created here once the account can add a sub-account.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NumbersSection(
    container: Container,
    did: Did,
    accounts: List<SubAccount>,
    resolved: Map<String, String?>,
    pop: String,
    onPop: (String) -> Unit,
) {
    val localNames by container.voice.didLocalNames.collectAsState()
    val namesOnly by container.voice.namesOnly.collectAsState()
    val localName = localNames[did.number].orEmpty()
    // The seed for the local rename field, and the fallback display name. The DID note is
    // the web portal's editable field and beats the city/rate-center description when a
    // person has filled it in; the description is only the fallback when both the local
    // name and the note are empty.
    val seedName = localName.ifBlank { did.note.ifBlank { did.description } }
    val displayName = localName.ifBlank { did.note.ifBlank { did.description } }
    var editingName by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf(seedName) }

    Section(
        title = if (namesOnly) {
            container.voice.labelForNumber(did.number, did.description, did.note)
        } else {
            listOfNotNull(
                prettyNumber(did.number),
                displayName.ifBlank { null },
            ).joinToString(" · ")
        },
    ) {
        RoutingPicker(
            routing = did.routing,
            accounts = accounts,
            container = container,
            onPick = { newRouting ->
                container.voice.setDidRouting(did.number, newRouting)
            },
        )
        ServerPicker(
            servers = container.voice.servers.collectAsState().value,
            selected = pop.ifBlank { did.pop },
            onSelect = onPop,
            enabled = true,
            // The incoming POP is a real assignment, so "Automatic" means the number's own
            // assigned POP rather than a blank draft.
            allowAutomatic = true,
        )
        // Where this number's calls enter, against the POP its line actually registered on.
        // The verdict is drawn here (it was built and tested but never rendered), so a number
        // whose incoming POP disagrees with its line's connection says so in red instead of
        // only in the section below.
        val enabledLines by container.voice.enabledLines.collectAsState()
        val linePop = did.routedAccount?.let { resolved[it.lowercase()] }
        val lineEnabled = did.routedAccount?.lowercase()?.let { it in enabledLines } ?: false
        val verdict = popVerdict(pop.ifBlank { did.pop }, linePop)
        val verdictText = when {
            did.routedAccount == null -> "not routed to a line, so nothing rings here"
            !lineEnabled -> "the ${displayName} line is not enabled here, so calls won't ring"
            verdict is PopVerdict.Unknown -> "POP not checked yet"
            verdict is PopVerdict.Match -> "incoming calls enter on POP ${did.pop}, matching this line's connection"
            verdict is PopVerdict.Mismatch -> "enters via POP ${verdict.didPop} but this line is on POP ${verdict.registeredPop} — incoming calls will not ring"
            else -> "POP not checked yet"
        }
        Text(
            verdictText,
            style = MaterialTheme.typography.bodySmall,
            color = when (verdict) {
                PopVerdict.Unknown -> MaterialTheme.colorScheme.onSurfaceVariant
                PopVerdict.Match -> MaterialTheme.colorScheme.onSurfaceVariant
                is PopVerdict.Mismatch -> MaterialTheme.colorScheme.error
            },
        )
        if (editingName) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text("Local name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    container.voice.setDidLocalName(did.number, nameDraft)
                    editingName = false
                }) { Text("Save") }
                TextButton(onClick = { editingName = false }) { Text("Cancel") }
            }
        } else {
            Text(
                if (displayName.isBlank()) "no name yet · tap to name locally"
                else "local name: $displayName · tap to rename locally",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable { editingName = true; nameDraft = seedName },
            )
        }
    }
}

/** A dropdown of where a DID can route: each line, voicemail, or none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutingPicker(
    routing: String,
    accounts: List<SubAccount>,
    container: Container,
    onPick: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // The mailbox list is read from the local store, which polls have filled; reading it
    // on the main thread would be a database query in composition.
    var mailboxes by remember { mutableStateOf<List<MailboxRow>>(emptyList()) }
    LaunchedEffect(Unit) {
        mailboxes = withContext(Dispatchers.IO) { container.store.mailboxes() }
    }
    val current = when {
        routing.startsWith("account:") -> {
            val name = routing.removePrefix("account:")
            accounts.firstOrNull { it.account == name }?.label ?: name
        }
        routing.startsWith("vm:") -> "Voicemail ${routing.removePrefix("vm:")}"
        routing.isBlank() -> "None"
        else -> routing
    }
    Column(Modifier.fillMaxWidth()) {
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
            OutlinedTextField(
                value = current,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = { Text("Routes to") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("None") }, onClick = { onPick(""); expanded = false })
                accounts.forEach { sub ->
                    DropdownMenuItem(
                        text = { Text("Line: ${sub.label}") },
                        onClick = { onPick("account:${sub.account}"); expanded = false },
                    )
                }
                mailboxes.forEach { box ->
                    DropdownMenuItem(
                        text = { Text("Voicemail: ${box.name.ifBlank { box.mailbox }}") },
                        onClick = { onPick("vm:${box.mailbox}"); expanded = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountPage(container: Container, onShowNumbers: () -> Unit) {
    AccountSection(container, onShowNumbers)
}

