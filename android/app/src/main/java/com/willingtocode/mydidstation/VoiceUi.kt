package com.willingtocode.mydidstation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ColumnScope
import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Alignment
import android.content.pm.ApplicationInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import kotlinx.coroutines.delay
import java.util.Date
import java.util.Locale


/**
 * The mock switch, on both screens that need it.
 *
 * It belongs on the front door as well as in Settings, because it decides where the app talks
 * before any credentials exist. Leaving it only in Settings made the mock unreachable: Settings
 * is behind Connect, and Connect needs an endpoint that answers.
 *
 * Debug builds only. When it is on the label says so, because a mock session that looks like a
 * real one is how a test result gets mistaken for a real one.
 */
@Composable
private fun MockServerSwitch(pathfinder: Voice) {
    val context = LocalContext.current
    if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
    val settings = pathfinder.apiSettings
    var mock by remember { mutableStateOf(settings.useMock) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = mock,
            onCheckedChange = { on ->
                mock = on
                settings.useMock = on
                // Only worth reading once there is an account to read. Before that the switch
                // has already done its job by moving the endpoint.
                if (settings.credentials() != null) pathfinder.refreshAccount()
            },
        )
        Text(
            if (mock) "Using the mock on this machine, not the account" else "Use the mock server",
            style = MaterialTheme.typography.bodyMedium,
            color = if (mock) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The front door: two fields and one button, and the provider does the rest. */
@Composable
internal fun ConnectPage(pathfinder: Voice, onConnected: () -> Unit) {
    val settings = pathfinder.apiSettings
    var email by remember { mutableStateOf(settings.apiEmail()) }
    var secret by remember { mutableStateOf("") }

    Column(
        // The tab above already sits inside the app's insets, so only the keyboard needs
        // room here. Scrolling keeps Connect reachable while it is open.
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Set up calling", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Sign in with the VoIP.ms account email and an API password. The API password is " +
                "created in the portal and is not the login password.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Account email") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = secret,
            onValueChange = { secret = it },
            label = { Text("API password") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        MockServerSwitch(pathfinder)
        Button(
            onClick = {
                settings.saveApi(email, secret)
                // No read here: signing in flips the signed-in state, and the launch effect
                // reads the account once. Doing both made two identical reads.
                secret = ""
                onConnected()
            },
            enabled = email.isNotBlank() && secret.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Connect") }
        Text(
            "The password is sealed with a key held by this device's Keystore. It is never " +
                "written in the clear and never leaves the phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { pathfinder.refreshAccount() }) {
            Text("Already connected: reload the account")
        }
        val log by pathfinder.log.collectAsState()
        if (log.isNotEmpty()) {
            Text(
                log.last(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** (123) 456-7890, from whatever the API reports. */
private fun prettyNumber(raw: String): String = when {
    raw.length == 11 && raw.startsWith("1") ->
        "(${raw.substring(1, 4)}) ${raw.substring(4, 7)}-${raw.substring(7)}"
    raw.length == 10 -> "(${raw.substring(0, 3)}) ${raw.substring(3, 6)}-${raw.substring(6)}"
    else -> raw
}

/**
 * Where a number actually goes, in words a person can act on. Internal identifiers do not
 * appear here: a sub-account name like `100000_XYZ` reads as a fault, not as an answer.
 */
private fun routingLabel(did: Did): String = when {
    did.routedAccount != null -> "Answers on this phone"
    did.routing.startsWith("vm:") -> "Goes to voicemail"
    did.routing.startsWith("fwd:") -> "Forwards to ${prettyNumber(did.routing.removePrefix("fwd:"))}"
    did.routing.startsWith("sys:") -> "Answered automatically"
    did.routing.isBlank() -> "No routing set"
    else -> "Routed elsewhere"
}

/** A line's state, in the few words a list row can carry. */
private fun lineLabel(state: LineState?): String? = when (state) {
    null -> null
    LineState.Idle -> "idle"
    is LineState.Preparing -> state.step
    // No grant in seconds. The row above the list already says what is left of it in words
    // ("renews in 59 min"), and the same fact twice in two units reads as two facts.
    is LineState.Registered -> "registered"
    is LineState.Failed -> state.reason
    LineState.Stopped -> "stopped"
}

/** The one list that matters, shared by onboarding and by Settings. */
@Composable
private fun NumbersList(
    pathfinder: Voice,
    selected: Set<String>,
    enabled: Boolean = true,
    onChange: (Set<String>) -> Unit,
) {
    val dids by pathfinder.dids.collectAsState()
    val lines by pathfinder.activeLines.collectAsState()
    val fetching by pathfinder.fetching.collectAsState()
    val fetchError by pathfinder.fetchError.collectAsState()

    fetchError?.let {
        Text(
            "Could not read the account: $it",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    for (did in dids) {
        val canRing = did.routedAccount != null
        val lineState = lines.firstOrNull { it.account.equals(did.routedAccount, true) }
            ?.state?.collectAsState()?.value
        Card(
            onClick = {
                if (enabled && canRing) {
                    onChange(
                        if (selected.contains(did.number)) {
                            selected - did.number
                        } else {
                            selected + did.number
                        },
                    )
                }
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = selected.contains(did.number),
                    enabled = enabled && canRing,
                    onCheckedChange = { on ->
                        if (canRing) {
                            onChange(if (on) selected + did.number else selected - did.number)
                        }
                    },
                )
                Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(prettyNumber(did.number), style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(
                            routingLabel(did),
                            lineLabel(lineState),
                            did.description.ifBlank { null },
                        ).joinToString(" \u00b7 "),
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            !canRing || lineState is LineState.Failed ->
                                MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
    if (dids.isEmpty() && !fetching && fetchError == null) {
        Text(
            "This account has no numbers.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The one-time setup, full screen, with no tabs. It is a decision, not a destination: make
 * it and the app is a phone. Afterwards the same list lives in Settings for adjustments.
 */
@Composable
internal fun OnboardingScreen(pathfinder: Voice, onFinished: () -> Unit) {
    val provision by pathfinder.provision.collectAsState()
    val lines by pathfinder.activeLines.collectAsState()
    val settings = pathfinder.apiSettings
    var selected by remember { mutableStateOf(settings.selectedDids) }
    val fetchError by pathfinder.fetchError.collectAsState()
    val fetching by pathfinder.fetching.collectAsState()
    val working = provision as? ProvisionState.Working
    val failed = provision as? ProvisionState.Failed

    // Registering is the finish line: once every chosen line is up, the setup is over and
    // this screen is never seen again unless Settings is reset.
    val allUp = lines.isNotEmpty() && lines.all {
        it.state.collectAsState().value is LineState.Registered
    }
    LaunchedEffect(allUp) {
        if (allUp) {
            settings.numbersConfirmed = true
            onFinished()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(top = 32.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Which numbers answer here?", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Choose the numbers this phone should pick up. You can change them later from " +
                "Lines, on this screen.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Numbers routed somewhere else are shown, but cannot be chosen until the " +
                "routing changes in the VoIP.ms portal.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { pathfinder.refreshAccount() }, enabled = working == null && !fetching) { Text("Reload") }
            TextButton(
                onClick = {
                    val all = pathfinder.dids.value
                        .filter { it.routedAccount != null }
                        .map { it.number }
                        .toSet()
                    selected = all
                    pathfinder.selectDids(all)
                    pathfinder.answerOnSelected()
                },
                enabled = working == null && !fetching,
            ) { Text("Select all") }
        }
        NumbersList(pathfinder, selected, enabled = working == null && !fetching) { next ->
            selected = next
            pathfinder.selectDids(next)
        }
        if (working != null || fetching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                (working?.let { "${it.step}… " } ?: "Reading your numbers… ") +
                    "Each step asks the provider for something, so allow up to a minute.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // The technical reason goes to the log. A person needs to know what to do next.
        fetchError?.let {
            Text(
                "Could not read the account. Press Reload to try again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        failed?.let {
            Text(
                "Could not set this up: ${it.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Button(
            onClick = { pathfinder.answerOnSelected() },
            enabled = selected.isNotEmpty() && working == null && !fetching,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Start answering") }
    }
}

/** One sentence, because the state has to be legible from across a room. */
private fun stateLabel(state: PathState): String = when (state) {
    PathState.Unregistered -> "Not registered"
    is PathState.Registering -> "Registering"
    is PathState.Registered -> "Ready, registered for ${state.grantedSeconds} s"
    is PathState.RegistrationFailed -> "Not registered: ${state.reason}"
    is PathState.Dialing -> "Calling ${prettyNumber(state.number)}"
    is PathState.Ringing -> "Ringing"
    is PathState.Connected -> if (!state.audio) {
        // Connected with no media is a call where neither side can hear anything, and saying
        // so is the difference between a fault and "the far end is silent".
        "In a call, but the microphone would not start, so there is no audio either way"
    } else {
        "In a call, ${state.codec}${if (state.encrypted) ", encrypted" else ""}"
    }
    is PathState.Ended -> "Call ended: ${state.reason}"
    is PathState.Failed -> "Failed: ${state.reason}"
}

/**
 * What the dial page says about answering, in one line.
 *
 * A call in progress wins, because that is what the person is looking at. Otherwise this is
 * the lines' registration, which is the only thing that decides whether a call can reach
 * this phone.
 */
/**
 * What one line is doing, in words with evidence behind them.
 *
 * "Ready." was a summary of a count, so a line that had registered an hour ago and one that
 * had failed were the same sentence. This names the transport, the server and what is left of
 * the grant, or the reason there is none.
 */
internal fun lineStanding(
    state: LineState?,
    transport: String,
    host: String,
    now: Long = System.currentTimeMillis(),
): String = when (state) {
    null -> "Not started."
    is LineState.Registered -> {
        val left = (state.atMillis + state.grantedSeconds * 1000L - now).coerceAtLeast(0L)
        val minutes = left / 60_000L
        val when_ = if (minutes >= 1) "renews in $minutes min" else "renews shortly"
        "Registered over $transport to $host, $when_."
    }
    is LineState.Preparing -> "Registering: ${state.step}"
    is LineState.Failed -> "Not registered: ${state.reason}"
    LineState.Stopped -> "Stopped."
    LineState.Idle -> "Idle."
}

internal fun agreementLabel(agreement: Voice.Agreement?): String = when (agreement) {
    null, Voice.Agreement.Unknown -> "provider: not asked yet"
    Voice.Agreement.Checking -> "provider: asking…"
    is Voice.Agreement.Agrees -> {
        val where = listOfNotNull(agreement.transport, agreement.server)
        if (where.isEmpty()) "provider agrees" else "provider agrees (${where.joinToString(", ")})"
    }
    is Voice.Agreement.Disagrees -> "provider: ${agreement.why}"
    is Voice.Agreement.Unreachable -> "provider unreachable: ${agreement.why}"
}

/**
 * What a number's own POP says against the POP the line is actually registered on.
 *
 * This is the whole reason the warning exists: a number whose assigned POP differs from the
 * POP the registration landed on will not ring, however green the registration is. Both POPs
 * are read from the provider, not guessed from a hostname, so nothing is inferred when the
 * status check has not run yet (or did not name a POP).
 */
internal fun popVerdict(
    didPop: String,
    registeredPop: String?,
): PopVerdict = when {
    didPop.isBlank() || registeredPop.isNullOrBlank() -> PopVerdict.Unknown
    didPop == registeredPop -> PopVerdict.Match
    else -> PopVerdict.Mismatch(didPop, registeredPop)
}

internal sealed interface PopVerdict {
    data object Unknown : PopVerdict
    data object Match : PopVerdict
    data class Mismatch(val didPop: String, val registeredPop: String) : PopVerdict
}

/** One line, with the warning said plainly when it applies. */
internal fun popVerdictLabel(verdict: PopVerdict): String = when (verdict) {
    PopVerdict.Unknown -> "POP not checked yet"
    PopVerdict.Match -> "this number's POP matches the registration"
    is PopVerdict.Mismatch ->
        "POP ${verdict.registeredPop} registered, but this number enters via POP ${verdict.didPop} — incoming calls will not ring"
}

/** Red when it is a hard mismatch, amber while unknown, green on a match. */
internal fun popVerdictColor(verdict: PopVerdict): Long = when (verdict) {
    is PopVerdict.Mismatch -> 0xFFC62828
    PopVerdict.Unknown -> 0xFFB26A00
    PopVerdict.Match -> 0xFF2E7D32
}

/** Green when the provider agrees, amber while unknown, red when it does not. */
internal fun agreementColor(agreement: Voice.Agreement?): Long = when (agreement) {
    is Voice.Agreement.Agrees -> 0xFF2E7D32
    is Voice.Agreement.Disagrees -> 0xFFC62828
    is Voice.Agreement.Unreachable -> 0xFFC62828
    else -> 0xFFB26A00
}

internal fun dialStatus(
    readiness: Voice.Readiness,
    state: PathState?,
    starting: Boolean = false,
): String = when {
    // Only the call's own states belong here: registration is reported through readiness, and
    // reading it from a state that also carried calls is how this line once said "Not
    // registered" over a phone that was answering.
    state is PathState.Dialing || state is PathState.Ringing || state is PathState.Connected ||
        state is PathState.Ended || state is PathState.Failed -> stateLabel(state)
    readiness.failure != null -> "Not answering: ${readiness.failure}"
    readiness.registered > 0 -> if (readiness.registered == 1) {
        "Ready. 1 line registered."
    } else {
        "Ready. ${readiness.registered} lines registered."
    }
    readiness.preparing -> "Registering…"
    starting -> "Setting up your phone…"
    readiness.lines > 0 -> "Not registered."
    else -> "No number is set up to answer. Choose one in Settings."
}

/**
 * Why a call cannot be placed, or null when it can.
 *
 * A call goes out on a registered line and presents that sub-account, so a registration that
 * is still landing or missing is the only thing that stops the button.
 */
internal fun callBlockedReason(readiness: Voice.Readiness): String? = when {
    readiness.registered > 0 -> null
    readiness.preparing -> "Waiting for the registration to land."
    else -> "No line is registered, so there is nothing to call on."
}

/**
 * The call list, as the provider recorded it.
 *
 * The saved list draws before the read, which is the same rule as the Numbers card: a
 * history that blanks itself on every visit is one the user cannot read. A failed refresh
 * says so above the calls it already has.
 */
@Composable
internal fun HistoryPage(
    pathfinder: Voice,
    onUseInDialer: (String, Set<String>) -> Unit,
) {
    val calls by pathfinder.calls.collectAsState()
    val checkedAt by pathfinder.callsCheckedAt.collectAsState()
    // One read of the view, so its fields can be compared without a delegated getter in the way.
    val callsNow = calls
    val loadingOlder by pathfinder.loadingOlder.collectAsState()
    // The standing line needs the same three facts the dialer's status uses.
    val readiness by pathfinder.readiness.collectAsState()
    val live by pathfinder.callState.collectAsState()
    val starting by pathfinder.starting.collectAsState()

    LaunchedEffect(Unit) {
        // The saved list is already on screen. This replaces it when the provider answers.
        pathfinder.loadCalls()
    }

    val dids by pathfinder.dids.collectAsState()
    val filterDids by pathfinder.callableDids.collectAsState()
    var fromDid by remember { mutableStateOf<String?>(null) }
    // A DID answers on a sub-account, and the CDR row names that sub-account.
    val accountOf = remember(dids, fromDid) {
        fromDid?.let { chosen -> dids.firstOrNull { it.number == chosen }?.routedAccount }
    }
    // The numbers chosen here, and nothing else. A record is this phone's history when it
    // names one of them. The account a record mentions is not evidence about which line a
    // call used: an account covers every line under it, and trusting it kept a dropped
    // line's calls on screen.
    val selectedNumbers by pathfinder.selectedDids.collectAsState()
    // Rows on this phone at all, before the line filter. Kept apart from [shown] so a line
    // filter that hides everything can say how much it hid instead of claiming there were no
    // calls, which is what made a day of test calls look like an empty history.
    val rows = remember(calls.records, selectedNumbers) {
        collapseLegs(calls.records).filter { row ->
            mentionsOurNumber(row.numbers, selectedNumbers)
        }
    }
    val shown = remember(rows, accountOf) {
        if (accountOf == null) {
            rows
        } else {
            // Any leg will do: an inbound call's account is not on the outgoing leg.
            rows.filter { accountOf.lowercase() in it.accounts }
        }
    }
    // The list scrolls itself so both ends are reachable. The box handles a drag from the top;
    // the observer below handles a release after an upward drag when there is nothing left to
    // scroll, which is a pull from the bottom.
    val pullThreshold = with(LocalDensity.current) { 64.dp.toPx() }
    val listScroll = rememberScrollState()
    PullToRefreshBox(
        isRefreshing = calls.loading,
        onRefresh = { pathfinder.loadCalls() },
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pullThreshold) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Where the list was when the finger landed. A fling is still moving
                        // when the finger lifts, so asking only at the end made the gesture
                        // depend on whether the scroll had settled: a hand pull worked, a
                        // quick swipe did not.
                        val beganAtEnd = !listScroll.canScrollForward
                        var lastY = down.position.y
                        var total = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            total += change.position.y - lastY
                            lastY = change.position.y
                        }
                        // Pull down refreshes, and the box around this list shows its own
                        // indicator for it. Pulling up at the end asks for the days before
                        // the oldest call held: the gesture the list itself suggests.
                        if (total < -pullThreshold && (beganAtEnd || !listScroll.canScrollForward)) {
                            pathfinder.loadOlder()
                        }
                    }
                }
                .verticalScroll(listScroll),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 16.dp)
                    // The dialer button floats over the end of the list, so the last row is
                    // kept clear of it instead of sitting underneath.
                    .padding(bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
        Text("Calls", style = MaterialTheme.typography.headlineSmall)
        // The one fact that decides whether a call can reach this phone, in front of the list
        // rather than at the bottom of the dialer.
        Text(
            dialStatus(readiness, live, starting),
            style = MaterialTheme.typography.bodySmall,
            color = if (readiness.failure != null) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Section(
            "Recent calls",
            "What the provider recorded for your numbers. A call this phone placed appears " +
                "once the provider has written it down. Pull down to refresh, and pull up at " +
                "the end of the list for earlier days.",
        ) {
            // Always present, even before the callable numbers are known. It used to wait for
            // two of them, so the filter appeared seconds after the list it filters, which
            // reads as a control arriving late rather than a list loading.
            NumberPicker(
                // Not "From": this is the line a call belongs to in either direction, so an
                // inbound, missed or failed call is included too.
                label = "Line",
                options = listOf(null) + filterDids,
                selected = fromDid,
                onSelect = { fromDid = it },
            )
            when {
                calls.loading && calls.records.isEmpty() -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        "Reading your calls…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                calls.records.isEmpty() && calls.error != null -> Text(
                    calls.error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                selectedNumbers.isEmpty() -> Text(
                    "No number is set up on this phone yet, so there are no calls to show.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                calls.records.isEmpty() && checkedAt <= 0L -> Text(
                    // Never read is not the same as nothing there, and the difference is
                    // the whole reason this screen looked broken while it was starting.
                    "Not read yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // The provider's answer comes before any claim of ours. "Nothing recorded" and
                // "nothing happened" are different facts and must not read the same.
                callsNow.records.isEmpty() && callsNow.note != null -> Text(
                    callsNow.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                calls.records.isEmpty() -> Text(
                    if (calls.window.isBlank()) "No calls." else "No calls between ${calls.window}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    Text(
                        callsSummary(shown.size, checkedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Every call the store holds for these numbers. The cap that used to be
                    // here was a guard against building hundreds of rows at once, and it had
                    // to be admitted on screen to stay honest: "Showing the newest 200 of
                    // 205" is a limit the person did not ask for. The rows are cheap enough,
                    // and a lazy list is the proper answer when this screen is rebuilt.
                    for (call in shown) {
                        CallRow(call) { onUseInDialer(call.destination, call.numbers) }
                    }
                    if (shown.isEmpty()) {
                        val hidden = rows.size
                        // The filter is per line, so the message has to be per line too. Saying
                        // "this phone" there reads as a claim about the whole account.
                        val where = if (accountOf == null) "this phone" else "that line"
                        val read = collapseLegs(calls.records).size
                        Text(
                            when {
                                hidden > 0 -> "No calls on that line, but $hidden on other lines."
                                // Records arrived on numbers that are not chosen here. Saying
                                // "no calls" would hide the difference between a quiet day and
                                // a number that was dropped.
                                accountOf == null ->
                                    "$read calls read, none on the numbers chosen here."
                                calls.window.isBlank() -> "No calls on $where."
                                else -> "No calls on $where between ${calls.window}."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (calls.error != null) {
                        Text(
                            calls.error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            // No Reload button: the list refreshes by dragging from either end, which is the
            // gesture people try on a list before they look for a control.
            // Only the request with no indicator of its own gets a line. A refresh arrives by
            // drag, and the box draws a spinner for it, so saying "Refreshing…" underneath
            // was the same news twice while the other request went unmentioned.
            val working = if (loadingOlder) "Loading earlier…" else null
            working?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        }
    }
    }
}

/** One call, after its legs have been folded together. */
internal data class CallRowModel(
    val date: String,
    val destination: String,
    val disposition: String,
    val seconds: Int,
    val direction: String,
    val account: String = "",
    /** Every sub-account named by any leg of this call, for filtering. */
    val accounts: Set<String> = emptySet(),
    /**
     * Every number this call mentions, in any leg, as digits. A line is a number, so this is
     * how a call is placed on one. The account is not a thing the person owns; the number is.
     */
    val numbers: Set<String> = emptySet(),
)

/** The numbers that are one of [numbers], compared as digits with or without a country code. */
internal fun didsForNumbers(dids: List<Did>, numbers: Set<String>): List<String> {
    val told = numbers.flatMap { formsOf(digitsOf(it)) }.toSet()
    if (told.isEmpty()) return emptyList()
    return dids.filter { did -> formsOf(digitsOf(did.number)).any { it in told } }.map { it.number }
}

/**
 * Whether a call was made or taken on one of the numbers this phone answers.
 *
 * The record carries the numbers on both legs: the destination is our own number for an
 * inbound call, and for an outbound one the number presented is in the caller ID. Matching
 * on those is matching on what the person actually chose, rather than on an account name
 * that the provider may or may not attach. Digits only, so brackets, spaces and a leading
 * country code do not decide whether a call is theirs.
 */
internal fun mentionsOurNumber(numbers: Set<String>, ours: Set<String>): Boolean {
    val wanted = ours.flatMap { formsOf(digitsOf(it)) }.filter { it.length >= 7 }.toSet()
    if (wanted.isEmpty()) return false
    return numbers.any { number -> formsOf(digitsOf(number)).any { it in wanted } }
}

/** Digits only. A number written `(555) 123-4567` and `5551234567` is one number. */
internal fun digitsOf(raw: String): String = raw.filter { it.isDigit() }

/** Every number a record mentions, as digits. Both legs, both fields. */
internal fun numbersOf(record: CallRecord): Set<String> =
    listOf(record.destination, callerNumber(record.callerId))
        .map { digitsOf(it) }
        .filter { it.isNotEmpty() }
        .toSet()

/** The same number with and without a North American country code. */
private fun formsOf(digits: String): Set<String> =
    if (digits.length == 11 && digits.startsWith("1")) setOf(digits, digits.drop(1)) else setOf(digits)

/**
 * Folds the provider's per-leg records into one row per call.
 *
 * Measured on the account: one call appears twice, as `Outbound - Customer` and
 * `Inbound - Local Caller`, with the same timestamp and duration and different UniqueIDs.
 * Listing both makes a single call look like two, so they are grouped on the timestamp and
 * the duration, and the outbound leg supplies the number that was dialled.
 */
internal fun collapseLegs(records: List<CallRecord>): List<CallRowModel> {
    val groups = LinkedHashMap<String, MutableList<CallRecord>>()
    for (record in records) {
        groups.getOrPut("${record.date}|${record.seconds}") { mutableListOf() } += record
    }
    return groups.values.map { legs ->
        val outward = legs.firstOrNull { it.description.startsWith("Outbound", ignoreCase = true) }
        val inward = legs.firstOrNull { it.description.startsWith("Inbound", ignoreCase = true) }
        val shown = outward ?: legs.first()
        val direction = when {
            outward != null -> "Outbound"
            inward != null -> "Inbound"
            else -> ""
        }
        // An inbound row's destination is our own number, so the useful thing to show is
        // the caller. It was already in the record and we were throwing it away.
        // Blank rather than the destination: the destination of an inbound call is our own
        // number, and showing it would name a caller who never called.
        val raw = if (outward == null && inward != null) {
            callerNumber(inward.callerId)
        } else {
            shown.destination
        }
        CallRowModel(
            date = shown.date,
            destination = raw.removePrefix("1").takeIf { raw.length == 11 } ?: raw,
            disposition = shown.disposition,
            seconds = shown.seconds,
            direction = direction,
            account = shown.account,
            accounts = legs.map { it.account.lowercase() }.filter { it.isNotBlank() }.toSet(),
            numbers = legs.flatMap { numbersOf(it) }.toSet(),
        )
    }
}

/** One call: who, when, which way, what the provider decided, and how long it lasted. */
@Composable
private fun CallRow(call: CallRowModel, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                // A record with no caller id is not a call from our own number, and it should
                // not look like one.
                if (call.destination.isBlank()) "Unknown caller"
                else prettyNumber(call.destination),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(callLength(call.seconds), style = MaterialTheme.typography.bodySmall)
        }
        Text(
            listOf(dispositionText(call.disposition), call.direction, call.date)
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The state of the call list in one line: how many, and how old.
 *
 * The same contract as [numbersSummary] for the same reason, so two screens do not describe
 * freshness two different ways.
 */
internal fun callsSummary(count: Int, checkedAt: Long): String {
    val calls = if (count == 1) "1 call" else "$count calls"
    val fresh = if (checkedAt <= 0L) "not read from the provider yet" else "checked ${clockLabel(checkedAt)}"
    return "$calls, $fresh"
}

/**
 * The number inside a caller ID such as `"Jane Doe" <15551234567>`.
 *
 * Inbound rows carry the caller here and our own number in `destination`, so this is what
 * the row has to show.
 */
internal fun callerNumber(raw: String): String {
    val inBrackets = raw.substringAfter('<', "").substringBefore('>', "")
    val candidate = inBrackets.ifBlank { raw }
    return candidate.filter { it.isDigit() || it == '+' }
}

/** The provider's disposition in words rather than in capitals. */
internal fun dispositionText(raw: String): String = when (raw.trim().uppercase()) {
    "ANSWERED" -> "Answered"
    "NO ANSWER" -> "No answer"
    "BUSY" -> "Busy"
    "FAILED" -> "Failed"
    "CANCELED", "CANCELLED" -> "Canceled"
    else -> raw.trim().ifEmpty { "Unknown" }
}

/** Seconds as a person reads them, and nothing when the call never connected. */
internal fun callLength(seconds: Int): String = when {
    seconds <= 0 -> "-"
    seconds < 60 -> "$seconds s"
    else -> "${seconds / 60} m ${seconds % 60} s"
}

/**
 * One dropdown for choosing a number.
 *
 * Chips were the wrong control: three of them already ran off the edge, and an account with
 * a dozen would be a wall of pills above the list. A menu is one row whatever the count, and
 * it scrolls by itself. `null` means "all numbers", which is only offered on the history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NumberPicker(
    label: String,
    options: List<String?>,
    selected: String?,
    onSelect: (String?) -> Unit,
    /** What nothing selected is called here. "All numbers" belongs to the history filter. */
    emptyLabel: String = "All numbers",
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selected?.let(::prettyNumber) ?: emptyLabel,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text(option?.let(::prettyNumber) ?: emptyLabel) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

/**
 * The call screen, shown whenever a call is live or being placed.
 *
 * It reads a handful of values rather than the controller's internals, so the same screen
 * can be driven by Telecom's `Connection` later without being rewritten.
 */
@Composable
internal fun CallScreen(
    number: String,
    state: PathState,
    muted: Boolean,
    stats: MediaStats,
    onMuted: (Boolean) -> Unit,
    onSpeaker: (Boolean) -> Unit,
    onHangUp: () -> Unit,
    onKey: (Char) -> Unit,
) {
    var elapsed by remember { mutableStateOf(0L) }
    val speaker = stats.speaker
    LaunchedEffect(state) {
        // The clock starts when the call connects, not when the number was dialled.
        val at = (state as? PathState.Connected)?.at ?: return@LaunchedEffect
        while (true) {
            elapsed = (System.currentTimeMillis() - at) / 1000
            delay(500)
        }
    }

    Column(
        // Drawn over the whole window, outside the app's Scaffold, so this screen owns its
        // own insets. Without them the title sat under the status bar and the keypad under
        // the navigation bar. It scrolls because a short screen cannot hold the keypad.
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Call", style = MaterialTheme.typography.headlineSmall)
        Text(prettyNumber(number), style = MaterialTheme.typography.headlineMedium)
        Text(
            when (val current = state) {
                is PathState.Connected -> callLength(elapsed.toInt()) + " · " +
                    current.codec + if (current.encrypted) ", encrypted" else ""
                is PathState.Dialing -> "Calling…"
                is PathState.Ringing -> "Ringing…"
                else -> "In a call"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Section("Controls", "Everything here acts on the call that is up, not on settings.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Each chip names what it controls and is lit while that is true. The old
                // labels named the destination instead, so "Speaker" sat unlit beside an
                // earpiece call and read as "tap to switch", while "Earpiece" sat lit
                // beside a speaker call. One word, one meaning.
                ToggleChip(
                    label = "Muted",
                    on = muted,
                    onClick = { onMuted(!muted) },
                )
                ToggleChip(
                    // The word states where the call is, not where a press would take it. The
                    // highlight repeats that, for the case where a shade of blue is the only
                    // thing communicating it.
                    label = if (speaker) "Speaker" else "Earpiece",
                    on = speaker,
                    onClick = { onSpeaker(!speaker) },
                )
            }
            Button(
                onClick = onHangUp,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text("Hang up") }
            if (state is PathState.Connected) {
                Keypad(onKey)
                Text(
                    "${stats.framesSent} sent, ${stats.framesReceived} received, ${stats.lost} lost",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * The keypad, which only means anything once the call is answered: before that the far end
 * is still ringing and has nothing to listen to.
 */
@Composable
private fun Keypad(onKey: (Char) -> Unit) {
    val rows = listOf("123", "456", "789", "*0#")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (key in row) {
                    OutlinedButton(
                        onClick = { onKey(key) },
                        modifier = Modifier.weight(1f).height(56.dp),
                    ) { Text(key.toString(), style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

/** A chip that reads as a switch, for the two call controls that are on or off. */
@Composable
private fun ToggleChip(label: String, on: Boolean, onClick: () -> Unit) {
    FilterChip(selected = on, onClick = onClick, label = { Text(label) })
}

@Composable
internal fun DialDialog(
    pathfinder: Voice,
    number: String,
    onNumber: (String) -> Unit,
    fromDid: String?,
    onFromDid: (String?) -> Unit,
    status: String,
    onDismiss: () -> Unit,
) {
    val settings = pathfinder.apiSettings
    val context = LocalContext.current
    val fromDids by pathfinder.callableDids.collectAsState()
    // A choice is only meaningless when every option is the same line, because the caller id
    // comes from the sub-account rather than the number. Picking silently between two identity
    // is a privacy problem; picking between two names for one line is not.
    val allDids by pathfinder.dids.collectAsState()
    val lines_ = fromDids.mapNotNull { did ->
        allDids.firstOrNull { it.number == did }?.routedAccount
    }.distinct()
    val presenting = fromDid ?: fromDids.firstOrNull().takeIf { lines_.size == 1 }
    // Any absence of a line blocks the call, whether because nothing can present one or
    // because several could and nobody has chosen. Both used to be allowed through.
    val needsChoice = presenting == null
    val readiness by pathfinder.readiness.collectAsState()
    val blocked = callBlockedReason(readiness)

    val microphone = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            pathfinder.dial(number, presenting)
            onDismiss()
        } else {
            pathfinder.warn("The microphone permission was not granted.")
        }
    }

    fun call() {
        settings.lastNumber = number.trim()
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (allowed) {
            pathfinder.dial(number, presenting)
            onDismiss()
        } else {
            microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Call", style = MaterialTheme.typography.titleLarge)
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = number,
                    onValueChange = onNumber,
                    label = { Text("Number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (fromDids.size > 1) {
                    NumberPicker(
                        label = "Call from",
                        options = fromDids,
                        selected = presenting,
                        onSelect = onFromDid,
                        // A call leaves from one number, never from all of them.
                        emptyLabel = "Choose a number",
                    )
                }
                if (needsChoice) {
                    Text(
                        if (fromDids.isEmpty()) {
                            "No number can present a call yet. Check what is answering in Settings."
                        } else {
                            "Choose the number this call should come from."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (blocked != null) {
                    Text(
                        blocked,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { call() },
                        enabled = number.isNotBlank() && blocked == null && !needsChoice,
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) { Text("Call") }
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.height(52.dp),
                    ) { Text("Cancel") }
                }
            }
        }
    }
}

/**
 * The load screen, as a dialog.
 *
 * A first launch spends several seconds reading the account and registering, and a small
 * line of text low on a page reads as a screen that has stopped working. Not dismissable:
 * there is nothing behind it to do yet.
 */
/** A call arriving, while the app is open. Two answers and nothing else to do. */
@Composable
internal fun IncomingScreen(
    call: Voice.Incoming,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Incoming call", style = MaterialTheme.typography.titleMedium)
        Text(
            if (call.caller.isBlank()) "Unknown caller" else prettyNumber(call.caller),
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            "on ${prettyNumber(call.did)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.padding(top = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutlinedButton(onClick = onDecline, modifier = Modifier.weight(1f).height(56.dp)) {
                Text("Decline")
            }
            Button(onClick = onAnswer, modifier = Modifier.weight(1f).height(56.dp)) {
                Text("Answer")
            }
        }
    }
}

/** Every line the app has kept, newest at the bottom, scrolled there on open. */
@Composable
private fun LogDialog(lines: List<String>, onDismiss: () -> Unit) {
    val scroller = rememberScrollState()
    LaunchedEffect(lines.size) {
        // Follow the end, because the interesting line is always the newest one.
        scroller.scrollTo(scroller.maxValue)
    }
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Log", style = MaterialTheme.typography.titleMedium)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scroller)
                        .padding(vertical = 8.dp),
                ) {
                    lines.forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    }
}

@Composable
internal fun LoadingDialog(title: String, detail: String) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Card {
            Row(
                modifier = Modifier.padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                Column {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        // The steps are written for the log, so they arrive lower case and
                        // without punctuation. In a dialog they should read as a sentence.
                        detail.replaceFirstChar { it.uppercase() }.let {
                            if (it.endsWith("…") || it.endsWith(".")) it else "$it…"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Only the settings a person needs, in the order they need them. Everything the probe used
 * to answer questions sits behind Diagnostics rather than in the way.
 */
@Composable
internal fun SettingsPage(
    pathfinder: Voice,
    onSignOut: () -> Unit,
    onReset: () -> Unit,
) {
    val settings = pathfinder.apiSettings
    // The standing line and the per-number rows both read these.
    val readiness by pathfinder.readiness.collectAsState()
    val live by pathfinder.callState.collectAsState()
    val starting by pathfinder.starting.collectAsState()
    val provision by pathfinder.provision.collectAsState()
    val lines by pathfinder.activeLines.collectAsState()
    val dids by pathfinder.dids.collectAsState()
    val checkedAt by pathfinder.checkedAt.collectAsState()
    var selected by remember { mutableStateOf(settings.selectedDids) }
    val working = provision as? ProvisionState.Working
    val failed = provision as? ProvisionState.Failed
    val fetching by pathfinder.fetching.collectAsState()
    val context = LocalContext.current

    Column(
        // The page owns its scroll because the tab container no longer scrolls it: without
        // this the account, log and battery sections at the end were unreachable, and the
        // end of the card was cropped by a strip of page background.
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Lines", style = MaterialTheme.typography.headlineSmall)
        Text(
            dialStatus(readiness, live, starting),
            style = MaterialTheme.typography.bodySmall,
            color = if (readiness.failure != null) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )


        // Collected before the summary, because the summary now reports when the lines last
        // renewed and that is what a manual registration moves.
        val lineStates = lines.map { line ->
            line.account.lowercase() to line.state.collectAsState().value
        }.toMap()

        // What this phone is answering right now, which is the thing Apply changes. Comparing
        // the on-screen selection with the saved one was always false by the time the screen
        // recomposed, because the checkboxes save as they are tapped, so the button vanished
        // the moment it was needed. Selecting nothing is a real choice, and it needs to work.
        val answering = remember(lines, dids) {
            val accounts = lines.map { it.account.lowercase() }.toSet()
            dids.filter { it.routedAccount?.lowercase() in accounts }.map { it.number }.toSet()
        }

        Section(
            "Numbers",
            "The numbers this phone answers. Everything else, the server, the transport and " +
                "the encryption, comes from the account itself.",
        ) {
            // Directly under the heading, so the state of the list reads before the list.
            when {
                // A cached list is already on screen, so a background refresh is not reason
                // to cover the section in a progress bar. It shows when there is nothing to
                // show yet, or when an operation the user started is running.
                working != null || (fetching && dids.isEmpty()) -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        (working?.let { "${it.step}… " } ?: "Reading your numbers… ") +
                            "Each step asks the provider for something, so allow up to a minute.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                failed != null -> Text(
                    failed.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                fetching -> Text(
                    "Checking your account…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                dids.isNotEmpty() -> Text(
                    numbersSummary(
                        count = dids.size,
                        checkedAt = checkedAt,
                        lines = lines.size,
                        renewedAt = newestRenewal(lineStates.values),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Each chosen number's own registration, in the section that already owns the
            // numbers. A second section under the same name said the same thing twice.
            // The POP row is based on the host this phone actually registered on (resolved through
            // the provider's server list), not on the provider's own registration status, because
            // the provider's value can name another edge host of the same POP and claim a match
            // while the phone is somewhere else.
            val agreements by pathfinder.agreement.collectAsState()
            val resolvedPops by pathfinder.resolvedPop.collectAsState()
            dids.filter { it.number in selected }.forEach { did ->
                val line = lines.firstOrNull { it.account.equals(did.routedAccount, true) }
                val verdict = did.routedAccount?.let { agreements[it.lowercase()] }
                val popVerdict = did.routedAccount?.let {
                    popVerdict(did.pop, resolvedPops[it.lowercase()])
                } ?: PopVerdict.Unknown
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "●",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(agreementColor(verdict)),
                    )
                    Text(did.number, style = MaterialTheme.typography.titleSmall)
                    Text(
                        agreementLabel(verdict),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Detail(
                    "line",
                    lineStanding(
                        state = did.routedAccount?.let { lineStates[it.lowercase()] },
                        transport = line?.credentials?.transport.orEmpty(),
                        host = line?.credentials?.host.orEmpty(),
                    ),
                )
                Detail(
                    "POP",
                    popVerdictLabel(popVerdict),
                    error = popVerdict is PopVerdict.Mismatch,
                )
            }
            NumbersList(pathfinder, selected, enabled = working == null && !fetching) { next ->
                selected = next
                pathfinder.selectDids(next)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        val all = pathfinder.dids.value
                            .filter { it.routedAccount != null }
                            .map { it.number }
                            .toSet()
                        selected = all
                        pathfinder.selectDids(all)
                        pathfinder.answerOnSelected()
                    },
                    enabled = working == null && !fetching,
                ) { Text("Select all") }
                // The same list, used as the off switch: no numbers means nothing is
                // registered, and it stays that way across restarts.
                TextButton(
                    onClick = {
                        selected = emptySet()
                        pathfinder.selectDids(emptySet())
                        pathfinder.answerOnSelected()
                    },
                    enabled = working == null && !fetching,
                ) { Text("Select none") }
            }
            // A line kept alive by a foreground service does not survive Doze. Saying which
            // state the device is in is the difference between a phone that answers at night
            // and one that quietly stops and blames the provider.
            // Registering again used to mean deselecting, applying, reselecting and applying,
            // which is four taps to ask one question the alarm asks every 48 minutes.
            if (lines.isNotEmpty()) {
                TextButton(onClick = { pathfinder.reRegisterLines() }) {
                    Text("Register these numbers again")
                }
                // The state of each line is above, so the button's effect is visible there:
                // a line goes to "Registering: on request" and back to registered.
            }
            if (selected != answering) {
                Button(
                    onClick = { pathfinder.answerOnSelected() },
                    enabled = working == null && !fetching,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Apply changes") }
            }
        }
        // Its own section rather than the tail of the number list: with four numbers the row
        // sat past the fold, and a state nobody scrolls to is a state nobody knows. Named
        // "Battery" because that is the word somebody looks for when a line goes quiet.
        Section(
            "Battery",
            "A registered line is held open by this app, and Android may idle it. That looks like " +
                "nothing until a call goes to voicemail while the screen says everything is fine.",
        ) {
            // Polled rather than read once: the grant happens in a system dialog, and nothing
            // in this screen recomposes when that dialog closes, so a single read would leave
            // the row claiming the phone may idle an app that was just exempted.
            val unrestricted by produceState(Battery.unrestricted(context)) {
                while (true) {
                    value = Battery.unrestricted(context)
                    delay(2_000)
                }
            }
            Detail(
                "battery",
                if (unrestricted) {
                    "unrestricted, so the line can be kept up while the phone idles"
                } else {
                    "the system may idle this app, and a line that idles stops answering"
                },
            )
            if (unrestricted) {
                // Removal has no API. This opens the list the system keeps, so undoing it is
                // one tap from here rather than a walk through app info.
                TextButton(onClick = { Battery.openSettings(context) }) {
                    Text("Change it in Android's battery settings")
                }
            } else {
                TextButton(onClick = { Battery.ask(context) }) {
                    Text("Allow it to keep the line up")
                }
            }
        }

        Section(
            "Log",
            "What the app has been doing, newest last. The same lines are in logcat under the " +
                "Voice tag, and here without a cable.",
        ) {
            val lines by pathfinder.log.collectAsState()
            var showing by remember { mutableStateOf(false) }
            Text(
                lines.lastOrNull() ?: "Nothing logged yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { showing = true }, enabled = lines.isNotEmpty()) {
                Text("Show the whole log")
            }
            // The probe wrote the report because its own files could not be read over adb from
            // a secondary profile. Both channels are kept: the button writes under this app's
            // files directory and the report also goes to logcat, so a session can be read
            // either way.
            TextButton(onClick = { pathfinder.export() }) {
                Text("Save the report to this app's files")
            }
            if (showing) {
                LogDialog(lines = lines, onDismiss = { showing = false })
            }
        }

        Section(
            "Account",
            "The API password is the only stored secret, sealed with this device's Keystore.",
        ) {
            Detail("email", settings.apiEmail().ifBlank { "-" })
            Detail("password", "sealed on this device")
            // No state is shown here: whether the account is enabled cannot be read without
            // READ_PHONE_NUMBERS. The call itself reports which path it took.
            TextButton(
                onClick = { context.startActivity(TelecomBridge.settingsIntent()) },
            ) { Text("Android call settings") }

            MockServerSwitch(pathfinder)

            // Pinning a POP. Blank means automatic, which is now this number's own POP: the
            // hostname of the POP each chosen DID is assigned to, from the provider's list.
            // Anything typed still wins, and the number rows below warn when the registration
            // lands on a different POP than the number's own.
            var server by remember { mutableStateOf(settings.serverOverride) }
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("SIP server (blank: automatic)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                onClick = {
                    settings.serverOverride = server
                    // Existing lines hold the old server, so they have to be rebuilt.
                    pathfinder.restartLines()
                },
                enabled = working == null,
            ) { Text("Save and register") }
            if (settings.ownsAccount) {
                TextButton(
                    onClick = {
                        settings.clearApi()
                        onSignOut()
                    },
                ) { Text("Sign out") }
            } else {
                // One account for texts and calls. Signing out of calls alone would leave
                // the texts side signed in and the calls side looking signed out until the
                // next launch, when the same credentials would bring it straight back.
                Text(
                    "The account is the one on this app's Settings page, so it is changed " +
                        "there and not here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = {
                    pathfinder.selectDids(emptySet())
                    pathfinder.stopAnswering()
                    settings.numbersConfirmed = false
                    selected = emptySet()
                    onReset()
                },
            ) { Text("Reset setup") }
        }

        // The same list as onboarding, so a number can be added or dropped later without a
        // second, slightly different screen to learn.
    }
}

/**
 * The state of the list in one line: how many, how old, and when the lines last renewed.
 *
 * Two different times on purpose. "Checked" is when the account was last read, which is what
 * makes the list trustworthy. "Renewed" is when a registration last succeeded, which is what
 * makes the phone reachable, and it is the one that moves when somebody registers by hand.
 */
internal fun numbersSummary(
    count: Int,
    checkedAt: Long,
    lines: Int,
    renewedAt: Long = 0L,
): String {
    val numbers = if (count == 1) "1 number" else "$count numbers"
    val fresh = if (checkedAt <= 0L) "not read from the account yet" else "checked ${clockLabel(checkedAt)}"
    if (lines == 0) return "$numbers, $fresh"
    val registered = if (lines == 1) "1 line registered" else "$lines lines registered"
    val renewed = if (renewedAt > 0L) ", renewed ${clockLabel(renewedAt)}" else ""
    return "$numbers, $fresh. $registered$renewed."
}

/** The most recent moment any line renewed its registration, or 0 when none has. */
internal fun newestRenewal(states: Collection<LineState?>): Long =
    states.filterIsInstance<LineState.Registered>().maxOfOrNull { it.atMillis } ?: 0L

/** The time if it was today, the date as well if it was not. */
private fun clockLabel(at: Long): String {
    val day = SimpleDateFormat("yyyyMMdd", Locale.US)
    val today = day.format(Date()) == day.format(Date(at))
    val format = if (today) "HH:mm" else "MMM d, HH:mm"
    return SimpleDateFormat(format, Locale.getDefault()).format(Date(at))
}

/** One titled block. Every part of a screen is a decision, so every block is labelled. */
@Composable
internal fun Section(
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

/**
 * A section that can be a card or plain text.
 *
 * The voice screens are a stack of cards, so the card is the default. The settings page is one
 * column with no other cards, and asks for the flat form: a lone card in the middle of it reads as
 * a different app.
 */
@Composable
internal fun SectionOrFlat(
    title: String,
    subtitle: String? = null,
    flat: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!flat) {
        Section(title, subtitle, content)
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        content()
    }
}

/** One label and one value, the shape of everything in the account block. */
@Composable
internal fun Detail(label: String, value: String, error: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(132.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Asks for the microphone when a call can actually arrive.
 *
 * Kept as its own effect so every place that knows calls are set up asks the same way. It is
 * inert before that: an account that only sends texts is never asked to record audio.
 */
@Composable
internal fun MicrophonePermission(enabled: Boolean) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ask.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

/**
 * The call side, on the app's own Settings page.
 *
 * The standalone app kept this on a page of its own because that page was the app. Here
 * there is one Settings, and an account that can place calls belongs in it: someone looking
 * for why a call did not ring looks in Settings, not behind a dialer.
 */
@Composable
internal fun VoiceSection(container: Container, onOpenVoice: () -> Unit, flat: Boolean = false) {
    val voice = container.voice
    val settings = voice.apiSettings
    val context = LocalContext.current
    val readiness by voice.readiness.collectAsState()
    val live by voice.callState.collectAsState()
    val starting by voice.starting.collectAsState()
    val lines by voice.activeLines.collectAsState()
    val dids by voice.dids.collectAsState()
    val agreements by voice.agreement.collectAsState()
    val resolvedPops by voice.resolvedPop.collectAsState()
    // The account is read once per visit. It is a preference, not a secret, so this does not
    // touch the Keystore the way the credentials do.
    val account = remember { settings.apiEmail() }
    var notifyAllowed by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val askToNotify = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { notifyAllowed = it }

    SectionOrFlat(
        "Voice calls",
        "Which numbers this phone answers, whether the provider can reach it, and what " +
            "Android is allowed to do to the line while the screen is off.",
        flat,
    ) {
        if (account.isBlank()) {
            Text(
                "No account is connected for calls yet. The same VoIP.ms API password is " +
                    "used for texts and calls, and nothing can ring until the numbers are chosen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenVoice, modifier = Modifier.fillMaxWidth()) {
                Text("Set up calling")
            }
            return@SectionOrFlat
        }

        Detail("account", account)
        // The one fact that decides whether a call can arrive, before the detail below it.
        Detail(
            "calls",
            dialStatus(readiness, live, starting),
            error = readiness.failure != null,
        )
        // Each line's own opinion beside the provider's. They can disagree, and only the
        // provider's decides whether calls arrive.
        val lineStates = lines.map { line ->
            line.account.lowercase() to line.state.collectAsState().value
        }.toMap()
        val chosen = remember(dids, lines) {
            val answering = lines.map { it.account.lowercase() }.toSet()
            dids.filter { it.routedAccount?.lowercase() in answering }
        }
        if (chosen.isEmpty()) {
            Detail("numbers", "none chosen yet")
        }
        for (did in chosen) {
            val line = lines.firstOrNull { it.account.equals(did.routedAccount, true) }
            val verdict = did.routedAccount?.let { agreements[it.lowercase()] }
            val popVerdict = did.routedAccount?.let {
                popVerdict(did.pop, resolvedPops[it.lowercase()])
            } ?: PopVerdict.Unknown
            Detail(
                prettyNumber(did.number),
                lineStanding(
                    state = did.routedAccount?.let { lineStates[it.lowercase()] },
                    transport = line?.credentials?.transport.orEmpty(),
                    host = line?.credentials?.host.orEmpty(),
                ),
            )
            Detail(
                "provider",
                agreementLabel(verdict),
                error = verdict is Voice.Agreement.Disagrees ||
                    verdict is Voice.Agreement.Unreachable,
            )
            Detail(
                "POP",
                popVerdictLabel(popVerdict),
                error = popVerdict is PopVerdict.Mismatch,
            )
        }

        // A call rings through a notification, so without permission it can arrive and not
        // be answerable. Saying so here beats finding out from a silent phone.
        Detail(
            "notifications",
            if (notifyAllowed) "allowed, so a call can ring and be answered"
            else "blocked, so a call can arrive without a way to answer it",
            error = !notifyAllowed,
        )
        if (!notifyAllowed) {
            TextButton(onClick = { askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                Text("Allow call notifications")
            }
        }

        // Read once for this visit, not polled. The Lines page polls because the grant is
        // made from that page; here the value only has to be true when the page is opened,
        // and a background loop would keep a screen that is merely being read busy.
        val unrestricted = remember { Battery.unrestricted(context) }
        Detail(
            "battery",
            if (unrestricted) "unrestricted, so a line can stay up while the phone idles"
            else "the system may idle this app, and a line that idles stops answering",
            error = !unrestricted,
        )
        TextButton(
            onClick = {
                if (unrestricted) Battery.openSettings(context) else Battery.ask(context)
            },
        ) {
            Text(
                if (unrestricted) "Change it in Android's battery settings"
                else "Allow it to keep the line up",
            )
        }

        // The binding is kept alive by a refresh alarm. Without the exact-alarm grant Android
        // may defer that refresh past the expiry of the grant, so the line reads as registered
        // until a call arrives and does not ring. Nothing ever asked for the grant: the manifest
        // declared the permission, the code fell back to the inexact alarm and logged it, and
        // from Android 14 the grant is off by default for a new install.
        var exactAlarms by remember { mutableStateOf(ExactAlarms.allowed(context)) }
        LifecycleResumeEffect(Unit) {
            val now = ExactAlarms.allowed(context)
            // A grant given on the system page only applies to alarms set after it, and the one
            // already in flight was set the inexact way.
            if (now != exactAlarms) {
                exactAlarms = now
                voice.rearmRefreshAlarms()
            }
            onPauseOrDispose { }
        }
        Detail(
            "refresh alarms",
            if (exactAlarms) "exact, so a line renews before its binding expires"
            else "inexact, so Android may defer the renewal until the line has expired",
            error = !exactAlarms,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !exactAlarms) {
            TextButton(onClick = { ExactAlarms.openSettings(context) }) { Text("Allow exact alarms for the line refresh") }
        }

        // The ways out, last. Everything above reads as one list of facts, and the rows that carry
        // an action keep that action directly beneath them: the plain rows first, then the ones
        // that can ask for something, then where to go to change the rest.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onOpenVoice) { Text("Lines and registration") }
            TextButton(onClick = { context.startActivity(TelecomBridge.settingsIntent()) }) {
                Text("Android call settings")
            }
        }
    }
}


