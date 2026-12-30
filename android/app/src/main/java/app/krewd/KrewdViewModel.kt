package app.krewd

import app.krewd.data.Board
import app.krewd.data.FileAbout
import app.krewd.data.BoardCard
import app.krewd.data.BoardResources
import app.krewd.data.CardRef
import app.krewd.data.ConnLog
import app.krewd.data.Stage
import app.krewd.data.StartAnswer
import app.krewd.data.StopList
import app.krewd.data.LiveSocket
import app.krewd.data.StateCache
import app.krewd.ui.readPhoneLocation
import app.krewd.ui.describePlace
import app.krewd.ui.whenText
import app.krewd.ui.chatLinkId
import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.graphics.asImageBitmap
import app.krewd.constants.Timing
import app.krewd.data.Pip
import app.krewd.data.PipFold
import app.krewd.data.foldOver
import app.krewd.data.pipOf
import app.krewd.data.PlanUsage
import app.krewd.data.PhoneStorage
import app.krewd.data.Project
import app.krewd.data.projectOf
import app.krewd.data.planUsage
import app.krewd.data.deleteArchived
import app.krewd.data.FileLoad
import app.krewd.data.FileSources
import app.krewd.data.FilePreview
import app.krewd.data.AlertInfo
import app.krewd.data.NeedItem
import app.krewd.data.PushState
import app.krewd.push.AlertCenter
import app.krewd.push.PushProvider
import app.krewd.data.PreviewKind
import app.krewd.data.AgentLogin
import app.krewd.data.ApiException
import app.krewd.data.Approval
import app.krewd.data.Attachment
import app.krewd.data.BrowserFrame
import app.krewd.data.BrowserTab
import app.krewd.data.BrowserTabs
import app.krewd.data.ChatItem
import app.krewd.data.ConfigOption
import app.krewd.data.ConnectionSettings
import app.krewd.data.KrewdApi
import app.krewd.data.Credentials
import app.krewd.data.Device
import app.krewd.data.OwnerKey
import app.krewd.data.Passkeys
import app.krewd.data.Keys
import app.krewd.data.Presence
import app.krewd.data.PresenceCancelled
import app.krewd.data.SecretAsk
import app.krewd.data.SharedLocation
import app.krewd.data.strings
import app.krewd.data.AgentAsk
import app.krewd.data.Tls
import app.krewd.data.objects
import app.krewd.data.optStringOrNull
import app.krewd.data.ChatFileList
import app.krewd.data.ChatRef
import app.krewd.data.Refs
import app.krewd.data.Discovery
import app.krewd.data.NetworkWatch
import app.krewd.data.OutboxStore
import app.krewd.data.OutgoingMessage
import app.krewd.data.Proposal
import app.krewd.data.ReplyNote
import app.krewd.data.EngineDefaults
import app.krewd.data.MessageEdit
import app.krewd.data.editKey
import app.krewd.data.EngineInfo
import app.krewd.data.Event
import app.krewd.data.FrameStream
import app.krewd.data.TabLive
import app.krewd.data.PendingFile
import app.krewd.data.ImageRef
import app.krewd.data.RESTART_LOST_MS
import app.krewd.data.isBack
import app.krewd.data.isImageFile
import app.krewd.data.ProfilesState
import app.krewd.data.Prefs
import app.krewd.data.Reminder
import app.krewd.data.Wait
import app.krewd.data.Routine
import app.krewd.data.RoutineRun
import app.krewd.data.SchedulePreview
import app.krewd.data.SessionInfo
import app.krewd.data.Timeline
import app.krewd.data.UserItem
import app.krewd.data.Verified
import app.krewd.data.browserInput
import app.krewd.data.browserTabs
import app.krewd.data.closeBrowserTab
import app.krewd.data.closeUnusedTabs
import app.krewd.data.newTab
import app.krewd.data.setTabView
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import app.krewd.voice.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import androidx.compose.ui.graphics.toArgb

sealed interface Connection {
    data object NotSetUp : Connection
    /** The first connection since the app started (kept lists may already show). */
    data object Connecting : Connection
    /** [route]: which address answered ("Home", "Tailscale", a host); [secure]: checked HTTPS. */
    data class Online(val route: String, val version: String, val secure: Boolean = false) : Connection
    /** Was online and is trying again; under [Timing.OFFLINE_AFTER_MS] so far. Chats stay usable, sends wait. */
    data class Reconnecting(val reason: String? = null) : Connection
    /** The phone itself has no network. */
    data object NoNetwork : Connection
    /** Not connected for [Timing.OFFLINE_AFTER_MS] or more, or refused (token, certificate): [reason] says why. */
    data class Offline(val reason: String) : Connection
}

object NavTab {
    const val TASKS = 0
    const val BOARD = 1
    const val ROUTINES = 2
    const val BROWSER = 3
    const val SETTINGS = 4
}

data class UiState(
    val settings: ConnectionSettings,
    /** A connect link (krewd://connect) waiting for the owner's yes: it would replace the server settings. */
    val pendingConnect: ConnectionSettings? = null,
    val connection: Connection = Connection.Connecting,
    val engines: List<EngineInfo> = emptyList(),
    val sessions: List<SessionInfo> = emptyList(),
    val approvals: List<Approval> = emptyList(),
    /** Sign-in requests from agents waiting for the owner (the values never pass through the agent). */
    val secrets: List<SecretAsk> = emptyList(),
    /** Agents' questions waiting for the owner's answer (`krewd ask`). */
    val asks: List<AgentAsk> = emptyList(),
    /** Settings > Security: the owner's phones; null until loaded. */
    val devices: List<Device>? = null,
    /** Settings > Security: the owner's keys (security key, phone passkeys); null until loaded. */
    val ownerKeys: List<OwnerKey>? = null,
    /** The server's passkey domain; null: passkeys are off on the server. */
    val passkeyRpId: String? = null,
    /** While pairing or removing a phone: what the owner should do now ("Hold your security key..."). */
    val securityStep: String? = null,
    val navTab: Int = NavTab.TASKS,
    val openSessionId: String? = null,
    /** The chat opened last: "Add to chat" goes there first. */
    val lastSessionId: String? = null,
    val timeline: List<ChatItem> = emptyList(),
    val timelineLoading: Boolean = false,
    val message: String? = null,
    val browser: BrowserTabs? = null,
    /** The tab the Browser screen shows. */
    val browserTabId: String? = null,
    val streamError: String? = null,
    /** Files picked for the next message, per draft: "new" for the new-task card, else a session id. */
    val drafts: Map<String, List<PendingFile>> = emptyMap(),
    /** Browser tabs added to the next message ("Add to chat"), per session. */
    val draftTabs: Map<String, List<BrowserTab>> = emptyMap(),
    /** Chats attached with @ to the unsent message, per chat (or new-task sheet): kept with its text on the phone. */
    val draftChats: Map<String, List<ChatRef>> = emptyMap(),
    /** Margin notes on parts of agent replies, waiting in a chat's composer (kept on the phone with its text). */
    val draftNotes: Map<String, List<ReplyNote>> = emptyMap(),
    /** Swipe a part of a reply right to note it (Settings > Chat). */
    val swipeToNote: Boolean = true,
    /** Settings > Share location without asking (this phone only). */
    val autoShareLocation: Boolean = false,
    /** Code blocks open wrapped: the last pick of their Wrap button. */
    val codeWrap: Boolean = false,
    /** A chat's Files show as a list, not a grid (synced). */
    val filesAsList: Boolean = false,
    /** How see-through the chat's liquid glass is (Settings > Chat): 0 = ultra-clear, 1 = fully tinted. */
    val glassClarity: Float = Prefs.DEFAULT_GLASS_CLARITY,
    /** Liquid glass and its stretch are on (Settings > Chat); battery saver turns them off regardless. */
    val glassEnabled: Boolean = true,
    /** Side sessions, sub-agents and messages to other chats that agents drafted, waiting for the owner. */
    val proposals: List<Proposal> = emptyList(),
    /** Archived chats, loaded when @ or the Krewd tab's Archived link needs them (null: not loaded). */
    val archived: List<SessionInfo>? = null,
    /** A page inside the Settings tab ([SETTINGS_CHATS], [SETTINGS_USAGE]), or null for Settings itself. */
    val settingsPage: String? = null,
    /** Settings > Plan usage: each agent's last answer (null: not asked yet), while asking, and what went wrong. */
    val planUsage: List<PlanUsage>? = null,
    val planUsageLoading: Boolean = false,
    val planUsageError: String? = null,
    val outbox: List<OutgoingMessage> = emptyList(),
    /** Picture-in-picture picked by hand from the Browser screen, per session: stays until its tab closes, or a later turn browses while it is folded. */
    val pipTabs: Map<String, String> = emptyMap(),
    /**
     * The picture-in-picture the owner folded into a tab at the chat's edge, per session: for that turn and after it;
     * the next turn that browses comes with a new [BrowserView.key] and opens it again.
     */
    val pipFolds: Map<String, PipFold> = emptyMap(),
    /** Tabs the live view found closed (404): never shown as picture-in-picture again. */
    val goneTabs: Set<String> = emptySet(),
    /** Failed tries of the live view in a row (after 3 it says "No connection" instead of "Reconnecting…"). */
    val streamFailures: Int = 0,
    val highQuality: Boolean = false,
    /** For the pill at the top (data/ConnPill.kt): when the server said it restarts, and when the connection was lost
     *  (elapsedRealtime; 0: neither), and the version that answers again, for a few seconds. */
    val restartingSince: Long = 0,
    val downSince: Long = 0,
    val back: String? = null,
    val confirmStop: String? = null,
    /** The new-task card's text, kept while you look at other screens. */
    val newTaskText: String = "",
    /** Text shared into Krewd from another app, waiting with the shared files ([SHARE_DRAFT]) for a chat to go to. */
    val shareText: String = "",
    /** Counts requests to open the new-task sheet on the Krewd tab (a share sent to New chat); the shell opens it. */
    val askNewTask: Int = 0,
    /** A task deleted in the last 3 seconds: hidden, and only deleted on the server once Undo has passed. */
    val pendingDelete: SessionInfo? = null,
    val routines: List<Routine> = emptyList(),
    /** Reminders (server reminders.py): pending ones by their time, then fired ones, newest first. */
    val reminders: List<Reminder> = emptyList(),
    /** What chats wait for (server waits.py): failed ones first, then the soonest, as the server lists them. */
    val waits: List<Wait> = emptyList(),
    /** Needs you cards (server alerts.py), open ones only. */
    val needs: List<NeedItem> = emptyList(),
    /** The task board (server board.py): its state, its cards, and what the computer's memory holds; null: no board. */
    val board: Board? = null,
    val cards: List<BoardCard> = emptyList(),
    val boardResources: BoardResources? = null,
    /** The card whose page is open. */
    val openCardId: String? = null,
    /** That card was opened from a chat: its page comes in over the chat, and Back returns there. */
    val cardOverChat: Boolean = false,
    /** A Needs you card to scroll to and flash on the Krewd tab (a notification was tapped). */
    val focusNeed: String? = null,
    /** The card just marked Done or dismissed, for the Undo bar on the Krewd tab (a few seconds). */
    val needUndo: NeedUndo? = null,
    /** Every project, the one used last first; null from a server without them (then nothing offers them). */
    val projects: List<Project>? = null,
    /** Home's opened rows ([app.krewd.data.PINNED_ROW] or a project's id) until the app starts again; true: past the first few chats. */
    val folds: Map<String, Boolean> = emptyMap(),
    /** The project change just made, for the Undo bar (a few seconds). */
    val projectUndo: ProjectUndo? = null,
    /** A row to point out for a moment on Home: a project's id or a chat's. */
    val flashRow: String? = null,
    /** Queued messages being edited on this phone, by chat; a removed one that can still be put back. */
    val edits: Map<String, MessageEdit> = emptyMap(),
    val queueUndo: QueueUndo? = null,
    val focusAlarm: Boolean = false,
    /** Push on this phone and the server; see [PushState.active]. */
    val push: PushState = PushState(built = PushProvider.built, provider = PushProvider.NAME),
    /** The routine whose page is open, with its run history once loaded. */
    val openRoutineId: String? = null,
    val routineDetail: Routine? = null,
    /** A chat row to scroll to once it is loaded (a routine run's message), as its timeline key. */
    val chatFocus: String? = null,
    /** What each running task is doing right now, by session id (the Krewd tab and the chat's activity line). */
    val live: Map<String, LiveInfo> = emptyMap(),
    /** The owner's saved prompts for the new-task sheet, newest first. */
    val savedPrompts: List<String> = emptyList(),
    /** Gateway profiles and the presets the app offers (Settings). */
    val profiles: ProfilesState = ProfilesState(),
    /** Each agent's sign-in account, and the profile it runs on (Settings > Agents). */
    val logins: List<AgentLogin> = emptyList(),
) {
    val openRoutine: Routine? get() = routineDetail?.takeIf { it.id == openRoutineId } ?: routines.firstOrNull { it.id == openRoutineId }
    fun card(id: String?): BoardCard? = if (id == null) null else cards.firstOrNull { it.id == id }
    /** The names a card can take: the one list of projects, or the board's own from a server without it. */
    val projectNames: List<String> get() = projects?.map { it.name } ?: board?.projects.orEmpty()
    /** The card this chat belongs to, or null. */
    fun cardOfChat(sessionId: String?): BoardCard? = if (sessionId == null) null else cards.firstOrNull { it.sessionId == sessionId }
    /** A running heavy card that changes to [card] would wait for, or null when they go at once. */
    fun heavyBefore(card: BoardCard?): CardRef? =
        if (card == null || card.stage == Stage.Progress || card.heavy == false) null else board?.heavy?.takeIf { it.id != card.id }
    fun routine(id: String?): Routine? = routines.firstOrNull { it.id == id }
    fun draft(key: String): List<PendingFile> = drafts[key].orEmpty()
    /** Something was shared into Krewd and waits for the owner to pick where it goes (the Share to sheet). */
    val sharePending: Boolean get() = draft(SHARE_DRAFT).isNotEmpty() || shareText.isNotBlank()
    fun chatsOf(key: String): List<ChatRef> = draftChats[key].orEmpty()
    fun notesOf(key: String): List<ReplyNote> = draftNotes[key].orEmpty()
    fun session(id: String?): SessionInfo? = sessions.firstOrNull { it.id == id }
    val browserTab: BrowserTab? get() = browser?.tabs?.firstOrNull { it.id == browserTabId }
    val openSession: SessionInfo? get() = sessions.firstOrNull { it.id == openSessionId }
    fun engine(id: String?): EngineInfo? = engines.firstOrNull { it.id == id }

    /** What a chat shows as picture-in-picture: picked by hand, else the server's [SessionInfo.browserView] (live or paused), open or folded. */
    fun pip(session: SessionInfo?): Pip? {
        session ?: return null
        return pipOf(session.browserView, pipTabs[session.id], pipFolds[session.id], goneTabs)
    }

    /** Folds a later turn has ended (with the tab picked by hand under them) are dropped, so they cannot come back. */
    fun settlePips(): UiState {
        val over = pipFolds.filter { (id, fold) -> foldOver(session(id)?.browserView, fold) }.keys
        return if (over.isEmpty()) this else copy(pipFolds = pipFolds - over, pipTabs = pipTabs - over)
    }

    /** The chat's agent is using the picture-in-picture's tab right now (the red dot). */
    fun pipLive(session: SessionInfo?): Boolean {
        val view = session?.browserView ?: return false
        return view.live && view.tab == pip(session)?.tab
    }
}

/** The picture-in-picture's size in pixels until it has measured itself (the server sends frames no larger). */
private const val PIP_BOX = 480

/** How long the app keeps to the old stream after a server said it has no tab socket, before it asks again. */
private const val NO_TAB_LIVE_MS = 10 * 60_000L

const val NEW_DRAFT = "new"

/** The draft of the board's new-card sheet, and of the sheet that changes a card's idea. */
const val CARD_DRAFT = "card"
fun cardEditDraft(cardId: String) = "card-edit-$cardId"

/** Files shared into Krewd from another app before a chat is picked for them (kept like any draft). */
const val SHARE_DRAFT = "share"

/** At most this many files are taken from one share. */
const val MAX_SHARE_FILES = 30

/** Settings > Chats & storage (storage, archived chats, deleting old chats). */
const val SETTINGS_CHATS = "chats"

/** Settings > Plan usage (each agent's subscription limits, from its own usage command). */
const val SETTINGS_USAGE = "usage"

/** At most this many chats attached with @ to one message. */
const val MAX_DRAFT_CHATS = 5

/** At most this many margin notes in one message (the server takes 20), each quoting at most this much. */
const val MAX_DRAFT_NOTES = 20

/** A queued message just removed: Undo shows [at] its place in the queue. */
data class QueueUndo(val sessionId: String, val messageId: String, val at: Int)
private const val QUEUE_UNDO_MS = 6_000L
/** The id a new card is saved with, kept until the server has it. */
private const val CARD_ID_DRAFT = "card-id"
const val MAX_NOTE_QUOTE = 4000

/** The draft key of the new-task sheet when it starts a side session of [parentId]. */
fun sideDraft(parentId: String) = "side-$parentId"

/** The draft key of the sheet that sends proposal [id]. */
fun proposalDraft(id: String) = "proposal-$id"
/** Width of the tab stills on working cards, in pixels. */
const val SNAPSHOT_WIDTH = 360
const val UNDO_MS = 3_000L

/** How many previewed files the cache keeps (newest first). */
const val PREVIEW_KEEP = 30
const val HANDED_IMAGE_KEEP = 200
/** Handed-back pictures bigger than this stay a download chip instead of showing in the chat. */
const val HANDED_IMAGE_MAX = 40L shl 20
private const val CHAT_FILES_KEPT = 20
private const val HANDED_UNSIZED_FRESH_MS = 5 * 60_000L

/**
 * The app's state and its one connection to the server. It lives as long as the process (see
 * [KrewdApplication]), not the screen, so the long poll and its notifications keep going while the app
 * is in the background and the live-activity service keeps the process alive.
 *
 * Every change on the server is a durable event, so reconnecting just continues from the last seq.
 */
class KrewdViewModel(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = Prefs(app)
    private val _state = MutableStateFlow(
        UiState(
            settings = prefs.load(), highQuality = prefs.highQuality(), savedPrompts = prefs.savedPrompts(),
            newTaskText = prefs.textDraft(NEW_DRAFT),
            shareText = prefs.textDraft(SHARE_DRAFT),
            draftChats = prefs.chatDraftKeys().associateWith { prefs.chatDraft(it) }.filterValues { it.isNotEmpty() },
            draftNotes = prefs.noteDraftKeys().associateWith { prefs.noteDraft(it) }.filterValues { it.isNotEmpty() },
            edits = prefs.edits(),
            swipeToNote = prefs.swipeToNote(), autoShareLocation = prefs.autoShareLocation(), codeWrap = prefs.codeWrap(), filesAsList = prefs.filesAsList(), glassClarity = prefs.glassClarity(), glassEnabled = prefs.glassEnabled(),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** The connection in use, null while offline; [apiFlow] lets workers wait for one. */
    private val apiFlow = MutableStateFlow<KrewdApi?>(null)
    private var api: KrewdApi?
        get() = apiFlow.value
        set(value) { apiFlow.value = value }
    @Volatile private var creds: Credentials = Credentials.of(prefs.load())

    /** The activity in front, for the fingerprint prompt and the security key's NFC tap. */
    @Volatile var activity: java.lang.ref.WeakReference<android.app.Activity>? = null

    init {
        // The app's own picks are kept on the server too, so a new phone starts where the old one was.
        prefs.onChange = { key, value -> api?.let { client -> scope.launch(Dispatchers.IO) { runCatching { client.setPref(key, value) } } } }
        // Voice input sends through the same connection, and waits while the app is offline; what it hears goes into
        // the chat's composer draft.
        Voice.bind({ apiFlow.filterNotNull().first() }) { chat, change ->
            scope.launch(Dispatchers.Main) { addHeard(chat, change) }
        }
    }
    private var loop: Job? = null
    /** [inForeground] as a flow: the live connection rests while the app is away (push brings alerts then). */
    private val front = MutableStateFlow(false)
    private var timeline: Timeline? = null
    private val pendingLive = ArrayList<Event>()
    private val live = LinkedHashMap<String, LiveTask>()

    /** Whether the app is on screen (MainActivity started). Off until then: a push can start the process alone. */
    @Volatile var inForeground = false
        set(value) {
            val was = field
            field = value
            front.value = value
            if (value != was) streamVisibility(value)
            if (value && !was) autoShareLocations()  // a request that could not be answered from Recents
            if (value != was) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (value) connLog.add("front", "away_s" to (if (leftAt > 0) (now - leftAt) / 1000 else null),
                    "connection" to _state.value.connection.javaClass.simpleName, "service" to keepLiveFlow.value)
                else { leftAt = now; connLog.add("back", "service" to keepLiveFlow.value) }
            }
            // Back in front: a failure from while the app was away does not count; check the connection now.
            if (value && !was) freshStart()
            if (value && !was) kick(Kick.Resume)
            if (value && !was) markSeen()  // the open chat is on screen again
        }
    private var leftAt = 0L

    /**
     * The live view stops while the app is in the background and starts fresh when it comes back: the old
     * connection has usually died with the phone asleep, and would show a frozen picture until it timed out.
     */
    private fun streamVisibility(visible: Boolean) {
        val tabId = watched ?: return
        if (!visible) stopStream() else api?.let { startStream(it, tabId, keepFrame = true) }
    }

    // The agents' browser. Frames live in their own flow so a new picture does not re-render everything.
    private val _frame = MutableStateFlow<BrowserFrame?>(null)
    val frame: StateFlow<BrowserFrame?> = _frame.asStateFlow()
    private var streamJob: Job? = null
    @Volatile private var stream: FrameStream? = null
    /** The watched tab's socket while it is open: its frames come down it and its input goes up it. */
    @Volatile private var tabLive: TabLive? = null
    /** A server older than 0.57 has no tab socket: until this time the stream and the input take the old ways. */
    @Volatile private var noTabLiveUntil = 0L
    /** Whether the stream is the Browser screen's (full-size frames once the page is still) or the picture-in-picture's. */
    @Volatile private var streamSharp = true
    /** The pixels the watched tab's picture covers: the server sends frames no larger. */
    @Volatile private var streamBox = 0 to 0
    private var screenBox: Pair<Int, Int>? = null
    @Volatile private var watched: String? = null
    private val tabOrder = ArrayList<String>()

    fun connect() {
        loop?.cancel()
        val settings = _state.value.settings
        if (settings.token != creds.token || settings.deviceId != creds.deviceId) creds = Credentials.of(settings)
        if (!settings.configured) {
            _state.update { it.copy(connection = Connection.NotSetUp) }
            return
        }
        loop = scope.launch(Dispatchers.IO) { runLoop(settings) }
    }

    /**
     * The connection in use, for the phone control service ([app.krewd.phone.PhoneLink]): when the app has none (the
     * service may have started the process), it starts one and waits up to [timeoutMs] for it. Null when Krewd is not
     * set up or cannot be reached.
     */
    suspend fun apiForPhone(timeoutMs: Long): KrewdApi? {
        api?.let { return it }
        if (!_state.value.settings.configured) return null
        if (loop?.isActive != true) withContext(Dispatchers.Main) { if (loop?.isActive != true) connect() }
        return withTimeoutOrNull(timeoutMs) { apiFlow.first { it != null } }
    }

    /** This phone's device id once paired (the phone a phone question's Allow names). */
    fun deviceId(): String? = creds.deviceId.takeIf { creds.paired }

    fun saveSettings(settings: ConnectionSettings) {
        // Another server (a new token): nothing kept from the old one shows.
        if (settings.token != prefs.load().token) cache.clear()
        prefs.save(settings)
        _state.update { it.copy(settings = prefs.load()) }
        connect()
    }

    /** A krewd://connect link (from `./master.sh token`): asks before it replaces the server settings. */
    fun openConnectLink(uri: android.net.Uri) {
        if (uri.scheme != "krewd" || uri.host != "connect") return
        val addresses = uri.getQueryParameters("a").flatMap(ConnectionSettings::parseAddresses).distinct()
        // No token once the owner's security key is registered: this phone then pairs with the key.
        val token = uri.getQueryParameter("t").orEmpty()
        if (addresses.isEmpty()) {
            _state.update { it.copy(message = "That connect link is incomplete") }
            return
        }
        val pin = uri.getQueryParameter("p").orEmpty()
        val keep = prefs.load().takeIf { it.paired && token.isBlank() }  // same server, already paired: keep this phone's id
        _state.update { it.copy(pendingConnect = ConnectionSettings(addresses, token, pin, keep?.deviceId.orEmpty()), navTab = NavTab.SETTINGS) }
    }

    /**
     * Pasted text that holds a krewd://connect link, for the owner on the same phone as the code: a phone camera or
     * QR app often only copies the link, and a terminal copy can wrap it over several lines. Returns false when none.
     */
    fun pasteConnectCode(text: String?): Boolean {
        val link = text?.let(::findConnectLink)
        if (link == null) {
            _state.update { it.copy(message = "No Krewd connect code to paste. On the server, run ./master.sh token and copy its krewd://connect link") }
            return false
        }
        openConnectLink(android.net.Uri.parse(link))
        return true
    }

    fun answerConnectLink(accept: Boolean) {
        val pending = _state.value.pendingConnect ?: return
        _state.update { it.copy(pendingConnect = null) }
        if (accept) saveSettings(pending)
    }

    /**
     * The first address that answers; when none does, the local network is searched for the server (a router
     * change may have moved it) and a found address is saved first in the list.
     */
    private suspend fun reach(settings: ConnectionSettings): KrewdApi = try {
        KrewdApi.race(settings, creds)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The search only helps on a local network, and takes seconds: at most once a minute.
        val now = android.os.SystemClock.elapsedRealtime()
        if (settings.pin.isBlank() || !network.onLocalNetwork || now - lastDiscovery < DISCOVERY_EVERY_MS) throw e
        lastDiscovery = now
        val found = Discovery.find(app, settings.pin).filterNot { it in settings.addresses }
        if (found.isEmpty()) throw e
        val client = try {
            KrewdApi.race(settings, creds, found).takeIf { it.verified == Verified.Pin }
        } catch (other: CancellationException) {
            throw other
        } catch (_: Exception) {
            null
        } ?: throw e
        prefs.save(settings.copy(addresses = listOf(client.baseUrl) + settings.addresses))
        _state.update { it.copy(settings = prefs.load()) }
        client
    }

    private var lastDiscovery = 0L

    /** Why the long poll was ended on purpose: [Resume] polls again on the same route, the others reconnect. */
    private enum class Kick { Resume, Network, Home }

    /** Ends a connection attempt quietly, to connect again at once (a network change, a home route found). */
    private class Reconnect : Exception()

    private val kickReason = java.util.concurrent.atomic.AtomicReference<Kick?>(null)
    /** Ends the wait between reconnects early. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Asks the home-route check to try now. */
    private val homeWake = Channel<Unit>(Channel.CONFLATED)
    /** A home route that answered while the app was on another one: the next connection uses it. */
    @Volatile private var homeApi: KrewdApi? = null

    /**
     * Checks the connection now instead of waiting for a dead one to time out: ends the long poll (or the wait
     * before the next try). A stronger reason wins when several come at once.
     */
    private fun kick(reason: Kick) {
        kickReason.getAndUpdate { old -> if (old == null || reason.ordinal > old.ordinal) reason else old }
        wake.trySend(Unit)
        if (reason == Kick.Resume) homeWake.trySend(Unit)
        // Closing a TLS socket may write to the network: never on the main thread.
        scope.launch(Dispatchers.IO) {
            when (reason) {
                // The live connection is kept if it was heard from just now; otherwise it must answer at once.
                Kick.Resume -> checkLive()
                Kick.Network, Kick.Home -> closeLive(if (reason == Kick.Network) "network changed" else "home route found")
            }
            api?.abortPoll()
        }
    }

    private var networkKick: Job? = null
    private val network = NetworkWatch(app) {
        // A switch often comes as "lost" then "available": one check for both.
        scope.launch {
            networkKick?.cancel()
            networkKick = launch {
                delay(NETWORK_SETTLE_MS)
                kick(Kick.Network)
            }
        }
    }

    /**
     * While connected over another route (Tailscale, a domain), tries the home addresses every
     * [Timing.HOME_CHECK_MS] while the app is in front, and when one answers, switches to it.
     */
    private fun watchHome(client: KrewdApi): Job? {
        val settings = prefs.load()
        val home = settings.addresses.filter(ConnectionSettings::isLocal)
        if (ConnectionSettings.isLocal(client.baseUrl) || home.isEmpty()) return null
        return scope.launch(Dispatchers.IO) {
            while (api === client) {
                withTimeoutOrNull(Timing.HOME_CHECK_MS) { homeWake.receive() }
                if (!inForeground || !network.onLocalNetwork || api !== client) continue
                val found = try {
                    KrewdApi.race(settings, creds, home).takeIf { it.verified == Verified.Pin }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: continue
                if (api !== client) return@launch
                homeApi = found
                kick(Kick.Home)
                return@launch
            }
        }
    }

    /**
     * Over an address an authority vouches for (Tailscale, a domain), learn the server's own certificate pin,
     * so the home network address can be checked too. Never learned over a pinned or plain connection.
     */
    private fun learnPin(client: KrewdApi) {
        if (client.verified != Verified.Authority) return
        val pin = runCatching { client.tlsPin() }.getOrNull() ?: return
        val current = prefs.load()
        if (pin != current.pin) {
            prefs.save(current.copy(pin = pin))
            _state.update { it.copy(settings = prefs.load()) }
        }
    }

    // The live connection (see /api/live in docs/api.md)

    /** The connection service runs (Krewd is in Recents): the live connection stays while the app is away. */
    private val keepLiveFlow = MutableStateFlow(false)
    /** The live connection is wanted: the app is on screen, or the connection service keeps it. */
    private val wantLive = kotlinx.coroutines.flow.combine(front, keepLiveFlow) { f, k -> f || k }
    @Volatile private var liveSocket: LiveSocket? = null
    /** Why the live connection was closed on purpose (null: it was not). */
    @Volatile private var liveCloseReason: String? = null
    private val lastHeard = java.util.concurrent.atomic.AtomicLong(0)
    /** The newest event seen, where a new live connection continues from. */
    @Volatile private var lastSeq = 0L
    /** When the connection was lost (0: it is not), for Reconnecting vs Offline. */
    @Volatile private var downSince = 0L
    /** The version that last answered, to see that another one does. */
    @Volatile private var serverVersion = ""
    /** The last failure was a refusal (the token or the certificate): Offline at once, and not cleared on return. */
    @Volatile private var refused = false
    /** When the lists were last loaded, to load them again (instead of replaying events) after a long time away. */
    @Volatile private var loadedAt = 0L
    /** False for a server without /api/live: the long poll it knows. */
    @Volatile private var useLive = true
    private var offlineFlip: Job? = null
    val connLog = ConnLog(app)
    private val cache = StateCache(app)

    /** From [LiveService]: whether the live connection may stay while the app is away. */
    fun keepLive(on: Boolean, why: String) {
        if (keepLiveFlow.value == on) return
        keepLiveFlow.value = on
        connLog.add(if (on) "service-on" else "service-off", "why" to why)
        if (!on && !inForeground) scope.launch(Dispatchers.IO) { closeLive("resting ($why)") }
    }

    /** Ends the live connection on purpose; the loop then connects again at once (or rests, when it is not wanted). */
    private fun closeLive(why: String) {
        val socket = liveSocket ?: return
        liveCloseReason = why
        connLog.add("close", "why" to why)
        socket.close()
    }

    /**
     * Back in front: a live connection heard from in the last [Timing.RESUME_FRESH_MS] is kept; otherwise it is sent a
     * ping and must answer within [Timing.RESUME_CHECK_MS], or it is replaced at once. Call off the main thread.
     */
    private suspend fun checkLive() {
        val socket = liveSocket ?: return
        val heard = lastHeard.get()
        if (android.os.SystemClock.elapsedRealtime() - heard < Timing.RESUME_FRESH_MS) return
        try {
            socket.send(ping())
        } catch (e: Exception) {
            connLog.add("resume-check", "ok" to false, "error" to e.toString())
            closeLive("resume check failed to send")
            return
        }
        val answered = withTimeoutOrNull(Timing.RESUME_CHECK_MS) {
            while (lastHeard.get() == heard) delay(50)
            true
        } == true
        connLog.add("resume-check", "ok" to answered)
        if (!answered && liveSocket === socket) closeLive("no answer on return")
    }

    private fun ping() = JSONObject().put("type", "ping").put("id", System.currentTimeMillis()).toString()

    /** Back in front while not connected: the failures from while the app was away do not count toward Offline. */
    private fun freshStart() {
        val c = _state.value.connection
        if (refused || (c !is Connection.Offline && c !is Connection.Reconnecting && c !is Connection.NoNetwork)) return
        downSince = android.os.SystemClock.elapsedRealtime()
        _state.update { it.copy(downSince = downSince, connection = if (network.hasNetwork) Connection.Reconnecting() else Connection.NoNetwork) }
    }

    /** Connected (again): the state says so, the clock of [downSince] stops, and the connection log goes to the server. */
    private fun markOnline(client: KrewdApi, version: String, why: String) {
        offlineFlip?.cancel()
        refused = false
        val now = android.os.SystemClock.elapsedRealtime()
        val downFor = if (downSince > 0) now - downSince else 0L
        downSince = 0L
        val before = _state.value.connection
        val back = version.takeIf { isBack(_state.value.restartingSince, serverVersion, it) }
        if (version.isNotBlank()) serverVersion = version
        _state.update {
            it.copy(
                connection = Connection.Online(client.label, version.ifBlank { (it.connection as? Connection.Online)?.version.orEmpty() }, client.secure),
                restartingSince = 0, downSince = 0, back = back ?: it.back,
            )
        }
        if (back != null) scope.launch { delay(Timing.BACK_MS); _state.update { it.copy(back = null) } }
        if (before !is Connection.Online || downFor > 0) {
            connLog.add("online", "why" to why, "route" to client.label, "down_ms" to downFor, "live" to useLive, "front" to inForeground)
        }
        scope.launch(Dispatchers.IO) {
            runCatching { connLog.send { client.clientLog(it) } }
                .onFailure { android.util.Log.i("Krewd", "connection log not sent yet: $it") }
        }
    }

    /**
     * Not connected: Reconnecting (Connecting before the first connection) while it retries, No network when the phone
     * has none, Offline with [reason] after [Timing.OFFLINE_AFTER_MS] of failing or at once when [refusal].
     */
    private fun markDown(reason: String, refusal: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (downSince == 0L) downSince = now
        refused = refusal
        val connection = when {
            refusal -> Connection.Offline(reason)
            !network.hasNetwork -> Connection.NoNetwork
            now - downSince >= Timing.OFFLINE_AFTER_MS -> Connection.Offline(reason)
            loadedAt > 0 -> Connection.Reconnecting(reason)
            else -> Connection.Connecting
        }
        _state.update { it.copy(connection = connection, downSince = downSince) }
        connLog.add("down", "reason" to reason, "down_ms" to now - downSince, "network" to network.hasNetwork, "front" to inForeground)
        offlineFlip?.cancel()
        val left = Timing.OFFLINE_AFTER_MS - (now - downSince)
        if (!refusal && left > 0) offlineFlip = scope.launch {
            delay(left + 50)
            if (downSince > 0 && _state.value.connection.let { it is Connection.Reconnecting || it is Connection.Connecting }) {
                _state.update { it.copy(connection = Connection.Offline(reason)) }
            }
        }
    }

    /** The lists Krewd kept from last time, shown at once while the first connection is made (once per process). */
    private fun restoreCache() {
        if (_state.value.sessions.isNotEmpty()) return
        val kept = cache.readState() ?: return
        val client = KrewdApi("https://kept.invalid", creds, "")
        val snap = runCatching { client.parseSnapshot(kept) }.getOrNull() ?: return
        _state.update {
            it.copy(
                engines = snap.state.engines, sessions = snap.sessions, routines = snap.routines,
                reminders = snap.reminders, waits = snap.waits, needs = snap.needs, board = snap.board, cards = snap.cards, projects = snap.projects,
            )
        }
        keepBoard(kept)
        rawSessions.clear()
        kept.optJSONArray("sessions").objects().forEach { o -> o.optString("id").takeIf { it.isNotEmpty() }?.let { rawSessions[it] = o } }
        connLog.add("restored", "sessions" to snap.sessions.size)
        _state.value.openSessionId?.let { id -> scope.launch(Dispatchers.IO) { showKeptChat(id) } }
    }

    /** The sessions as the server sent them (snapshot, then `session` events), for the copy kept on the phone. */
    private val rawSessions = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    @Volatile private var keptSnapshot: JSONObject? = null
    /** The board and its cards as the server sent them, for the same copy. */
    @Volatile private var rawBoard: JSONObject? = null
    private val rawCards = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    private fun keepBoard(snapshot: JSONObject) {
        val o = snapshot.optJSONObject("board")
        rawBoard = o?.optJSONObject("board")
        rawCards.clear()
        o?.optJSONArray("cards").objects().forEach { c -> rawCards[c.optString("id")] = c }
    }

    /** Keeps the lists for the next start (the snapshot with the sessions as they are now). Off the main thread. */
    private fun saveCache() {
        val base = keptSnapshot ?: return
        val copy = JSONObject(base.toString())
        val order = _state.value.sessions.mapNotNull { rawSessions[it.id] }
        copy.put("sessions", org.json.JSONArray(order))
        rawBoard?.let { b ->
            copy.put("board", JSONObject().put("board", b).put("cards", org.json.JSONArray(_state.value.cards.mapNotNull { rawCards[it.id] })))
        }
        _state.value.projects?.let { all -> copy.put("projects", org.json.JSONArray(all.map { JSONObject().put("id", it.id).put("name", it.name) })) }
        cache.saveState(copy)
    }

    fun storageRegistration() = act { client ->
        PhoneStorage.register(app, client, _state.value.settings.deviceId)
    }

    /** Everything at once (one snapshot); a server without it gets the lists one call each. Returns the version. */
    private fun load(client: KrewdApi): String {
        val snap = client.snapshot()
        if (snap == null) {
            useLive = false
            return loadOneByOne(client)
        }
        useLive = true
        lastSeq = snap.state.lastSeq
        keptSnapshot = snap.raw
        rawSessions.clear()
        snap.raw.optJSONArray("sessions").objects().forEach { o -> o.optString("id").takeIf { it.isNotEmpty() }?.let { rawSessions[it] = o } }
        keepBoard(snap.raw)
        syncPrefs(client, snap.prefs)
        val sessions = snap.sessions.filterNot { it.id == _state.value.pendingDelete?.id }
        _state.update {
            it.copy(
                engines = snap.state.engines, sessions = sessions, approvals = snap.approvals, secrets = snap.secrets,
                asks = snap.asks, proposals = snap.proposals, archived = null, routines = snap.routines,
                reminders = snap.reminders, waits = snap.waits, needs = snap.needs, board = snap.board, cards = snap.cards, projects = snap.projects,
                openCardId = it.openCardId?.takeIf { id -> snap.cards.any { c -> c.id == id } },
            ).settlePips()
        }
        afterLoad(client, sessions)
        scope.launch(Dispatchers.IO) { saveCache() }
        return snap.version
    }

    private fun loadOneByOne(client: KrewdApi): String {
        val version = (client.health ?: client.health()).optString("version")
        val server = client.state()
        lastSeq = server.lastSeq
        val sessions = client.sessions().filterNot { it.id == _state.value.pendingDelete?.id }
        val approvals = client.approvals()
        val secrets = runCatching { client.secrets() }.getOrDefault(emptyList())
        val asks = runCatching { client.asks() }.getOrDefault(emptyList())
        val proposals = runCatching { client.proposals() }.getOrDefault(emptyList())
        syncPrefs(client, null)
        val routines = runCatching { client.routines() }.getOrDefault(_state.value.routines)
        val reminders = runCatching { client.reminders() }.getOrDefault(_state.value.reminders)
        val needs = runCatching { client.needs() }.getOrDefault(_state.value.needs)
        _state.update {
            it.copy(
                engines = server.engines, sessions = sessions, approvals = approvals, secrets = secrets, asks = asks,
                proposals = proposals, archived = null, routines = routines, reminders = reminders, needs = needs,
            ).settlePips()
        }
        afterLoad(client, sessions)
        return version
    }

    private fun afterLoad(client: KrewdApi, sessions: List<SessionInfo>) {
        loadedAt = android.os.SystemClock.elapsedRealtime()
        autoShareLocations()
        syncLive(sessions)
        _state.value.openSessionId?.let { loadTimeline(client, it) }
        _state.value.openRoutineId?.let { loadRoutine(client, it) }
    }

    private suspend fun runLoop(settings: ConnectionSettings) {
        var attempt = 0
        restoreCache()
        if (_state.value.connection !is Connection.Online) _state.update { it.copy(connection = Connection.Connecting) }
        var reuse: KrewdApi? = null
        while (true) {
            try {
                kickReason.set(null)
                // Not wanted (the app is away and the connection service is off): rest until it is.
                if (!(front.value || keepLiveFlow.value)) {
                    connLog.add("rest")
                    wantLive.first { it }
                }
                val t0 = android.os.SystemClock.elapsedRealtime()
                // Settings learned while connecting (a pin, a found address) count; a new token restarts the loop.
                val client = homeApi?.also { homeApi = null } ?: reuse
                    ?: reach(prefs.load().takeIf { it.token == settings.token } ?: settings)
                reuse = null
                learnPin(client)
                val stale = loadedAt == 0L || android.os.SystemClock.elapsedRealtime() - loadedAt > Timing.RELOAD_AFTER_MS ||
                    api == null && downSince > 0 && android.os.SystemClock.elapsedRealtime() - downSince > Timing.RELOAD_AFTER_MS
                val version = if (stale || !useLive) load(client) else ""
                api = client
                // A live view asked for while offline, or still on the last connection's address, starts on this one.
                noTabLiveUntil = 0L  // a new connection may be to an updated server: ask for the tab socket again
                launchMain { watched?.let { if (inForeground && api === client) startStream(client, it, keepFrame = true) } }
                wakeOutbox()
                registerPush(client)
                // A fast reconnect after a server restart can skip the snapshot. Restore the file receiver too.
                if (PhoneStorage.enabled(app, settings.deviceId)) storageRegistration()
                if (version.isNotEmpty() || !useLive) markOnline(client, version.ifEmpty { (client.health?.optString("version")).orEmpty() }, "loaded")
                connLog.add("connect", "route" to client.label, "ms" to android.os.SystemClock.elapsedRealtime() - t0, "reloaded" to version.isNotEmpty())
                val home = watchHome(client)
                try {
                    if (useLive) runLive(client) { attempt = 0 } else runPoll(client) { attempt = 0 }
                } finally {
                    home?.cancel()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Reconnect) {
                // On purpose: connect again straight away. The old route stays in use (and shown) until the new
                // one answers; if none does, the failure below says so.
                attempt = 0
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive() // a replaced loop stops here
                val onPurpose = liveCloseReason
                liveCloseReason = null
                if (onPurpose != null) {
                    // Resting keeps the route; a network change, a better route or a dead link races the addresses again.
                    if (onPurpose.startsWith("resting")) reuse = api
                    attempt = 0
                    continue
                }
                if (e is LiveSocket.Refused && e.status == 404) {
                    connLog.add("no-live", "why" to "server without /api/live")
                    useLive = false
                    reuse = api
                    continue
                }
                if (e is SessionEnded) {
                    reuse = api
                    continue
                }
                api = null
                val refusal = (e is ApiException && e.code == 401) || e is javax.net.ssl.SSLPeerUnverifiedException ||
                    e.cause is java.security.cert.CertificateException
                val reason = when {
                    e is ApiException && e.code == 401 -> "The server did not accept this phone's token. $RECONNECT_HINT"
                    // Only a certificate check that failed: other TLS errors are a connection that broke.
                    e is javax.net.ssl.SSLPeerUnverifiedException || e.cause is java.security.cert.CertificateException ->
                        "The server's certificate is not the one this app trusts. $RECONNECT_HINT"
                    e is java.net.SocketTimeoutException -> "Krewd did not answer in time"
                    e is java.net.UnknownHostException -> "The server's name was not found (${e.message})"
                    else -> e.message ?: e.javaClass.simpleName
                }
                markDown(reason, refusal)
                if (e is ApiException && e.code == 401) {
                    if (!creds.paired) return
                    creds.session = null
                    if (e.message.orEmpty().contains("no longer allowed")) {
                        _state.update { it.copy(connection = Connection.Offline("This phone was removed from Krewd. Set it up again in Settings > Security")) }
                        return
                    }
                }
                // While the server restarts, try every second so the app is back as soon as it is.
                val restarting = _state.value.restartingSince.let { it > 0 && android.os.SystemClock.elapsedRealtime() - it < RESTART_LOST_MS }
                val wait = if (restarting) 1_000L else Timing.backoff(Timing.RETRY_DELAYS_MS, attempt)
                // A network change or the app coming back ends the wait early.
                withTimeoutOrNull(wait) { wake.receive() }
                attempt++
            }
        }
    }

    /** The live connection said its session ran out: a new one, then connect again at once. */
    private class SessionEnded : Exception()

    /**
     * One live connection on [client] until it ends (it only returns by throwing). Events are handled as they come;
     * a ping goes every [Timing.LIVE_PING_FRONT_MS] on screen ([Timing.LIVE_PING_BACK_MS] in Recents), and nothing
     * heard for that plus [Timing.LIVE_PONG_MS] ends it. Away from the app without the connection service it closes
     * after [Timing.BACKGROUND_GRACE_MS] (an app switch) and the loop rests.
     */
    private suspend fun runLive(client: KrewdApi, onReady: () -> Unit) = kotlinx.coroutines.coroutineScope {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val socket = client.openLive(lastSeq, Timing.LIVE_HELLO_MS)
        liveSocket = socket
        liveCloseReason = null
        lastHeard.set(android.os.SystemClock.elapsedRealtime())
        val helpers = ArrayList<Job>()
        // The read below blocks its thread: a cancelled loop (new settings, a new connect) closes the socket to end it.
        helpers += launch {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                socket.close()
            }
        }
        try {
            var ready = false
            while (true) {
                val text = socket.read()
                lastHeard.set(android.os.SystemClock.elapsedRealtime())
                val m = JSONObject(text)
                when (m.optString("type")) {
                    "ready" -> {
                        ready = true
                        onReady()
                        connLog.add("live", "ms" to android.os.SystemClock.elapsedRealtime() - t0, "route" to client.label)
                        markOnline(client, m.optString("version"), "live")
                        // The checks: a ping every so often, more often on screen; a dead link times the read out.
                        helpers += launch(Dispatchers.IO) {
                            while (true) {
                                val interval = if (front.value) Timing.LIVE_PING_FRONT_MS else Timing.LIVE_PING_BACK_MS
                                socket.readTimeout((interval + Timing.LIVE_PONG_MS).toInt())
                                val changed = withTimeoutOrNull(interval) { front.first { it != (interval == Timing.LIVE_PING_FRONT_MS) } }
                                if (changed != null) {
                                    // On or off screen: a ping now, so the read waiting on the old timeout returns
                                    // and the next one waits on the new schedule.
                                    runCatching { socket.send(ping()) }.onFailure { socket.close() }
                                    continue
                                }
                                runCatching { socket.send(ping()) }.onFailure { socket.close() }
                            }
                        }
                        // Away without the connection service: rest after a short grace (an app switch).
                        helpers += launch {
                            while (true) {
                                wantLive.first { !it }
                                if (withTimeoutOrNull(Timing.BACKGROUND_GRACE_MS) { wantLive.first { it } } == null) {
                                    withContext(Dispatchers.IO) { closeLive("resting (away, no service)") }
                                }
                            }
                        }
                    }
                    "events" -> {
                        val events = m.optJSONArray("events").objects().map(Event::from)
                        events.forEach(::handle)
                        lastSeq = maxOf(lastSeq, m.optLong("last_seq", lastSeq))
                    }
                    "restarting" -> {
                        connLog.add("restarting")
                        _state.update { it.copy(restartingSince = android.os.SystemClock.elapsedRealtime(), back = null) }
                    }
                    "pong" -> {}
                    "error" -> {
                        val status = m.optInt("status")
                        connLog.add("live-error", "status" to status, "detail" to m.optString("detail"))
                        if (status == 401 && creds.paired && ready) {
                            client.dropSession()
                            throw SessionEnded()
                        }
                        throw ApiException(status, m.optString("detail").ifBlank { "Krewd refused the live connection" })
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE") Unit
        } catch (e: Exception) {
            if (e !is CancellationException) connLog.add("live-end", "error" to e.toString(), "why" to liveCloseReason)
            throw e
        } finally {
            helpers.forEach { it.cancel() }
            socket.close()
            if (liveSocket === socket) liveSocket = null
        }
    }

    /** A server without /api/live: its long poll, until it fails or the app comes back (then it reconnects). */
    private suspend fun runPoll(client: KrewdApi, onAnswer: () -> Unit) {
        while (true) {
            when (kickReason.getAndSet(null)) {
                Kick.Network, Kick.Home, Kick.Resume -> throw Reconnect()
                null -> {}
            }
            if (!front.value && !keepLiveFlow.value) {
                if (withTimeoutOrNull(Timing.BACKGROUND_GRACE_MS) { wantLive.first { it } } == null) wantLive.first { it }
            }
            val (events, last) = try {
                client.events(lastSeq)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (kickReason.getAndSet(null) != null) throw Reconnect()
                throw e
            }
            currentCoroutineContext().ensureActive()
            onAnswer()
            events.forEach(::handle)
            lastSeq = maxOf(lastSeq, last)
        }
    }

    /** Away from the screen or short of memory: drop what loads again (pictures in memory, the browser's last frame). */
    fun trimMemory(level: Int) {
        images.evictAll()
        imageFiles.evictAll()
        if (!inForeground) _frame.value = null
        connLog.add("trim", "level" to level)
        scope.launch(Dispatchers.IO) { saveCache() }
    }

    private fun handle(event: Event) {
        val sid = event.sessionId
        when (event.kind) {
            "storage_request" -> {
                val id = _state.value.settings.deviceId
                // Storage results belong to the requesting chat, including connection failures.
                if (PhoneStorage.enabled(app, id)) track(silent = true) { client ->
                    PhoneStorage.handle(app, client, id, event.payload.getString("id"))
                }
            }
            "session" -> {
                val session = SessionInfo.from(event.payload)
                rawSessions[session.id] = event.payload
                _state.update { s ->
                    // Archived on another device: the archived list follows, so the Archived link and page stay right.
                    val archived = s.archived?.filterNot { it.id == session.id }?.let { if (session.archived) listOf(session) + it else it }
                    s.copy(sessions = upsert(s.sessions, session), archived = archived).settlePips()
                }
                if (session.isBusy) liveTask(session).also { it.title = session.title } else live.remove(sid)
                pushLive()
            }
            "turn_start" -> {
                if (_state.value.navTab == NavTab.BROWSER) refreshTabs()
                live[sid]?.let { it.activity = "Starting"; it.kind = "think"; it.since = System.currentTimeMillis(); it.toolIds.clear() }
                pushLive()
            }
            "tool" -> {
                val status = event.payload.optString("status")
                live[sid]?.toolIds?.add(event.payload.optString("tool_call_id", event.seq.toString()))
                if (status != "completed" && status != "failed") {
                    live[sid]?.let {
                        it.activity = event.payload.optString("title", "Working")
                        it.kind = faceKind(event.payload.optString("kind"))
                    }
                    pushLive()
                }
            }
            "text" -> live[sid]?.let {
                val thought = event.payload.optString("role") == "thought"
                val next = if (thought) "Thinking" else "Writing the reply"
                if (it.activity != next && !it.waiting) { it.activity = next; it.kind = if (thought) "think" else "write"; pushLive() }
            }
            // The picture-in-picture follows the session's browser_view (a `session` event); this is the activity line.
            "browser" -> live[sid].also {
                if (_state.value.navTab == NavTab.BROWSER) refreshTabs()
            }?.let {
                val host = event.payload.optString("url").substringAfter("://").substringBefore('/').removePrefix("www.")
                it.activity = "Browsing $host"
                it.kind = "read"
                pushLive()
            }
            // Notifications come from the server's alerts: by push when this phone has it, else from here while open.
            "alert" -> {
                val alert = AlertInfo.from(event.payload)
                if (!_state.value.push.active) AlertCenter.fromEvent(app, alert)
            }
            "needs" -> {
                val item = NeedItem.from(event.payload)
                _state.update { s -> s.copy(needs = s.needs.filterNot { it.id == item.id } + listOfNotNull(item.takeIf { it.open })) }
                if (!item.open) AlertCenter.clearNeeds(app, item.id)
            }
            "routine" -> routineEvent(event.payload)
            "reminder" -> {
                val id = event.payload.optString("id")
                val reminder = if (event.payload.optBoolean("deleted")) null else runCatching { Reminder.from(event.payload) }.getOrNull()
                _state.update { s -> s.copy(reminders = Reminder.sorted(s.reminders.filterNot { it.id == id } + listOfNotNull(reminder))) }
            }
            "waits" -> {
                val all = event.payload.optJSONArray("waits").objects().map(Wait::from)
                _state.update { it.copy(waits = all) }
            }
            "projects" -> {
                val all = event.payload.optJSONArray("projects").objects().map(Project::from)
                _state.update { it.copy(projects = all) }
            }
            "board" -> {
                rawBoard = event.payload
                _state.update { it.copy(board = Board.from(event.payload)) }
            }
            "card" -> {
                val id = event.payload.optString("id")
                if (event.payload.optBoolean("deleted")) cardGone(id)
                else {
                    rawCards[id] = event.payload
                    keepCard(BoardCard.from(event.payload))
                }
            }
            "prompts" -> event.payload.optJSONArray("prompts")?.let { setSavedPrompts(it.strings()) }
            "chat_deleted" -> chatGone(event.payload.optString("id"))
            "proposal" -> {
                val proposal = Proposal.from(event.payload)
                _state.update { s ->
                    val rest = s.proposals.filterNot { it.id == proposal.id }
                    s.copy(proposals = if (proposal.pending) rest + proposal else rest)
                }
            }
            "secret" -> {
                val ask = SecretAsk.from(event.payload)
                _state.update { s ->
                    val rest = s.secrets.filterNot { it.id == ask.id }
                    s.copy(secrets = if (ask.pending) rest + ask else rest)
                }
                live[sid]?.let {
                    it.waiting = ask.pending
                    it.activity = if (!ask.pending) "Continuing" else if (ask.sudo) "Needs you: approve an admin command" else if (ask.command != null) "Needs you: a secret for a command" else "Needs you: sign in on ${ask.site}"
                    pushLive()
                }
            }
            "ask" -> {
                val ask = AgentAsk.from(event.payload)
                _state.update { s ->
                    val rest = s.asks.filterNot { it.id == ask.id }
                    s.copy(asks = if (ask.pending) rest + ask else rest)
                }
                live[sid]?.let {
                    it.waiting = ask.pending
                    it.activity = if (!ask.pending) "Continuing" else if (ask.wantsLocation) "Needs you: share your location" else if (ask.wantsPhone) "Needs you: allow phone control" else "Needs your answer: ${ask.question}"
                    pushLive()
                }
                if (ask.pending && ask.wantsLocation) autoShareLocations()
            }
            "approval" -> {
                val approval = Approval.from(event.payload)
                _state.update { s ->
                    val rest = s.approvals.filterNot { it.id == approval.id }
                    s.copy(approvals = if (approval.pending) rest + approval else rest)
                }
                live[sid]?.let {
                    it.waiting = approval.pending
                    it.activity = if (approval.pending) "Needs your OK: ${approval.title}" else "Continuing"
                    pushLive()
                }
            }
            "turn_end" -> {
                if (_state.value.navTab == NavTab.BROWSER) refreshTabs()
            }
        }
        if (sid == _state.value.openSessionId) {
            val snapshot = synchronized(pendingLive) {
                val current = timeline
                if (current == null) {
                    pendingLive.add(event)
                    null
                } else if (current.apply(event)) {
                    chatEvents.add(event)
                    current.snapshot()
                } else {
                    null
                }
            }
            if (snapshot != null) {
                _state.update { it.copy(timeline = snapshot) }
                if (chatFresh) checkEdit(sid, snapshot)
                dropStored()
                saveChatSoon(sid)
            }
            markSeen()
        }
    }

    // unread replies

    /** The newest event of each chat already reported as seen, so one view is reported once. */
    private val readSent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The open chat is on screen with its timeline loaded: tell the server the owner has seen it up to the
     * newest event shown, so its unread dot on Home goes (on every device). A reply that lands later is unread
     * again until it is shown too.
     */
    private fun markSeen() {
        val s = _state.value
        val id = s.openSessionId ?: return
        if (!inForeground || s.timelineLoading || s.session(id)?.unread != true) return
        val seq = synchronized(pendingLive) { timeline?.lastSeq }?.takeIf { it > 0 } ?: return
        val client = api ?: return
        if ((readSent.put(id, seq) ?: -1) >= seq) return
        _state.update { st -> st.copy(sessions = st.sessions.map { if (it.id == id) it.copy(unread = false) else it }) }
        scope.launch(Dispatchers.IO) {
            try {
                val session = client.markRead(id, seq)
                _state.update { it.copy(sessions = upsert(it.sessions, session)) }
            } catch (e: Exception) {
                readSent.remove(id)  // the next view or reply tries again
                _state.update { st -> st.copy(sessions = st.sessions.map { if (it.id == id) it.copy(unread = true) else it }) }
                android.util.Log.w("Krewd", "marking chat $id read failed", e)
            }
        }
    }

    /** From Home's swipe right: the chat counts as seen up to its newest reply, without opening it. */
    fun markRead(id: String) = act { client ->
        _state.update { st -> st.copy(sessions = st.sessions.map { if (it.id == id) it.copy(unread = false) else it }) }
        try {
            val session = client.markRead(id, null)
            _state.update { it.copy(sessions = upsert(it.sessions, session)) }
        } catch (e: Exception) {
            _state.update { st -> st.copy(sessions = st.sessions.map { if (it.id == id) it.copy(unread = true) else it }) }
            throw e
        }
    }

    /** From a chat's menu: its newest reply shows as unread on Home again. */
    fun markUnread(id: String) = act { client ->
        readSent.remove(id)
        val session = client.markRead(id, null, unread = true)
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    private fun routineEvent(payload: JSONObject) {
        val id = payload.optString("id")
        if (payload.optBoolean("deleted")) {
            _state.update { s ->
                s.copy(
                    routines = s.routines.filterNot { it.id == id },
                    openRoutineId = s.openRoutineId.takeUnless { it == id },
                    routineDetail = s.routineDetail?.takeUnless { it.id == id },
                )
            }
            return
        }
        val routine = runCatching { Routine.from(payload) }.getOrNull() ?: return
        _state.update { s -> s.copy(routines = upsertRoutine(s.routines, routine)) }
        // The open page shows the history too: fetch it again (runs change on every run).
        if (_state.value.openRoutineId == id) api?.let { client -> scope.launch(Dispatchers.IO) { loadRoutine(client, id) } }
    }

    private fun upsertRoutine(list: List<Routine>, routine: Routine): List<Routine> =
        (list.filterNot { it.id == routine.id } + routine)
            .sortedWith(compareByDescending<Routine> { it.enabled }.thenBy { it.nextRunAt ?: "9" }.thenBy { it.title })

    // live activity notifications

    private fun liveTask(session: SessionInfo): LiveTask = live.getOrPut(session.id) {
        LiveTask(session.id, session.title, engineName(session.id, session.engine), if (session.status == "waiting") "Needs your OK" else "Working", System.currentTimeMillis(), session.status == "waiting")
    }

    private fun syncLive(sessions: List<SessionInfo>) {
        val busy = sessions.filter { it.isBusy }
        live.keys.retainAll(busy.map { it.id }.toSet())
        busy.forEach { liveTask(it) }
        pushLive()
    }

    private fun pushLive() {
        // Resolving one request must not hide another one on the same turn.
        val current = _state.value
        for ((id, task) in live) {
            val reason = current.approvals.firstOrNull { it.sessionId == id && it.pending }?.let { "Needs your OK: ${it.title}" }
                ?: current.asks.firstOrNull { it.sessionId == id && it.pending }?.question
                ?: current.secrets.firstOrNull { it.sessionId == id && it.pending }?.reason
            if (reason != null) {
                task.waiting = true
                task.activity = reason
            } else if (task.waiting && current.session(id)?.status != "waiting") {
                task.waiting = false
                task.activity = "Continuing"
            }
        }
        val now = live.mapValues { (_, t) -> LiveInfo(t.activity, t.since, if (t.waiting) "needs" else t.kind, t.toolIds.size) }
        _state.update { it.copy(live = now) }
    }

    /** The face a tool's ACP kind gets: reading for looking things up, writing for changing things. */
    private fun faceKind(kind: String): String = when (kind) {
        "read", "search", "fetch" -> "read"
        "think" -> "think"
        else -> "write"
    }

    private fun engineName(sessionId: String, engineId: String? = null): String {
        val s = _state.value
        val id = engineId ?: s.sessions.firstOrNull { it.id == sessionId }?.engine
        return s.engine(id)?.name ?: id ?: "Krewd"
    }

    /** The owner has this chat open on screen right now (a card is enough then, no notification). */
    fun isLookingAt(sessionId: String?) = sessionId != null && inForeground && _state.value.openSessionId == sessionId

    /** The board or one of its cards is on screen. */
    fun isOnBoard() = inForeground && _state.value.let { it.navTab == NavTab.BOARD && it.openSessionId == null && it.openRoutineId == null }

    private fun upsert(list: List<SessionInfo>, session: SessionInfo): List<SessionInfo> {
        val rest = list.filterNot { it.id == session.id }
        if (session.id == _state.value.pendingDelete?.id) return rest
        val merged = if (session.archived) rest else rest + session
        return merged.sortedWith(compareByDescending<SessionInfo> { it.pinned }.thenByDescending { it.updatedAt })
    }

    // navigation

    // Push, alerts and Needs you

    @Volatile private var pushToken: String? = null
    @Volatile private var pushSentTo: String? = null

    /** FCM gave this phone a (new) token: Krewd gets it now, or at the next connection. */
    fun pushToken(token: String) {
        pushToken = token
        pushSentTo = null
        api?.let { client -> scope.launch(Dispatchers.IO) { registerPush(client) } }
    }

    /** Once per connection: this phone's push token to Krewd, and what Krewd answers about its FCM key. */
    private fun registerPush(client: KrewdApi) {
        if (!PushProvider.built) return
        scope.launch(Dispatchers.IO) {
            try {
                val token = pushToken ?: PushProvider.token(app)?.also { pushToken = it }
                if (token == null) {
                    _state.update { it.copy(push = it.push.copy(registered = false, error = "No push token (Google Play services?)")) }
                    return@launch
                }
                // Again on each connection until Krewd has its FCM key (it may be added later), then once per token.
                if (pushSentTo == client.baseUrl + token && _state.value.push.active) return@launch
                val answer = client.registerPush(token, BuildConfig.VERSION_NAME)
                pushSentTo = client.baseUrl + token
                _state.update {
                    it.copy(push = it.push.copy(registered = true, serverKey = answer.optBoolean("configured"),
                        project = answer.optStringOrNull("project"), error = answer.optStringOrNull("error")))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Krewd", "push registration failed", e)
                _state.update { it.copy(push = it.push.copy(error = e.message ?: "Push registration failed")) }
            }
        }
    }

    /**
     * What a push was about, from Krewd: over the open connection, else (the app was asleep) by racing the saved
     * addresses once. Throws when Krewd cannot be reached.
     */
    suspend fun fetchAlert(id: String): AlertInfo = withContext(Dispatchers.IO) {
        val client = api ?: KrewdApi.race(prefs.load(), creds)
        client.alert(id)
    }

    /** Tells Krewd the owner saw an alert (opened its notification, or Got it). */
    suspend fun ackAlertNow(id: String) = withContext(Dispatchers.IO) {
        (api ?: KrewdApi.race(prefs.load(), creds)).ackAlert(id)
    }

    fun ackAlert(id: String) {
        scope.launch { runCatching { ackAlertNow(id) }.onFailure { android.util.Log.w("Krewd", "ack of alert $id failed", it) } }
    }

    /** The owner's test of a level, through the server and FCM (Settings > Alerts). */
    fun testAlert(level: String) = act { client ->
        client.testAlert(level)
        launchMain { toast(if (_state.value.push.active) "Test sent: it arrives by push" else "Test sent: without push it shows only while Krewd is open") }
    }

    /** A notification for a Needs you card was tapped: the Krewd tab, scrolled to that card. */
    fun focusNeed(id: String) {
        closeSession()
        _state.update { it.copy(navTab = NavTab.TASKS, focusNeed = id) }
        api?.let { client -> scope.launch(Dispatchers.IO) { runCatching { client.needs() }.onSuccess { list -> _state.update { it.copy(needs = list) } } } }
    }

    fun focusNeedDone() = _state.update { it.copy(focusNeed = null) }

    /** Opened from a Critical alarm: the Krewd tab, at the top, where its card and Got it are. */
    fun focusAlarm() {
        closeSession()
        _state.update { it.copy(navTab = NavTab.TASKS, focusAlarm = true) }
    }

    fun focusAlarmDone() = _state.update { it.copy(focusAlarm = false) }

    /**
     * Done, Dismiss, Snooze, Open (wake a snoozed card, or bring one back) or Calendar on a card: the card goes (or
     * changes) at once and comes back as it was if the server says no. Done and Dismiss offer Undo for a few seconds.
     */
    fun needAction(item: NeedItem, action: String, until: java.time.Instant? = null) {
        val before = _state.value.needs
        val now = java.time.Instant.now()
        _state.update { s ->
            val needs = when (action) {
                "done", "dismissed" -> s.needs.filterNot { it.id == item.id }
                "snooze" -> s.needs.map { if (it.id == item.id) it.copy(snoozedUntil = until) else it }
                "open" -> s.needs.filterNot { it.id == item.id } + item.copy(status = "open", snoozedUntil = until)
                "calendar" -> s.needs.map {
                    if (it.id != item.id) it
                    else it.copy(
                        calendarAt = until,
                        snoozedUntil = when {
                            until != null && until.isAfter(now) -> until
                            it.snoozedUntil != null && it.snoozedUntil == it.calendarAt -> null
                            else -> it.snoozedUntil
                        },
                    )
                }
                else -> s.needs
            }
            val undo = if (action == "done" || action == "dismissed") NeedUndo(item, action, System.nanoTime()) else s.needUndo?.takeIf { it.item.id != item.id }
            s.copy(needs = needs, needUndo = undo, projectUndo = s.projectUndo.takeIf { undo == null })
        }
        if (action == "done" || action == "dismissed") AlertCenter.clearNeeds(app, item.id)
        val client = api ?: run {
            _state.update { it.copy(needs = before, needUndo = null, message = "Not connected to Krewd") }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val saved = client.needAction(item.id, action, until)
                if (saved.open) _state.update { s -> s.copy(needs = s.needs.map { if (it.id == saved.id) saved else it }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Krewd", "needs $action on ${item.id} failed", e)
                _state.update { it.copy(needs = before, needUndo = null, message = e.message ?: "Could not change the card") }
            }
        }
    }

    /** Undo on the bar: the card comes back as it was (snoozed again if it was snoozed). */
    fun undoNeed() {
        val undo = _state.value.needUndo ?: return
        _state.update { it.copy(needUndo = null) }
        needAction(undo.item, "open", undo.item.snoozedUntil?.takeIf { it.isAfter(java.time.Instant.now()) })
    }

    /** The Undo bar timed out (only if it still shows [seq]'s card). */
    fun needUndoExpired(seq: Long) = _state.update { if (it.needUndo?.seq == seq) it.copy(needUndo = null) else it }

    /** A card's link: a Krewd chat opens here, a web address in the browser; without one, the chat that raised it. */
    fun openNeed(item: NeedItem) {
        val link = item.link
        val chat = link?.let(::chatLinkId) ?: if (link == null) item.sessionId else null
        when {
            chat != null -> openSession(chat)
            link != null -> runCatching {
                app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { toast("No app can open $link") }
        }
    }

    fun navigate(tab: Int) {
        // Any way to another tab, or to the browser from one: its Back goes Home.
        if (tab != NavTab.BROWSER || _state.value.navTab != NavTab.BROWSER) browserFrom = null
        if (tab == NavTab.BOARD) AlertCenter.clearBoard(app, null)
        cardFrom = null
        _state.update { it.copy(navTab = tab, openCardId = null, cardOverChat = false, settingsPage = it.settingsPage.takeIf { _ -> tab == NavTab.SETTINGS }) }
    }

    /** Opens Settings > Chats & storage (also from the Krewd tab's Archived link). */
    fun openChatsStorage() = _state.update { it.copy(navTab = NavTab.SETTINGS, settingsPage = SETTINGS_CHATS) }

    fun closeSettingsPage() = _state.update { it.copy(settingsPage = null) }

    /** Opens Settings > Plan usage and asks the server for it (the last answer shows meanwhile). */
    fun openPlanUsage() {
        _state.update { it.copy(navTab = NavTab.SETTINGS, settingsPage = SETTINGS_USAGE) }
        loadPlanUsage(refresh = false)
    }

    /**
     * Asks every agent for its plan usage. The server keeps answers a minute and checks again at most every 10 s,
     * so [refresh] (the page's Refresh) is cheap to repeat. One request at a time; the last answer stays on screen.
     */
    fun loadPlanUsage(refresh: Boolean) {
        if (_state.value.planUsageLoading) return
        _state.update { it.copy(planUsageLoading = true) }
        request({ it.planUsage(refresh) }) { result, problem ->
            _state.update {
                if (result != null) it.copy(planUsage = result, planUsageLoading = false, planUsageError = null)
                else it.copy(planUsageLoading = false, planUsageError = problem)
            }
        }
    }

    // routines

    fun openRoutine(id: String) {
        _state.update { it.copy(openRoutineId = id, routineDetail = it.routineDetail?.takeIf { d -> d.id == id }) }
        val client = api ?: return
        scope.launch(Dispatchers.IO) { loadRoutine(client, id) }
    }

    fun closeRoutine() = _state.update { it.copy(openRoutineId = null, routineDetail = null) }

    private fun loadRoutine(client: KrewdApi, id: String) {
        try {
            val routine = client.routine(id)
            _state.update { s ->
                if (s.openRoutineId != id) s
                else s.copy(routineDetail = routine, routines = upsertRoutine(s.routines, routine.copy(runs = null)))
            }
        } catch (e: ApiException) {
            if (e.code == 404) _state.update { it.copy(openRoutineId = null, routineDetail = null, message = "That routine was deleted") }
        } catch (e: Exception) {
            // Offline: the page keeps what it has; the loop reloads it on reconnect.
        }
    }

    // the task board

    /** An answer that arrives after a newer event does not undo it. */
    private fun keepCard(card: BoardCard) = _state.update { s ->
        val had = s.card(card.id)
        if (had != null && had.updatedAt > card.updatedAt) s else s.copy(cards = s.cards.filterNot { it.id == card.id } + card)
    }

    private fun cardGone(id: String) {
        rawCards.remove(id)
        val open = _state.value.let { it.openCardId == id && it.openSessionId == null }
        _state.update { s -> s.copy(cards = s.cards.filterNot { it.id == id }) }
        if (open) closeCard() else _state.update { s -> s.copy(openCardId = s.openCardId.takeUnless { it == id }) }
    }

    fun openCard(id: String) {
        AlertCenter.clearBoard(app, id)
        cardFrom = null
        _state.update { it.copy(openCardId = id, cardOverChat = false) }
    }
    /** From a notification about the board: the board, on that card when this phone knows it. */
    fun openBoard(cardId: String?) {
        closeSession()
        closeRoutine()
        navigate(NavTab.BOARD)
        _state.value.card(cardId)?.let { openCard(it.id) }
    }
    /** A card's page from its chat: Back goes on to where the chat was opened from. */
    fun openCardPage(id: String) {
        if (_state.value.openSessionId != null) closeSession()
        openCard(id)
    }
    fun closeCard() {
        val from = cardFrom
        cardFrom = null
        if (from != null) returnTo(from) else _state.update { it.copy(openCardId = null, cardOverChat = false) }
    }

    /** The chat a card was opened from (the row under a reply, This chat). */
    private var cardFrom: ChatFrom? = null

    /** A card from the open chat: its chat once it has one, else its page. Back returns to where the owner was. */
    fun openMadeCard(card: BoardCard) {
        card.sessionId?.let { return openChatFrom(it) }
        val from = leavingChat()
        AlertCenter.clearBoard(app, card.id)
        cardFrom = from
        _state.update { it.copy(openCardId = card.id, cardOverChat = from != null) }
        closeSession()
    }

    /** The chat that made the card whose page is open. */
    fun openChatOfCard(id: String) = if (cardFrom?.chat == id) closeCard() else openSession(id)

    /** What a tap on a card opens: its chat once it has one, else its page. */
    fun openCardOrChat(card: BoardCard) = if (card.sessionId != null) openSession(card.sessionId) else openCard(card.id)

    /** The memory at the top of the board: asked while it is on screen. */
    fun loadBoardResources() {
        if (_state.value.board == null) return
        request({ it.boardResources() }) { result, _ -> if (result != null) _state.update { it.copy(boardResources = result) } }
    }

    /**
     * Saves the new card's sheet. Its text and files stay in the draft until the server has them, and the same card
     * is not added twice when an answer got lost (the id waits with the draft).
     */
    fun addCard(text: String, project: String?, urgent: Boolean, assign: Boolean, done: (BoardCard?) -> Unit) {
        val files = _state.value.draft(CARD_DRAFT).filter { it.uploadId != null }
        val clientId = prefs.textDraft(CARD_ID_DRAFT).ifBlank { UUID.randomUUID().toString().also { prefs.setTextDraft(CARD_ID_DRAFT, it) } }
        request({ it.addCard(Refs.outgoing(text, files, emptyList()), project, urgent, assign, files.mapNotNull { f -> f.uploadId }, clientId) }) { card, problem ->
            if (card != null) {
                prefs.setTextDraft(CARD_ID_DRAFT, "")
                prefs.setTextDraft(CARD_DRAFT, "")
                clearDraft(CARD_DRAFT)
                keepCard(card)
            } else toast(problem ?: "The card could not be saved")
            done(card)
        }
    }

    /** Puts a card's idea and files into a draft of their own, for the sheet that changes them. */
    fun startCardEdit(card: BoardCard) {
        val key = cardEditDraft(card.id)
        // A file it already has goes back by its path, which is how the server knows it.
        val files = card.files.map { PendingFile(synchronized(this) { nextLocalId++ }, it.name, it.size, uploadId = it.path, mime = it.mime) }
        clearDraft(key)
        prefs.setTextDraft(key, Refs.incoming(card.idea, files.map { it.localId }, emptyList(), emptyList()).first)
        updateDraft(key) { files }
    }

    fun endCardEdit(id: String) {
        prefs.setTextDraft(cardEditDraft(id), "")
        clearDraft(cardEditDraft(id))
    }

    fun saveCardEdit(id: String, text: String, done: (Boolean) -> Unit) {
        val files = _state.value.draft(cardEditDraft(id)).filter { it.uploadId != null }
        val body = JSONObject().put("idea", Refs.outgoing(text, files, emptyList()))
            .put("attachments", org.json.JSONArray(files.mapNotNull { it.uploadId }))
        editCard(id, body) { ok ->
            if (ok) endCardEdit(id)
            done(ok)
        }
    }

    fun editCard(id: String, changes: JSONObject, done: (Boolean) -> Unit = {}) = onCard(done) { it.editCard(id, changes) }

    /** One change to a card: the answer is kept, a problem is said. */
    private fun onCard(done: (Boolean) -> Unit = {}, block: (KrewdApi) -> BoardCard) = request(block) { card, problem ->
        if (card != null) keepCard(card) else toast(problem ?: "That did not work")
        done(card != null)
    }

    /** Moves a card at once on screen; when the server refuses, it goes back. In progress is [startCard]. */
    fun moveCard(id: String, stage: Stage, placed: Boolean = false, before: String? = null, done: (Boolean) -> Unit = {}) {
        val was = _state.value.card(id) ?: return
        if (was.stage != Stage.Progress) {
            val there = _state.value.cards.filter { it.stage == stage && it.id != id }.sortedBy { it.position }
            val at = there.indexOfFirst { it.id == before }
            val position = when {
                placed && at == 0 -> there[0].position - 1
                placed && at > 0 -> (there[at - 1].position + there[at].position) / 2
                placed || stage == Stage.Assigned -> (there.lastOrNull()?.position ?: 0.0) + 1
                else -> (there.firstOrNull()?.position ?: 0.0) - 1
            }
            keepCard(was.copy(stage = stage, position = position, byOwner = placed && stage == Stage.Assigned))
        }
        onCard({ ok -> if (!ok) keepCard(was); done(ok) }) { it.moveCard(id, stage, placed, before) }
    }

    /** One by one, so they keep their order. */
    fun assignCards(ids: List<String>) {
        val id = ids.firstOrNull() ?: return
        moveCard(id, Stage.Assigned) { ok -> if (ok) assignCards(ids.drop(1)) }
    }

    /** Starts a card, or says why it should wait ([StartAnswer.check]); null when it could not be asked. */
    fun startCard(id: String, how: String?, done: (StartAnswer?) -> Unit) = request({ it.startCard(id, how) }) { answer, problem ->
        if (answer != null) keepCard(answer.card) else toast(problem ?: "The card could not start")
        done(answer)
    }

    fun pauseCard(id: String) = onCard { it.pauseCard(id) }
    fun approveCard(id: String, done: (Boolean) -> Unit = {}) = onCard(done) { it.approveCard(id) }
    fun replyCard(id: String, text: String, done: (Boolean) -> Unit) = onCard(done) { it.replyCard(id, text) }

    fun deleteCard(id: String) = act { client ->
        client.deleteCard(id)
        cardGone(id)
    }

    fun cardStops(id: String, ask: Boolean, done: (StopList?, String?) -> Unit) = request({ it.cardStops(id, ask) }, done)

    fun stopFor(id: String, sessionId: String, done: (StartAnswer?) -> Unit) = request({ it.stopFor(id, sessionId) }) { answer, problem ->
        if (answer != null) keepCard(answer.card) else toast(problem ?: "It could not be stopped")
        done(answer)
    }

    fun sweepBoard() = act { it.sweepBoard() }
    fun compactManager() = act { it.compactManager(); _state.update { s -> s.copy(message = "The manager is compacting") } }
    fun freshManager() = act { it.freshManager(); _state.update { s -> s.copy(message = "The manager starts fresh from the board") } }

    fun boardSettings(changes: JSONObject): Job? = track { client ->
        val board = client.boardSettings(changes)
        _state.update { it.copy(board = board) }
    }

    fun switchBoard(engine: String, running: String, done: () -> Unit) = request({ it.switchBoard(engine, running) }) { board, problem ->
        if (board != null) _state.update { it.copy(board = board) } else toast(problem ?: "The board could not switch")
        done()
    }

    // reminders

    private fun keepReminder(reminder: Reminder) =
        _state.update { s -> s.copy(reminders = Reminder.sorted(s.reminders.filterNot { it.id == reminder.id } + reminder)) }

    /** Krewd's default instructions for a reminder's agent (null when Krewd cannot be reached). */
    fun reminderTemplate(): String? = runCatching { api?.reminderTemplate() }.getOrNull()

    /** Sets (no [id]) or changes a reminder. [done] runs on the main thread once it is saved. */
    fun saveReminder(id: String?, fields: JSONObject, failed: () -> Unit = {}, done: () -> Unit = {}) = act { client ->
        val reminder = try {
            if (id == null) client.createReminder(fields) else client.updateReminder(id, fields)
        } catch (e: Exception) {
            launchMain(failed)
            throw e
        }
        keepReminder(reminder)
        _state.update { it.copy(message = if (id == null) "Reminder set for ${whenText(reminder.dueAt)}" else "Reminder saved") }
        launchMain(done)
    }

    fun deleteReminder(id: String) = act { client ->
        client.deleteReminder(id)
        _state.update { s -> s.copy(reminders = s.reminders.filterNot { it.id == id }) }
    }

    /** Clear done: forgets the fired reminders whose agent is not working (the server's `/api/reminders/clear`). */
    fun clearDoneReminders() = act { client ->
        client.clearReminders()
        _state.update { s -> s.copy(reminders = s.reminders.filter { it.pending || it.agentBusy }) }
    }

    // waits: the list itself comes as an event

    fun cancelWait(wait: Wait) = act { client ->
        client.cancelWait(wait.id)
        if (!wait.failed) _state.update { it.copy(message = "Krewd no longer waits for it. The job itself goes on.") }
    }

    fun resetWait(wait: Wait) = act { client ->
        client.rawCall("POST", "/api/waits/${wait.id}/reset", JSONObject(), readTimeoutMs = 105_000)
    }

    fun openBlocker(card: BoardCard) {
        val id = card.sessionId ?: return openCard(card.id)
        openSession(id)
        val key = card.blockId?.let { ref ->
            when (card.blockKind) {
                "secret" -> null
                "approval" -> "approval-$ref"
                else -> "ask-$ref"
            }
        }
        _state.update { it.copy(chatFocus = key) }
    }

    fun wakeWait(wait: Wait) = act { client -> client.wakeWait(wait.id) }

    fun runReminderAgent(id: String) = act { client ->
        keepReminder(client.runReminder(id))
        _state.update { it.copy(message = "Started: the agent works in a new chat") }
    }

    /** Creates (no [id]) or changes a routine. [done] runs on the main thread with the saved routine. */
    fun saveRoutine(id: String?, fields: JSONObject, failed: () -> Unit = {}, done: (Routine) -> Unit = {}) = act { client ->
        val routine = try {
            if (id == null) client.createRoutine(fields) else client.updateRoutine(id, fields)
        } catch (e: Exception) {
            launchMain(failed)
            throw e
        }
        _state.update { s -> s.copy(routines = upsertRoutine(s.routines, routine)) }
        if (_state.value.openRoutineId == routine.id) loadRoutine(client, routine.id)
        launchMain { done(routine) }
    }

    fun setRoutineEnabled(id: String, on: Boolean) = saveRoutine(id, JSONObject().put("enabled", on))

    /** The owner's own alarm rule for a routine (only the phone may set it; agents cannot). */
    fun setRoutineAlarm(id: String, on: Boolean) = saveRoutine(id, JSONObject().put("alarm_on_fail", on))

    fun runRoutine(id: String, trigger: String? = null) = act { client ->
        client.runRoutine(id, trigger)
        loadRoutine(client, id)
        _state.update { it.copy(message = "Started: it runs in a new chat") }
    }

    fun saveRoutineNotes(id: String, notes: String) = act { client ->
        val routine = client.setRoutineNotes(id, notes)
        _state.update { s -> s.copy(routines = upsertRoutine(s.routines, routine)) }
        loadRoutine(client, id)
    }

    /** Skips coming runs of one trigger (or all): the next [runs] (0 undoes it), or with [today] the rest of today. */
    fun skipRoutineRuns(id: String, trigger: String?, runs: Int?, today: Boolean = false) = act { client ->
        val routine = client.skipRuns(id, trigger, runs, today)
        _state.update { s -> s.copy(routines = upsertRoutine(s.routines, routine)) }
        loadRoutine(client, id)
        val what = when {
            runs == 0 -> "Skip undone"
            today -> "Skipping the rest of today"
            else -> "Skipping the next ${if (runs == 1) "run" else "$runs runs"}"
        }
        _state.update { it.copy(message = what + (routine.nextLiveAt?.let { at -> " · next run ${whenText(at)}" } ?: "")) }
    }

    /** Drops a follow-up a run asked for ("try again at 19:05"); the trigger's next scheduled time stays. */
    fun cancelFollowUp(routineId: String, triggerId: String) = act { client ->
        client.cancelFollowUp(routineId, triggerId)
        loadRoutine(client, routineId)
    }

    fun deleteRoutine(id: String) = act { client ->
        client.deleteRoutine(id)
        _state.update { s ->
            s.copy(
                routines = s.routines.filterNot { it.id == id },
                openRoutineId = s.openRoutineId.takeUnless { it == id },
                routineDetail = s.routineDetail?.takeUnless { it.id == id },
            )
        }
    }

    /** Checks a schedule on the server (blocking; call off the main thread). Null when offline. */
    fun previewSchedule(schedule: String, timezone: String?): SchedulePreview? = api?.previewSchedule(schedule, timezone)

    /** Opens a routine's chat; with a run, scrolls to the message that started that run. */
    fun openRoutineChat(routine: Routine, run: RoutineRun? = null) {
        val sid = run?.sessionId ?: routine.sessionId ?: run { toast("This routine has no chat yet: it gets one on its next run"); return }
        openSession(sid)
        run?.seq?.let { seq -> _state.update { it.copy(chatFocus = "user-$seq") } }
    }

    fun focusDone() = _state.update { it.copy(chatFocus = null) }

    // chats: pin and compact

    fun setPinned(id: String, on: Boolean) = act { client ->
        val session = client.updateSession(id, JSONObject().put("pinned", on))
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    fun rename(id: String, title: String) = act { client ->
        val session = client.updateSession(id, JSONObject().put("title", title.trim()))
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    // projects: docs/api.md, Projects

    /** Opens a row of Home ([PINNED_ROW] or a project's id), or closes it (null); true: with all its chats. */
    fun setFold(key: String, all: Boolean?) = _state.update { it.copy(folds = if (all == null) it.folds - key else it.folds + (key to all)) }

    private var flashJob: Job? = null

    /** Points out a row of Home for a moment: a project's id, or a chat's. */
    fun flashRow(id: String) {
        flashJob?.cancel()
        _state.update { it.copy(flashRow = id) }
        flashJob = scope.launch { delay(1_200); _state.update { it.copy(flashRow = null) } }
    }

    private var projectUndoJob: Job? = null

    private fun offerProjectUndo(text: String, undo: (KrewdApi) -> Unit) {
        val offer = ProjectUndo(text, undo)
        _state.update { it.copy(projectUndo = offer, needUndo = null) }
        projectUndoJob?.cancel()
        projectUndoJob = scope.launch { delay(6_000); _state.update { if (it.projectUndo === offer) it.copy(projectUndo = null) else it } }
    }

    fun undoProject() {
        val offer = _state.value.projectUndo ?: return
        _state.update { it.copy(projectUndo = null) }
        act { offer.undo(it) }
    }

    private fun changeProject(client: KrewdApi, chat: String, change: JSONObject): SessionInfo {
        val session = client.updateSession(chat, change)
        _state.update { s ->
            if (session.archived) s.copy(archived = s.archived?.map { if (it.id == session.id) session else it })
            else s.copy(sessions = upsert(s.sessions, session))
        }
        return session
    }

    /** Puts a chat in [project], or takes it out (null). */
    fun moveToProject(chat: String, project: Project?) = moveToProject(chat, project?.name, JSONObject().put("project_id", project?.id ?: JSONObject.NULL))

    /** Puts a chat in the project of that name: a new one, unless there is one. */
    fun moveToNewProject(chat: String, name: String) = moveToProject(chat, name, JSONObject().put("project", name))

    private fun moveToProject(chat: String, name: String?, change: JSONObject) = act { client ->
        val known = _state.value.projects.orEmpty()
        val before = (_state.value.session(chat) ?: _state.value.archived?.firstOrNull { it.id == chat })?.let { projectOf(it, known) }
        val now = changeProject(client, chat, change).projectId
        val made = now != null && known.none { it.id == now }
        // The list comes with an event of its own, maybe after this answer.
        if (made) _state.update { s -> if (s.projects.orEmpty().any { it.id == now }) s else s.copy(projects = listOf(Project(now, name.orEmpty())) + s.projects.orEmpty()) }
        val shown = _state.value.projects?.firstOrNull { it.id == now }?.name ?: name
        now?.let(::flashRow)
        offerProjectUndo(if (now != null) "Moved to $shown" else if (before != null) "Taken out of ${before.name}" else "Taken out") {
            changeProject(it, chat, JSONObject().put("project_id", before?.id ?: JSONObject.NULL))
            if (made) it.deleteProject(now, unused = true)
        }
    }

    fun renameProject(project: Project, name: String) = act { client ->
        fun rename(api: KrewdApi, to: String): Project {
            val saved = api.renameProject(project.id, to)
            _state.update { s -> s.copy(projects = s.projects?.map { if (it.id == saved.id) saved else it }) }
            return saved
        }
        val saved = rename(client, name)
        flashRow(saved.id)
        offerProjectUndo("Renamed to ${saved.name}") { rename(it, project.name) }
    }

    /** Its chats stay and go back to the normal list; Undo puts them in it again. */
    fun deleteProject(project: Project) = act { client ->
        client.deleteProject(project.id)
        _state.update { s -> s.copy(projects = s.projects?.filterNot { it.id == project.id }) }
        offerProjectUndo("${project.name} deleted, its chats are back in the list") { it.restoreProject(project.id) }
    }

    fun switchEngine(id: String, engine: String) = act { client ->
        client.switchEngine(id, engine)
        val name = _state.value.engine(engine)?.name ?: engine
        _state.update { it.copy(message = "Moving to $name after the current turn") }
    }

    /** Takes back a queued message before it runs; its place shows Undo for a few seconds ([QueueUndo]). */
    fun removeQueued(sessionId: String, item: UserItem, at: Int) = act { client ->
        val id = item.messageId ?: return@act
        client.withdraw(sessionId, id)
        val undo = QueueUndo(sessionId, id, at)
        _state.update { it.copy(queueUndo = undo) }
        scope.launch {
            delay(QUEUE_UNDO_MS)
            _state.update { if (it.queueUndo == undo) it.copy(queueUndo = null) else it }
        }
    }

    fun undoRemoveQueued() {
        val undo = _state.value.queueUndo ?: return
        act { client ->
            client.restore(undo.sessionId, undo.messageId)
            _state.update { if (it.queueUndo == undo) it.copy(queueUndo = null) else it }
        }
    }

    // editing a queued message in its place: Krewd keeps it from the agent until it is saved or cancelled. The edit is a
    // draft of its own (editKey), so the chat's unsent text stays, and an app closed meanwhile loses nothing.

    fun startEdit(sessionId: String, item: UserItem) = act { client ->
        val id = item.messageId ?: return@act
        if (_state.value.edits[sessionId] != null) return@act
        client.hold(sessionId, id)
        launchMain {
            openEdit(sessionId, id, item.text, item.tabs, item.chats, item.notes) { newId ->
                // A file it already has goes back by its path, which is how the server knows it.
                item.attachments.map { PendingFile(newId(), it.name, it.size, uploadId = it.path, mime = it.mime) }
            }
        }
    }

    private fun openEdit(
        sessionId: String, messageId: String, text: String, tabs: List<BrowserTab>, chats: List<ChatRef>, notes: List<ReplyNote>,
        files: (newId: () -> Long) -> List<PendingFile>,
    ) {
        if (_state.value.edits[sessionId] != null) return
        val key = editKey(sessionId)
        val list = files { synchronized(this) { nextLocalId++ } }
        val (draft, inNotes) = Refs.incoming(text, list.map { it.localId }, chats, notes.map { it.note })
        prefs.setTextDraft(key, draft)
        updateDraft(key) { list }
        setDraftChats(key, chats)
        setDraftNotes(key, notes.mapIndexed { i, n -> n.copy(note = inNotes[i]) })
        setEdit(sessionId, MessageEdit(messageId, tabs)) // last: the composer opens on what is above
    }

    private fun setEdit(sessionId: String, edit: MessageEdit?) {
        prefs.setEdit(sessionId, edit)
        _state.update { it.copy(edits = if (edit == null) it.edits - sessionId else it.edits + (sessionId to edit)) }
    }

    fun removeEditTab(sessionId: String, tabId: String) {
        val edit = _state.value.edits[sessionId] ?: return
        setEdit(sessionId, edit.copy(tabs = edit.tabs.filterNot { it.id == tabId }))
    }

    /** The edit is over on this phone (saved, cancelled, or the message or its chat is gone). */
    private fun endEdit(sessionId: String, deleteCopies: Boolean = true) {
        if (_state.value.edits[sessionId] == null) return
        val key = editKey(sessionId)
        setEdit(sessionId, null)
        clearDraft(key, deleteCopies)
        prefs.setTextDraft(key, "")
        setDraftChats(key, emptyList())
        setDraftNotes(key, emptyList())
    }

    /** Leaves the message as it was, waiting again. [steer]: its turn has gone, so it goes now. */
    fun cancelEdit(sessionId: String, steer: Boolean) = act { client ->
        val edit = _state.value.edits[sessionId] ?: return@act
        client.release(sessionId, edit.messageId, if (steer) "steer" else null)
        launchMain { endEdit(sessionId) }
    }

    /** Saves the edit through the outbox: files still uploading and a lost connection are waited for. */
    fun saveEdit(sessionId: String, text: String, steer: Boolean) {
        val edit = _state.value.edits[sessionId] ?: return
        val key = editKey(sessionId)
        val files = _state.value.draft(key)
        val chats = _state.value.chatsOf(key)
        val message = OutgoingMessage(
            clientId = UUID.randomUUID().toString(), sessionId = sessionId, text = Refs.outgoing(text, files, chats), files = files,
            tabs = edit.tabs, delivery = if (steer) "steer" else null, chats = chats,
            notes = _state.value.notesOf(key).map { it.copy(note = Refs.outgoing(it.note, files, chats)) }, edits = edit.messageId,
        )
        updateOutbox { it + message }
        endEdit(sessionId, deleteCopies = false)
        wakeOutbox()
    }

    /**
     * The message being edited in the open chat no longer waits (sent or removed from another device): what was typed
     * goes into the chat's own draft instead, so it is not lost. Called with the chat's [items] as the server has them.
     */
    private fun checkEdit(sessionId: String, items: List<ChatItem>) {
        val edit = _state.value.edits[sessionId] ?: return
        if (items.any { it is UserItem && it.messageId == edit.messageId && it.undelivered }) return
        launchMain {
            if (_state.value.edits[sessionId] != edit) return@launchMain
            val key = editKey(sessionId)
            val files = _state.value.draft(key)
            val chats = _state.value.chatsOf(key)
            fun plain(t: String) = Refs.plain(Refs.outgoing(t, files, chats), files.map { it.name }, chats)
            val text = plain(prefs.textDraft(key))
            val notes = _state.value.notesOf(key).map { it.copy(note = plain(it.note)) }
            endEdit(sessionId)
            returnNotes(sessionId, notes)
            if (text.isNotBlank()) changeDraft(sessionId) { old -> if (old.isBlank()) text else text + "\n\n" + old }
            toast("That message no longer waits. Your changed text is in the message box.")
        }
    }

    fun compact(id: String) = act { client ->
        client.compact(id)
        _state.update { it.copy(message = "Compacting after the current turn") }
    }

    /**
     * The chats left by opening another chat from inside one (a chat pill, a link, the parent): Back walks them
     * before going Home. Opening a chat any other way (Home, a notification) starts a fresh trail.
     */
    private val chatTrail = ArrayList<String>()

    fun openSession(id: String) {
        chatTrail.clear()
        showSession(id)
    }

    /** Opens [id] from inside the open chat, so Back returns to it; going back to a chat already on the trail drops the rest. */
    fun openChatFrom(id: String) {
        val from = _state.value.openSessionId
        if (from != null && from != id) {
            val at = chatTrail.indexOf(id)
            if (at >= 0) chatTrail.subList(at, chatTrail.size).clear() else chatTrail.add(from)
        }
        showSession(id)
    }

    /** Back from a chat: the chat it was opened from (skipping deleted ones), else Home. */
    fun backFromChat() {
        val s = _state.value
        while (chatTrail.isNotEmpty()) {
            val id = chatTrail.removeAt(chatTrail.lastIndex)
            if (id != s.openSessionId && knows(id)) {
                showSession(id)
                return
            }
        }
        closeSession()
    }

    private fun showSession(id: String, place: ChatPlace? = null) {
        chatPlace = place?.let { id to it }
        synchronized(pendingLive) {
            timeline = null
            chatFresh = false
            pendingLive.clear()
            chatEvents.clear()
        }
        _state.update { it.copy(openSessionId = id, lastSessionId = id, timeline = emptyList(), timelineLoading = true) }
        AlertCenter.clearChat(app, id)
        val client = api
        // Offline: the copy kept on the phone shows; the connection loads the rest once it is back.
        scope.launch(Dispatchers.IO) { if (client != null) loadTimeline(client, id) else showKeptChat(id) }
    }

    fun closeSession() {
        chatTrail.clear()
        synchronized(pendingLive) { timeline = null }
        _state.update { it.copy(openSessionId = null, timeline = emptyList()) }
    }

    /** From a notification's Stop button: open the task and ask before stopping it. */
    fun askStop(id: String) {
        openSession(id)
        _state.update { it.copy(confirmStop = id) }
    }

    fun answerStop(stop: Boolean) {
        val id = _state.value.confirmStop ?: return
        _state.update { it.copy(confirmStop = null) }
        if (stop) act { it.cancel(id) }
    }

    /** The open chat's events as received (kept copy plus new ones), for the copy kept on the phone. */
    private val chatEvents = ArrayList<Event>()
    /** The open chat has been loaded from the server, not only from the copy kept here. */
    @Volatile private var chatFresh = false
    private var chatSave: Job? = null

    /** Keeps the open chat's events on the phone a couple of seconds after they last changed. */
    private fun saveChatSoon(id: String) {
        chatSave?.cancel()
        chatSave = scope.launch(Dispatchers.IO) {
            delay(2_000)
            val events = synchronized(pendingLive) { if (_state.value.openSessionId == id) chatEvents.toList() else null } ?: return@launch
            cache.saveChat(id, events)
        }
    }

    /** Shows the copy of a chat kept on the phone at once (before or without the server). Returns the copy's last seq. */
    private fun showKeptChat(id: String): Long {
        val kept = cache.readChat(id) ?: return 0L
        val fresh = Timeline()
        kept.forEach { fresh.apply(it) }
        synchronized(pendingLive) {
            if (_state.value.openSessionId != id || timeline != null) return timeline?.lastSeq ?: 0L
            timeline = fresh
            chatEvents.clear()
            chatEvents.addAll(kept)
        }
        _state.update { it.copy(timeline = fresh.snapshot(), timelineLoading = false) }
        return fresh.lastSeq
    }

    /**
     * The open chat's timeline: the copy kept on the phone first (shown at once), then only the events after it from
     * the server (the whole chat when there is no copy, or one from before 0.70, which has no times). Without the
     * server, the copy stays on screen.
     */
    private fun loadTimeline(client: KrewdApi, id: String) {
        val keptSeq = showKeptChat(id)
        try {
            val fresh = Timeline()
            val all = ArrayList<Event>()
            synchronized(pendingLive) { if (_state.value.openSessionId == id && timeline != null) all.addAll(chatEvents) }
            val dated = all.firstOrNull()?.at != null
            if (!dated) all.clear()
            all.forEach { fresh.apply(it) }
            client.sessionEvents(id, if (dated) keptSeq else 0L).forEach { if (fresh.apply(it)) all.add(it) }
            if (_state.value.openSessionId != id) return
            synchronized(pendingLive) {
                pendingLive.forEach { if (fresh.apply(it)) all.add(it) }
                pendingLive.clear()
                // Live events that reached the shown copy meanwhile.
                chatEvents.filter { it.seq > fresh.lastSeq }.forEach { if (fresh.apply(it)) all.add(it) }
                timeline = fresh
                chatEvents.clear()
                chatEvents.addAll(all)
                chatFresh = true
            }
            _state.update { it.copy(timeline = fresh.snapshot(), timelineLoading = false) }
            checkEdit(id, fresh.snapshot())
            saveChatSoon(id)
            dropStored()
            markSeen()
        } catch (e: Exception) {
            if (keptSeq > 0) {
                connLog.add("chat-from-copy", "error" to e.toString())
                return
            }
            _state.update { it.copy(timelineLoading = false, message = "Could not load the task: ${e.message}") }
        }
    }

    // actions

    /**
     * Starts a task from the new-task sheet ([draft] holds its files and @ chats). With [parentId] it is a side
     * session of that chat, a sub-agent when [returns]; then the parent stays open (its strip shows the new chat).
     */
    fun newTask(
        text: String, autoApprove: Boolean, engine: String?, config: Map<String, String>,
        draft: String = NEW_DRAFT, parentId: String? = null, returns: Boolean = false,
    ) = act { client ->
        val ready = _state.value.draft(draft).filter { it.uploadId != null }
        val files = ready.mapNotNull { it.uploadId }
        val chats = _state.value.chatsOf(draft)
        val engineId = engine ?: _state.value.engines.firstOrNull { it.isDefault }?.id
        // Files and chats placed in the text go by their place in the lists sent with it (Refs).
        val session = client.createSession(Refs.outgoing(text, ready, chats), autoApprove, engine, config, files, chats = chats,
            parentId = parentId, returns = returns)
        engineId?.let { id -> prefs.updateEngine(id) { it.copy(autoApprove = autoApprove, config = it.config + config) } }
        clearDraft(draft)
        launchMain { setDraftChats(draft, emptyList()) }
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
        if (parentId == null) launchMain { openSession(session.id) }
        else _state.update { it.copy(message = "Started ${if (returns) "sub-agent" else "side session"} “${session.title}”") }
    }

    // chats attached with @, side sessions, sub-agents and proposals

    fun addDraftChat(key: String, chat: ChatRef) {
        val now = _state.value.chatsOf(key)
        if (now.any { it.id == chat.id }) return
        if (now.size >= MAX_DRAFT_CHATS) {
            toast("Up to $MAX_DRAFT_CHATS chats per message")
            return
        }
        setDraftChats(key, now + chat)
    }

    fun removeDraftChat(key: String, id: String) = setDraftChats(key, _state.value.chatsOf(key).filterNot { it.id == id })

    fun setDraftChats(key: String, chats: List<ChatRef>) {
        prefs.setChatDraft(key, chats)
        _state.update { s -> s.copy(draftChats = if (chats.isEmpty()) s.draftChats - key else s.draftChats + (key to chats)) }
    }

    // margin notes: replies to parts of an agent's message, sent together with the next message

    /** Adds a note on [quote] (where it is: [ref]); the same part twice is one note. Returns its number, from 1. */
    fun addNote(sessionId: String, quote: String, ref: String?): Int? {
        val now = _state.value.notesOf(sessionId)
        val text = quote.trim().take(MAX_NOTE_QUOTE)
        if (text.isEmpty()) return null
        now.indexOfFirst { it.quote == text && it.ref == ref }.takeIf { it >= 0 }?.let { return it + 1 }
        if (now.size >= MAX_DRAFT_NOTES) {
            toast("Up to $MAX_DRAFT_NOTES notes per message")
            return null
        }
        setDraftNotes(sessionId, now + ReplyNote(text, "", ref))
        return now.size + 1
    }

    /** Puts a taken-back message's notes in front of the ones waiting; two on the same part become one, both texts kept. */
    private fun returnNotes(sessionId: String, back: List<ReplyNote>) {
        if (back.isEmpty()) return
        val now = _state.value.notesOf(sessionId)
        val merged = back.map { b ->
            val here = now.firstOrNull { it.key == b.key } ?: return@map b
            val text = listOf(b.note, here.note).filter { it.isNotBlank() }.joinToString("\n")
            here.copy(note = text, rev = here.rev + 1, caret = text.length)
        } + now.filter { n -> back.none { it.key == n.key } }
        if (merged.size > MAX_DRAFT_NOTES) toast("Up to $MAX_DRAFT_NOTES notes per message: remove ${merged.size - MAX_DRAFT_NOTES} before sending")
        setDraftNotes(sessionId, merged)
    }

    fun setNoteText(sessionId: String, index: Int, note: String) =
        editNotes(sessionId) { list -> list.mapIndexed { i, n -> if (i == index) n.copy(note = note) else n } }

    fun removeNote(sessionId: String, index: Int) = editNotes(sessionId) { list -> list.filterIndexed { i, _ -> i != index } }

    fun clearNotes(sessionId: String) = editNotes(sessionId) { emptyList() }

    /** The owner's change to the notes: a file taken out with it leaves the message too (as in the composer's text). */
    private fun editNotes(sessionId: String, change: (List<ReplyNote>) -> List<ReplyNote>) {
        val before = _state.value.notesOf(sessionId)
        val after = change(before)
        setDraftNotes(sessionId, after)
        (before.flatMap { Refs.fileIds(it.note) } - after.flatMap { Refs.fileIds(it.note) }.toSet()).forEach { removeAttachment(sessionId, it) }
    }

    fun setDraftNotes(key: String, notes: List<ReplyNote>) {
        prefs.setNoteDraft(key, notes)
        _state.update { s -> s.copy(draftNotes = if (notes.isEmpty()) s.draftNotes - key else s.draftNotes + (key to notes)) }
    }

    /** Turns Share location without asking on or off; the connection service then may (or no longer) read it in Recents. */
    fun setAutoShareLocation(on: Boolean) {
        prefs.setAutoShareLocation(on)
        _state.update { it.copy(autoShareLocation = on) }
        if (inForeground && _state.value.settings.configured) LiveService.start(app)
        if (on) autoShareLocations()
    }

    /** Whether the connection service should also hold location access (so requests are answered from Recents too). */
    fun locationInBackground(): Boolean = prefs.autoShareLocation() && hasLocationPermission()

    private fun hasLocationPermission(): Boolean =
        app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            app.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Location requests already being answered by the phone itself (ids), so each is shared once. */
    private val autoSharing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * With Share location without asking on: answers every pending location request with this phone's position,
     * no tap. In Recents this needs the connection service (it holds location access then); when the phone cannot
     * read it there, the request stays and is tried again when Krewd comes back to the screen. A failure on screen
     * leaves the card for a tap on Share.
     */
    fun autoShareLocations() {
        if (!prefs.autoShareLocation() || !hasLocationPermission()) return
        _state.value.asks.filter { it.pending && it.wantsLocation && autoSharing.add(it.id) }.forEach { ask ->
            val onScreen = inForeground
            scope.launch(Dispatchers.Main) {
                readPhoneLocation(app) { location, problem ->
                    if (location == null) {
                        if (onScreen) toast("Could not share your location by itself: ${problem ?: "no fix"}. Tap Share on the card.")
                        else autoSharing.remove(ask.id)
                        return@readPhoneLocation
                    }
                    describePlace(app, location.latitude, location.longitude) { address ->
                        val shared = SharedLocation(
                            latitude = location.latitude, longitude = location.longitude,
                            accuracy = location.accuracy.toDouble().takeIf { location.hasAccuracy() },
                            time = location.time / 1000.0, address = address, auto = true,
                        )
                        shareLocation(ask, shared) { failed ->
                            if (failed != null) toast("Could not share your location by itself: $failed")
                            else if (inForeground) toast("Shared your location (Settings: without asking)")
                        }
                    }
                }
            }
        }
    }

    fun setSwipeToNote(on: Boolean) {
        prefs.setSwipeToNote(on)
        _state.update { it.copy(swipeToNote = on) }
    }

    /** Moves the glass slider; [save] when the finger lifts, so dragging does not send every step to the server. */
    fun setGlassClarity(value: Float, save: Boolean) {
        _state.update { it.copy(glassClarity = value) }
        if (save) prefs.setGlassClarity(value)
    }

    fun setGlassEnabled(on: Boolean) {
        prefs.setGlassEnabled(on)
        _state.update { it.copy(glassEnabled = on) }
    }

    fun setCodeWrap(on: Boolean) {
        if (_state.value.codeWrap == on) return
        prefs.setCodeWrap(on)
        _state.update { it.copy(codeWrap = on) }
    }

    fun setFilesAsList(on: Boolean) {
        if (_state.value.filesAsList == on) return
        prefs.setFilesAsList(on)
        _state.update { it.copy(filesAsList = on) }
    }

    // A chat's files (ui/ChatFilesScreen.kt): the lists of the last chats looked at, so the page opens with them.

    private val _chatFiles = MutableStateFlow<Map<String, ChatFileList>>(emptyMap())
    val chatFiles: StateFlow<Map<String, ChatFileList>> = _chatFiles.asStateFlow()

    /** Asks for the files of chat [id]; [done] gets what went wrong, or null. */
    fun loadChatFiles(id: String, done: (String?) -> Unit) = request({ client ->
        try {
            client.chatFiles(id)
        } catch (e: ApiException) {
            // The route itself is missing: the chat is one the server just listed.
            if (e.code == 404 && _state.value.session(id) != null) error("Krewd on your computer is older than this app: update it there first") else throw e
        }
    }) { list, problem ->
        if (list != null) _chatFiles.update { kept -> (kept - id + (id to list)).entries.toList().takeLast(CHAT_FILES_KEPT).associate { it.toPair() } }
        done(problem)
    }

    /** Archived chats for @, once per connection; older servers or errors leave it empty. */
    fun loadArchived() {
        if (_state.value.archived != null) return
        _state.update { it.copy(archived = emptyList()) }
        val client = api ?: return
        scope.launch(Dispatchers.IO) {
            val list = runCatching { client.archivedSessions() }.getOrDefault(emptyList())
            _state.update { it.copy(archived = list) }
        }
    }

    /** Archived chats again from the server (Settings > Chats & storage). */
    fun refreshArchived() {
        val client = api ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { client.archivedSessions() }.onSuccess { list -> _state.update { it.copy(archived = list) } }
        }
    }

    /** Brings an archived chat back into the lists. */
    fun unarchive(id: String, done: (String?) -> Unit) {
        request({ it.updateSession(id, JSONObject().put("archived", false)) }) { session, problem ->
            if (session != null) _state.update { s -> s.copy(sessions = upsert(s.sessions, session), archived = s.archived?.filterNot { it.id == id }) }
            done(problem)
        }
    }

    /** Deletes these archived chats for good (those still archived and not working); [done] gets the ids deleted. */
    fun deleteArchived(ids: List<String>, done: (List<String>?, String?) -> Unit) {
        request({ it.deleteArchived(ids) }) { deleted, problem ->
            if (deleted != null) chatsDeleted(deleted)
            done(deleted, problem)
        }
    }

    /** Sends an agent's proposal as the owner edited it; [done] gets the chat it started or messaged, or an error. */
    fun sendProposal(
        proposal: Proposal, text: String, title: String?, engine: String?, config: Map<String, String>, returns: Boolean,
        draft: String, done: (String?, String?) -> Unit,
    ) {
        val chats = _state.value.chatsOf(draft)
        request({ client ->
            val body = JSONObject().put("text", Refs.outgoing(text, emptyList(), chats)).put("returns", returns)
            if (!title.isNullOrBlank()) body.put("title", title)
            if (!proposal.isPrompt) {
                engine?.let { body.put("engine", it) }
                if (config.isNotEmpty()) body.put("config", JSONObject(config))
            }
            if (chats.isNotEmpty()) body.put("chats", org.json.JSONArray(chats.map { JSONObject().put("id", it.id) }))
            client.sendProposal(proposal.id, body)
        }) { sent, error ->
            if (sent != null) {
                setDraftChats(draft, emptyList())
                _state.update { s -> s.copy(proposals = s.proposals.filterNot { it.id == proposal.id }) }
                val what = when {
                    proposal.isPrompt -> "Sent to ${proposal.targetTitle ?: "the chat"}"
                    returns -> "Started the sub-agent"
                    else -> "Started the side session"
                }
                _state.update { it.copy(message = what) }
            }
            done(sent?.resultId, error)
        }
    }

    fun dismissProposal(proposal: Proposal) = act { client ->
        client.dismissProposal(proposal.id)
        _state.update { s -> s.copy(proposals = s.proposals.filterNot { it.id == proposal.id }) }
    }

    /** A side session: send its finished replies back to the parent (a sub-agent) or not. */
    fun setReturns(id: String, on: Boolean) = act { client ->
        val session = client.updateSession(id, JSONObject().put("returns", on))
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    /** What a new task on [engineId] starts with: the owner's last picks for that agent. */
    fun engineDefaults(engineId: String?): EngineDefaults = engineId?.let(prefs::engine) ?: EngineDefaults()

    // The new-task card saves each pick at once, so leaving the screen or switching agents loses nothing.

    fun lastEngine(): String? = prefs.lastEngine()

    fun setNewTaskEngine(id: String) = prefs.setLastEngine(id)

    fun rememberPick(engineId: String, configId: String, value: String) =
        prefs.updateEngine(engineId) { it.copy(config = it.config + (configId to value)) }

    fun rememberAutoApprove(engineId: String, on: Boolean) = prefs.updateEngine(engineId) { it.copy(autoApprove = on) }

    fun setNewTaskText(text: String) {
        prefs.setTextDraft(NEW_DRAFT, text)
        _state.update { it.copy(newTaskText = text) }
    }

    /** What was typed in a chat's composer and not sent yet, kept on the phone across leaving the chat and restarts. */
    fun messageDraft(sessionId: String): String = prefs.textDraft(sessionId)

    fun setMessageDraft(sessionId: String, text: String) = prefs.setTextDraft(sessionId, text)

    /** The composer on screen and where heard words go into it, so they land where the owner is typing. */
    private class ComposerSink(val sessionId: String, val draft: String, val change: ((String) -> String) -> Unit)
    private var composerSink: ComposerSink? = null

    /** [draft]: what the composer shows, the chat's own text (its id) or a waiting message being edited ([editKey]). */
    fun attachComposer(sessionId: String, draft: String, sink: (change: (String) -> String) -> Unit) {
        composerSink = ComposerSink(sessionId, draft, sink)
    }

    fun detachComposer(draft: String) {
        if (composerSink?.draft == draft) composerSink = null
    }

    /** Changes the chat's own unsent text (main thread), also while its composer shows it or edits a waiting message. */
    private fun changeDraft(sessionId: String, change: (String) -> String) {
        composerSink?.takeIf { it.draft == sessionId }?.let { return it.change(change) }
        prefs.setTextDraft(sessionId, change(prefs.textDraft(sessionId)))
    }

    /** Words voice input heard in [sessionId] (main thread), as a [change] of the text: into its composer when on
     *  screen, else its saved draft. */
    private fun addHeard(sessionId: String, change: (String) -> String) {
        val sink = composerSink
        if (sink != null && sink.sessionId == sessionId) {
            sink.change(change)
        } else {
            prefs.setTextDraft(sessionId, change(prefs.textDraft(sessionId)))
        }
    }

    fun pipSize(wide: Boolean): Float = prefs.pipSize(wide)

    fun keyboardHeight(wide: Boolean): Float? = prefs.keyboardHeight(wide)

    fun setKeyboardHeight(wide: Boolean, dp: Float) = prefs.setKeyboardHeight(wide, dp)

    fun setPipSize(wide: Boolean, dp: Float) = prefs.setPipSize(wide, dp)

    /** Saves a prompt on the server (shared with the web app); the text stays in the sheet if that fails. */
    fun savePrompt(text: String) {
        val clean = text.trim().takeIf { it.isNotEmpty() } ?: return
        changePrompts("Saved the prompt", "Could not save the prompt") { it.savePrompt(clean) }
    }

    fun forgetPrompt(text: String) = changePrompts("Removed the saved prompt", "Could not remove the prompt") { it.removePrompt(text) }

    private fun changePrompts(done: String, failed: String, change: (KrewdApi) -> List<String>) {
        val client = api ?: return toast("$failed: not connected to Krewd")
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { change(client) } }
                .onSuccess { list ->
                    setSavedPrompts(list)
                    toast(done)
                }
                .onFailure { toast("$failed: ${it.message ?: "no answer from Krewd"}") }
        }
    }

    /** The server's saved prompts (an answer, or a `prompts` event from another phone or the web). */
    private fun setSavedPrompts(list: List<String>) {
        prefs.cacheSavedPrompts(list)
        _state.update { it.copy(savedPrompts = list) }
    }

    /** A small still of a browser tab for the Krewd tab's working cards; null when the server has none. */
    suspend fun tabSnapshot(tabId: String): androidx.compose.ui.graphics.ImageBitmap? {
        val client = api ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val bytes = client.tabSnapshot(tabId, SNAPSHOT_WIDTH)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    /**
     * Sends a message to the open task. [delivery]: steer, queue or interrupt while a turn runs, or null
     * for the server's default. The message shows at once and is kept on the phone until the server has it:
     * one worker ([runOutbox]) sends it in order once its files are uploaded and the app is connected, and
     * retries with the same client id, so it is never stored twice. Only a refusal by the server marks it
     * "Not sent" for [resend].
     */
    /** [whenSent]: in the chat of a card that is not in progress, "free" (when the heavy card is done) or "now". */
    fun send(text: String, delivery: String?, voice: Boolean = false, sessionId: String? = null, whenSent: String? = null) {
        val id = sessionId ?: _state.value.openSessionId ?: return
        val files = _state.value.draft(id)
        val chats = _state.value.chatsOf(id)
        val message = OutgoingMessage(
            clientId = UUID.randomUUID().toString(),
            sessionId = id,
            // Files and chats placed in the text go by their place in the lists sent with it (Refs).
            text = Refs.outgoing(text, files, chats),
            files = files,
            tabs = _state.value.draftTabs[id].orEmpty(),
            delivery = delivery,
            chats = chats,
            notes = _state.value.notesOf(id).map { it.copy(note = Refs.outgoing(it.note, files, chats)) },
            voice = voice,
            whenSent = whenSent,
        )
        // Into the outbox first, then out of the draft: the files and text are never only in memory.
        updateOutbox { it + message }
        clearDraft(id, deleteCopies = false)
        prefs.setTextDraft(id, "")
        setDraftChats(id, emptyList())
        setDraftNotes(id, emptyList())
        _state.update { it.copy(draftTabs = it.draftTabs - id) }
        wakeOutbox()
    }

    fun resend(clientId: String) {
        val message = _state.value.outbox.firstOrNull { it.clientId == clientId } ?: return
        updateOutbox { list -> list.map { if (it.clientId == clientId) it.copy(failed = false) else it } }
        // Files the server refused get another try too.
        message.files.filter { it.error != null && it.path != null }.forEach { f ->
            updateFile(f.localId) { it.copy(error = null) }
            startUpload(f.localId)
        }
        wakeOutbox()
    }

    private val outbox = OutboxStore(app)
    private val outboxWake = Channel<Unit>(Channel.CONFLATED)

    private fun wakeOutbox() {
        outboxWake.trySend(Unit)
    }

    /** Changes the outbox and saves what the server does not have yet, in one step. */
    private fun updateOutbox(change: (List<OutgoingMessage>) -> List<OutgoingMessage>) = synchronized(outbox) {
        val next = _state.updateAndGet { s -> s.copy(outbox = change(s.outbox)) }.outbox
        outbox.saveMessages(next.filterNot { it.sent })
    }

    /**
     * Sends the outbox in order, one message at a time: per chat the oldest unsent message goes first, once its
     * files are uploaded. Lost requests (no network, no answer) are retried with backoff and the same client id;
     * a refusal marks the message "Not sent". Runs as long as the app.
     */
    private fun runOutbox() = scope.launch(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            val heads = _state.value.outbox.filter { !it.sent && !it.failed }.distinctBy { it.sessionId }
            heads.firstOrNull { m -> m.files.any { it.error != null } }?.let { m ->
                val bad = m.files.first { it.error != null }
                refused(m, "“${bad.name}” could not be uploaded: ${bad.error}")
                continue
            }
            val message = heads.firstOrNull { it.ready }
            val client = api
            if (message == null || client == null) {
                outboxWake.receive() // a new message, a finished upload, a resend or a connection
                continue
            }
            try {
                client.send(
                    message.sessionId, message.text, message.files.mapNotNull { it.uploadId }, message.tabs,
                    message.delivery, message.clientId, message.chats, message.notes, message.voice, message.edits, message.whenSent,
                )
                attempt = 0
                updateOutbox { list -> list.map { if (it.clientId == message.clientId) it.copy(sent = true) else it } }
                outbox.delete(message.files)
                dropStored(message.clientId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.refusal) {
                    refused(message, e.message ?: "Not sent")
                    continue
                }
                // Lost on the way, or its answer was: the next try is safe. Check the connection too.
                if (attempt >= 1) kick(Kick.Resume)
                withTimeoutOrNull(Timing.backoff(Timing.SEND_RETRY_MS, attempt++)) { outboxWake.receive() }
            }
        }
    }

    /** The server answered but refused: resending would fail the same way, so the owner decides. */
    private fun refused(message: OutgoingMessage, reason: String) {
        if (message.edits != null) {
            // Back into the edit; when the message itself is gone, checkEdit keeps its words.
            launchMain {
                openEdit(message.sessionId, message.edits, message.text, message.tabs, message.chats, message.notes) { message.files }
                updateOutbox { list -> list.filterNot { it.clientId == message.clientId } }
                if (_state.value.openSessionId == message.sessionId) synchronized(pendingLive) { timeline?.takeIf { chatFresh }?.snapshot() }?.let { checkEdit(message.sessionId, it) }
            }
            updateOutbox { list -> list.map { if (it.clientId == message.clientId) it.copy(failed = true) else it } }
            _state.update { it.copy(message = reason) }
            return
        }
        updateOutbox { list -> list.map { if (it.clientId == message.clientId) it.copy(failed = true) else it } }
        _state.update { it.copy(message = reason) }
    }

    /** Drops local rows the server has stored (its own row with the same client id is in the chat now). */
    private fun dropStored(clientId: String? = null) {
        val stored = synchronized(pendingLive) { timeline?.clientIds?.toSet() }.orEmpty()
        if (_state.value.outbox.any { it.clientId in stored }) updateOutbox { list -> list.filterNot { it.clientId in stored } }
        if (clientId != null && clientId !in stored) {
            // Stored, but its event has not arrived yet (or this chat is closed): it is safe to drop once seen.
            scope.launch {
                delay(4_000)
                updateOutbox { list -> list.filterNot { it.clientId == clientId && it.sent } }
            }
        }
    }

    /** Rows for the open chat that are not stored on the server yet. */
    fun localRows(sessionId: String): List<UserItem> {
        val online = _state.value.connection is Connection.Online
        return _state.value.outbox.filter { it.sessionId == sessionId && it.edits == null }.map {
            UserItem(
                key = "local-${it.clientId}",
                text = Refs.plain(it.text, it.files.map { f -> f.name }, it.chats),
                tabs = it.tabs,
                clientId = it.clientId,
                delivery = it.delivery,
                state = when {
                    it.failed -> "failed"
                    it.sent -> "sending"
                    !it.ready -> "uploading"
                    !online -> "waiting"
                    else -> "sending"
                },
                chats = it.chats,
                notes = it.notes.map { n -> n.copy(note = Refs.plain(n.note, it.files.map { f -> f.name }, it.chats)) },
                voice = it.voice,
            )
        }
    }

    /** Edits of this chat's queued messages on their way to the server, as they will read, by message id. */
    fun savingEdits(sessionId: String): Map<String, UserItem> =
        _state.value.outbox.filter { it.sessionId == sessionId && it.edits != null }.associate { m ->
            m.edits!! to UserItem(
                key = "saving-${m.clientId}", text = m.text, chats = m.chats, notes = m.notes, tabs = m.tabs, state = "saving",
                attachments = m.files.map { Attachment(it.name, it.uploadId.orEmpty(), it.size ?: 0, it.mime.orEmpty()) },
            )
        }

    // attachments: each picked file is copied into the app at once and uploads in the background (retrying
    // while offline); the message carries the upload ids, and waits in the outbox for files still uploading

    private var nextLocalId = 1L
    private val uploadJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()

    /**
     * Adds picked files to [draft]. The composer puts them into its text at its caret; with [note] (a margin note's
     * [ReplyNote.key]) they go into that note at [caret] instead, in the same step, so the composer never sees them
     * as its own.
     */
    fun attach(draft: String, uris: List<android.net.Uri>, note: String? = null, caret: Int = 0) {
        val tokens = attachEach(draft, uris).map { (id, _) -> Refs.fileToken(id) }
        val notes = _state.value.notesOf(draft)
        if (note == null || notes.none { it.key == note }) return
        setDraftNotes(draft, notes.map { n ->
            if (n.key != note) return@map n
            val (text, at) = Refs.insert(n.note, caret, tokens)
            n.copy(note = text, rev = n.rev + 1, caret = at)
        })
    }

    /** Adds [uris] to [draft]: each file's local id, and a job that ends once it is copied into the app (or could not be). */
    private fun attachEach(draft: String, uris: List<android.net.Uri>): List<Pair<Long, Job>> {
        val resolver = app.contentResolver
        return uris.map { uri ->
            val localId = synchronized(this) { nextLocalId++ }
            var name = "file"
            var size: Long? = null
            runCatching {
                resolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) }?.let { name = it }
                        c.getColumnIndex(android.provider.OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                    }
                }
            }
            val mime = resolver.getType(uri)
            updateDraft(draft) { it + PendingFile(localId, name, size, uri = uri.toString(), mime = mime) }
            scope.launch(Dispatchers.IO) {
                try {
                    val copy = outbox.copyIn(resolver, uri, localId, name)
                    // From now on the app's own copy is used, also after the app is closed and opened again.
                    updateFile(localId) { it.copy(path = copy.path, uri = outbox.uriOf(copy).toString(), size = it.size ?: copy.length()) }
                    if (findFile(localId) == null) copy.delete() else startUpload(localId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("Krewd", "Could not copy $name ($uri)", e)
                    // The other app's link stops working once its share ends: no preview from it then.
                    updateFile(localId) { it.copy(error = "Cannot read $name", uri = null) }
                }
            }.let { localId to it }
        }
    }

    /** Uploads one file from the app's copy, waiting for a connection and retrying until the server has it or refuses it. */
    private fun startUpload(localId: Long) {
        uploadJobs.remove(localId)?.cancel()
        uploadJobs[localId] = scope.launch(Dispatchers.IO) {
            var attempt = 0
            while (true) {
                val file = findFile(localId) ?: return@launch // removed from its draft
                if (file.uploadId != null || file.error != null) return@launch
                val path = file.path ?: return@launch
                val client = apiFlow.filterNotNull().first()
                try {
                    val id = client.upload(file.name, file.mime, java.io.File(path).inputStream())
                    updateFile(localId) { it.copy(uploadId = id) }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: java.io.FileNotFoundException) {
                    updateFile(localId) { it.copy(error = "The file is gone; pick it again") }
                    return@launch
                } catch (e: Exception) {
                    if (e is ApiException && e.refusal) {
                        updateFile(localId) { it.copy(error = e.message ?: "Upload failed") }
                        return@launch
                    }
                    delay(Timing.backoff(Timing.SEND_RETRY_MS, attempt++))
                }
            }
        }
    }

    /** A picked file wherever it is now: in a draft, or in a message waiting in the outbox. */
    private fun findFile(localId: Long): PendingFile? = _state.value.let { s ->
        s.drafts.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.localId == localId } }
            ?: s.outbox.firstNotNullOfOrNull { m -> m.files.firstOrNull { it.localId == localId } }
    }

    /** Changes one picked file wherever it is, saves that, and lets the outbox see it (an upload may have finished). */
    private fun updateFile(localId: Long, change: (PendingFile) -> PendingFile) {
        synchronized(outbox) {
            val next = _state.updateAndGet { s ->
                s.copy(
                    drafts = s.drafts.mapValues { (_, list) -> list.map { if (it.localId == localId) change(it) else it } },
                    outbox = s.outbox.map { m ->
                        if (m.files.none { it.localId == localId }) m
                        else m.copy(files = m.files.map { if (it.localId == localId) change(it) else it })
                    },
                )
            }
            next.drafts.filterValues { list -> list.any { it.localId == localId } }.forEach { (key, list) -> outbox.saveDraft(key, list) }
            if (next.outbox.any { m -> m.files.any { it.localId == localId } }) outbox.saveMessages(next.outbox.filterNot { it.sent })
        }
        wakeOutbox()
    }

    /** Messages and picked files from before the app was closed: shown again, and their uploads and sends go on. */
    private fun restoreOutbox() {
        val drafts = outbox.draftKeys().associateWith { outbox.draft(it) }.filterValues { it.isNotEmpty() }
        val messages = outbox.messages()
        val files = drafts.values.flatten() + messages.flatMap { it.files }
        nextLocalId = (files.maxOfOrNull { it.localId } ?: 0L) + 1
        // The app was closed while a file was being copied: there is nothing to upload.
        val lost = files.filter { it.path == null && it.uploadId == null && it.error == null }.map { it.localId }.toSet()
        fun fix(list: List<PendingFile>) = list.map { if (it.localId in lost) it.copy(error = "Not saved; pick it again") else it }
        _state.update { s ->
            s.copy(drafts = s.drafts + drafts.mapValues { fix(it.value) }, outbox = messages.map { it.copy(files = fix(it.files)) } + s.outbox)
        }
        outbox.clean(files.mapNotNull { it.path }.toSet())
        files.filter { it.uploading && it.localId !in lost }.forEach { startUpload(it.localId) }
        if (messages.isNotEmpty()) wakeOutbox()
    }

    fun removeAttachment(draft: String, localId: Long) {
        uploadJobs.remove(localId)?.cancel()
        val file = _state.value.draft(draft).firstOrNull { it.localId == localId }
        updateDraft(draft) { list -> list.filterNot { it.localId == localId } }
        file?.let { outbox.delete(listOf(it)) }
    }

    // sharing into Krewd from other apps: the files are copied in at once and wait in [SHARE_DRAFT] (with the
    // shared text) until the owner picks a chat or New chat; then they join that draft, after what is already there

    /** One share from another app as it arrived: its files' ids, their copy jobs, and the shared text before it. */
    class ShareReceipt(val ids: List<Long>, val copies: List<Job>, private val textBefore: String, private val textAfter: String) {
        internal fun undoText(current: String): String? = textBefore.takeIf { current == textAfter }
    }

    /** What another app shared ([ShareActivity], main thread). Its files are copied in at once (see [ShareReceipt.copies]). */
    fun receiveShare(uris: List<android.net.Uri>, text: String?): ShareReceipt {
        val files = attachEach(SHARE_DRAFT, uris)
        val before = _state.value.shareText
        text?.trim()?.takeIf { it.isNotEmpty() }?.let { setShareText(joinShared(before, it)) }
        return ShareReceipt(files.map { it.first }, files.map { it.second }, before, _state.value.shareText)
    }

    /** The share was cancelled while its files were being copied in: only that share's files and text go. */
    fun cancelShare(receipt: ShareReceipt) {
        receipt.copies.forEach { it.cancel() } // one not started yet never starts; a running copy is deleted when it ends
        receipt.ids.forEach { removeAttachment(SHARE_DRAFT, it) }
        receipt.undoText(_state.value.shareText)?.let(::setShareText)
    }

    /** Drops the text shared along with the files (its × on the Share to sheet). */
    fun clearShareText() = setShareText("")

    /** Sends what was shared to the chat [sessionId], or with null to the new-task sheet (which opens). */
    fun shareTo(sessionId: String?) {
        val before = _state.value
        if (!before.sharePending) return
        if (sessionId != null && before.session(sessionId) == null) {
            toast("That chat is gone; pick another")
            return
        }
        moveDraft(SHARE_DRAFT, sessionId ?: NEW_DRAFT)
        val text = before.shareText
        setShareText("")
        if (sessionId == null) {
            if (text.isNotBlank()) setNewTaskText(joinShared(_state.value.newTaskText, text))
            if (before.openSessionId != null) closeSession()
            if (before.openRoutineId != null) closeRoutine()
            navigate(NavTab.TASKS)
            _state.update { it.copy(askNewTask = it.askNewTask + 1) }
        } else {
            // Into the chat's composer when it is on screen, else its saved draft (read when the chat opens).
            if (text.isNotBlank()) changeDraft(sessionId) { joinShared(it, text) }
            if (before.openSessionId != sessionId) openSession(sessionId)
        }
    }

    /** The shell opened the new-task sheet that [shareTo] asked for. */
    fun newTaskAsked() = _state.update { it.copy(askNewTask = 0) }

    /** The Share to sheet was closed without picking: the shared files and text are dropped. */
    fun discardShare() {
        clearDraft(SHARE_DRAFT)
        setShareText("")
    }

    private fun setShareText(text: String) {
        prefs.setTextDraft(SHARE_DRAFT, text)
        _state.update { it.copy(shareText = text) }
    }

    private fun joinShared(old: String, added: String): String = if (old.isBlank()) added else old.trimEnd() + "\n\n" + added

    /** Moves every file of draft [from] to the end of draft [to], uploads and copies included (they follow by id). */
    private fun moveDraft(from: String, to: String) = synchronized(outbox) {
        if (from == to) return@synchronized
        val next = _state.updateAndGet { s ->
            val moving = s.draft(from)
            if (moving.isEmpty()) s else s.copy(drafts = s.drafts + (to to s.draft(to) + moving) + (from to emptyList()))
        }
        outbox.saveDraft(to, next.draft(to))
        outbox.saveDraft(from, next.draft(from))
    }

    /** Empties a draft's files; [deleteCopies] unless they moved on with a message. */
    private fun clearDraft(draft: String, deleteCopies: Boolean = true) {
        val files = _state.value.draft(draft)
        updateDraft(draft) { emptyList() }
        if (deleteCopies) {
            files.forEach { uploadJobs.remove(it.localId)?.cancel() }
            outbox.delete(files)
        }
    }

    private fun updateDraft(draft: String, change: (List<PendingFile>) -> List<PendingFile>) = synchronized(outbox) {
        val next = _state.updateAndGet { s -> s.copy(drafts = s.drafts + (draft to change(s.draft(draft)))) }
        outbox.saveDraft(draft, next.draft(draft))
    }

    fun stop() {
        val id = _state.value.openSessionId ?: return
        act { it.cancel(id) }
    }

    /** Stop a task's running turn from the task list (the working card's swipe). */
    fun stopSession(id: String) = act { it.cancel(id) }

    fun decide(approval: Approval, optionId: String) = act { it.decide(approval.id, optionId) }

    fun setAutoApprove(id: String, on: Boolean): Job? = track { client ->
        val session = client.updateSession(id, JSONObject().put("auto_approve", on))
        prefs.updateEngine(session.engine) { it.copy(autoApprove = on) }
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    fun setMode(id: String, mode: String): Job? = track { client ->
        val session = client.updateSession(id, JSONObject().put("mode", mode))
        prefs.updateEngine(session.engine) { it.copy(mode = mode) }
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    fun setConfig(id: String, configId: String, value: String): Job? = track { client ->
        val session = client.updateSession(id, JSONObject().put("config", JSONObject().put(configId, value)))
        prefs.updateEngine(session.engine) { it.copy(config = it.config + (configId to value)) }
        _state.update { it.copy(sessions = upsert(it.sessions, session)) }
    }

    /** What a new task on [engineId] can choose: the engine's advertised options, else its latest task's. */
    /**
     * What the agent lists now (models, effort, permission mode). Empty while the server is listing them again, for
     * a new agent or after a switch of profile or sign-in: never an older chat's options, which can be another
     * gateway's models.
     */
    fun engineConfig(engineId: String?): List<ConfigOption> {
        val s = _state.value
        val engine = s.engines.firstOrNull { it.id == engineId } ?: s.engines.firstOrNull { it.isDefault }
        return engine?.config.orEmpty()
    }

    /** Re-read engines (their options appear once the server has probed a new engine). */
    fun refreshEngines() = act { client ->
        val engines = client.state().engines
        _state.update { it.copy(engines = engines) }
    }

    private var relistJob: Job? = null

    /**
     * After a switch of profile, a sign-in or a sign-out the server restarts the agent and lists its models again
     * (about 8 s). Read the engines again until [engine] has its new list, so every picker shows it without a restart.
     */
    private fun followRelist(engine: String) {
        relistJob?.cancel()
        relistJob = scope.launch(Dispatchers.IO) {
            repeat(15) {
                delay(3_000)
                val client = api ?: return@launch
                val engines = runCatching { client.state().engines }.getOrNull() ?: return@repeat
                _state.update { it.copy(engines = engines) }
                val info = engines.firstOrNull { it.id == engine } ?: return@launch
                if (info.config.isNotEmpty() || info.problem != null) return@launch
            }
        }
    }

    // profiles and sign-ins (Settings)

    /** Profiles, presets, sign-ins and engines, read again together (they change one another). */
    fun loadProfiles() = act { client -> reloadProfiles(client) }

    private fun reloadProfiles(client: KrewdApi) {
        val profiles = client.profiles()
        val logins = client.logins()
        val engines = client.state().engines
        _state.update { it.copy(profiles = profiles, logins = logins, engines = engines) }
    }

    /** Create (id null) or change a profile; [done] gets null on success, else what went wrong. */
    fun saveProfile(id: String?, fields: JSONObject, key: String?, done: (String?) -> Unit) {
        if (!key.isNullOrBlank() && _state.value.settings.paired) return saveProfileSigned(id, fields, key, done)
        saveProfilePlain(id, fields, key, done)
    }

    /** A gateway key on a paired phone: the owner's fingerprint signs this exact request. */
    private fun saveProfileSigned(id: String?, fields: JSONObject, key: String, done: (String?) -> Unit) {
        val client = api ?: return done("Not connected to Krewd")
        scope.launch {
            val error = try {
                val target = withContext(Dispatchers.IO) { KrewdApi.forKeys(client, _state.value.settings, creds) }
                fields.put("key", key.trim())
                val method = if (id == null) "POST" else "PATCH"
                val path = if (id == null) "/api/profiles" else "/api/profiles/$id"
                val text = fields.toString()
                val header = presence(target, method, path, text, "Save the gateway key", "Krewd stores it on the server")
                withContext(Dispatchers.IO) {
                    target.send(method, path, text, mapOf("X-Krewd-Presence" to header))
                    reloadProfiles(client)
                }
                null
            } catch (e: Exception) {
                e.message ?: "Request failed"
            }
            done(error)
        }
    }

    private fun saveProfilePlain(id: String?, fields: JSONObject, key: String?, done: (String?) -> Unit) = withResult(done) { client ->
        val target = if (key.isNullOrBlank()) client else KrewdApi.forKeys(client, _state.value.settings, creds)
        if (!key.isNullOrBlank()) fields.put("key", key.trim())
        target.saveProfile(id, fields)
        reloadProfiles(client)
    }

    fun deleteProfile(id: String, done: (String?) -> Unit) = withResult(done) { client ->
        client.deleteProfile(id)
        reloadProfiles(client)
    }

    fun refreshLogins() = act { client ->
        val logins = client.logins()
        val before = _state.value.logins.associateBy { it.engine }
        _state.update { it.copy(logins = logins) }
        // A sign-in that finished by itself (Codex) restarts an agent on its sign-in account: follow its new list.
        logins.firstOrNull { it.loggedIn == true && before[it.engine]?.loggedIn != true }?.let { followRelist(it.engine) }
    }

    fun startLogin(engine: String, done: (String?) -> Unit) = withResult(done) { client ->
        client.startLogin(engine)
        _state.update { it.copy(logins = client.logins()) }
    }

    fun submitLoginCode(engine: String, code: String, done: (String?) -> Unit) = withResult(done) { client ->
        client.submitLoginCode(engine, code.trim())
        reloadProfiles(client)
        followRelist(engine)
    }

    fun cancelLogin(engine: String) = act { client ->
        client.cancelLogin(engine)
        _state.update { it.copy(logins = client.logins()) }
    }

    fun setAgentAccount(engine: String, account: String) = act { client ->
        client.setAgentAccount(engine, account)
        reloadProfiles(client)
        followRelist(engine)
    }

    fun removeAgentAccount(engine: String, account: String) = act { client ->
        client.removeAgentAccount(engine, account)
        _state.update { it.copy(logins = client.logins()) }
    }

    fun logout(engine: String, account: String? = null) = act { client ->
        client.logout(engine, account)
        reloadProfiles(client)
        followRelist(engine)
    }

    fun setAgentProfile(engine: String, profile: String?) = act { client ->
        client.setAgentProfile(engine, profile)
        reloadProfiles(client)
        followRelist(engine)
    }

    fun setContextLimit(engine: String, limit: Int?, done: (String?) -> Unit) = withResult(done) { client ->
        client.setContextLimit(engine, limit)
        _state.update { it.copy(logins = client.logins()) }
    }

    /** Runs [block] off the main thread and reports null (it worked) or the error message to [done], on the main thread. */
    private fun withResult(done: (String?) -> Unit, block: (KrewdApi) -> Unit) {
        val client = api ?: return done("Not connected to Krewd")
        scope.launch(Dispatchers.IO) {
            val error = try {
                block(client)
                null
            } catch (e: Exception) {
                e.message ?: "Request failed"
            }
            withContext(Dispatchers.Main) { done(error) }
        }
    }

    /** One server call for a screen that keeps its own state: [done] gets the result or what went wrong, on the main thread. */
    fun <T : Any> request(block: (KrewdApi) -> T, done: (T?, String?) -> Unit) {
        val client = api ?: return done(null, "Not connected to Krewd")
        scope.launch(Dispatchers.IO) {
            val result = runCatching { block(client) }
            withContext(Dispatchers.Main) { done(result.getOrNull(), result.exceptionOrNull()?.let { it.message ?: "Request failed" }) }
        }
    }

    fun archive(id: String) = act { client ->
        val archived = client.updateSession(id, JSONObject().put("archived", true))
        _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id == id }, archived = s.archived?.let { listOf(archived) + it.filterNot { a -> a.id == id } }) }
        launchMain { if (_state.value.openSessionId == id) closeSession() }
    }

    // delete, with 3 seconds to undo

    private var deleteJob: Job? = null

    /** Hides the task now and deletes it on the server after [UNDO_MS], unless [undoDelete] comes first. */
    fun deleteSession(id: String) {
        commitDelete() // a previous delete goes through at once
        val session = _state.value.sessions.firstOrNull { it.id == id } ?: return
        _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id == id }, pendingDelete = session) }
        deleteJob = scope.launch {
            delay(UNDO_MS)
            commitDelete()
        }
    }

    fun undoDelete() {
        deleteJob?.cancel()
        val session = _state.value.pendingDelete ?: return
        _state.update { s -> s.copy(pendingDelete = null, sessions = upsert(s.sessions, session)) }
    }

    private fun commitDelete() {
        deleteJob?.cancel()
        val session = _state.value.pendingDelete ?: return
        _state.update { it.copy(pendingDelete = null) }
        live.remove(session.id)
        pushLive()
        AlertCenter.clearChat(app, session.id)
        prefs.setTextDraft(session.id, "")
        setDraftNotes(session.id, emptyList())
        endEdit(session.id)
        act { it.deleteSession(session.id) }
    }

    /** Deletes a chat on the server at once (Settings > Storage confirms first, so there is no Undo). */
    /** A deleted chat leaves the copy kept on the phone too. */
    private fun forgetKept(id: String) {
        launchMain { endEdit(id) }
        rawSessions.remove(id)
        scope.launch(Dispatchers.IO) { cache.forgetChat(id) }
    }

    /** A chat deleted on the server (a routine's earlier run chat, removed when its next run starts). */
    private fun chatGone(id: String) {
        if (id.isBlank() || _state.value.sessions.none { it.id == id }) return
        _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id == id }) }
        forgetKept(id)
        live.remove(id)
        pushLive()
        AlertCenter.clearChat(app, id)
        prefs.setTextDraft(id, "")
        setDraftNotes(id, emptyList())
        if (_state.value.openSessionId == id) {
            closeSession()
            toast("That run's chat was deleted: a newer run started")
        }
    }

    /** Chats deleted on the server at once (Settings > Delete chats): off the lists, their drafts and alerts gone. */
    fun chatsDeleted(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val gone = ids.toSet()
        _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id in gone }, archived = s.archived?.filterNot { it.id in gone }) }
        gone.forEach { id ->
            forgetKept(id)
            live.remove(id)
            AlertCenter.clearChat(app, id)
            prefs.setTextDraft(id, "")
            setDraftNotes(id, emptyList())
        }
        pushLive()
        if (_state.value.openSessionId in gone) closeSession()
    }

    fun deleteSessionNow(id: String, done: (String?) -> Unit) {
        request({ it.deleteSession(id) }) { _, problem ->
            if (problem == null) {
                _state.update { s -> s.copy(sessions = s.sessions.filterNot { it.id == id }, archived = s.archived?.filterNot { it.id == id }) }
                forgetKept(id)
                live.remove(id)
                pushLive()
                AlertCenter.clearChat(app, id)
                prefs.setTextDraft(id, "")
                setDraftNotes(id, emptyList())
                if (_state.value.openSessionId == id) closeSession()
            }
            done(problem)
        }
    }

    // Pictures decoded for the screen: thumbnails and full-screen views stay in memory up to about 48 MB.
    private val images = object : android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: androidx.compose.ui.graphics.ImageBitmap) = value.width * value.height * 4
    }

    /** [image] already decoded at [maxSide], or null; never loads. */
    fun decodedImage(ref: ImageRef, maxSide: Int): androidx.compose.ui.graphics.ImageBitmap? = images.get("${ref.key}@$maxSide")

    /** An image from a tool result, or null when not connected. Throws if the server cannot give it. */
    suspend fun toolImage(name: String): androidx.compose.ui.graphics.ImageBitmap? = image(ImageRef.Tool(name), 1600)

    /**
     * A picture decoded so its longer side is at most about [maxSide] pixels (camera rotation applied), or null
     * when it needs the server and the app is not connected. Throws if it cannot be read or is not a picture.
     */
    suspend fun image(ref: ImageRef, maxSide: Int): androidx.compose.ui.graphics.ImageBitmap? {
        val key = "${ref.key}@$maxSide"
        images.get(key)?.let { return it }
        val handedCopy = (ref as? ImageRef.Handed)?.let { handedImageCached(it.file) }
        if (ref !is ImageRef.Local && ref !is ImageRef.Diagram && handedCopy == null && api == null) return null
        val bitmap = withContext(Dispatchers.IO) {
            val source = when (ref) {
                is ImageRef.Local -> android.graphics.ImageDecoder.createSource(app.contentResolver, Uri.parse(ref.uri))
                is ImageRef.Diagram -> android.graphics.ImageDecoder.createSource(java.io.File(ref.path))
                is ImageRef.Handed -> android.graphics.ImageDecoder.createSource(handedCopy ?: handedImage(ref.file))
                else -> android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(imageBytes(ref)))
            }
            try {
                android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val side = maxOf(info.size.width, info.size.height)
                    var sample = 1
                    while (side / (sample * 2) >= maxSide) sample *= 2
                    decoder.setTargetSampleSize(sample)
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            } catch (e: java.io.IOException) {
                throw IllegalStateException(if (ref is ImageRef.Local) "Could not read the picture" else "Not a picture", e)
            }
        }
        images.put(key, bitmap)
        return bitmap
    }

    // Downloaded originals, so a thumbnail, the full-screen copy and Save or Share fetch a picture once.
    private val imageFiles = object : android.util.LruCache<String, ByteArray>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    private suspend fun imageBytes(ref: ImageRef): ByteArray {
        if (ref is ImageRef.Local) {
            return app.contentResolver.openInputStream(Uri.parse(ref.uri))?.use { it.readBytes() } ?: error("Could not read the picture")
        }
        if (ref is ImageRef.Diagram) return java.io.File(ref.path).readBytes()
        if (ref is ImageRef.Handed) return handedImage(ref.file).readBytes()
        imageFiles.get(ref.key)?.let { return it }
        val client = api ?: error("Not connected to Krewd")
        val bytes = when (ref) {
            is ImageRef.Tool -> client.toolImage(ref.file)
            is ImageRef.Small -> client.smallPicture(ref.path, ref.version, ref.width)
            is ImageRef.Sent -> client.attachment(ref.file.path.substringAfterLast('/'))
            is ImageRef.Local, is ImageRef.Diagram, is ImageRef.Handed -> error("unreachable")
        }
        imageFiles.put(ref.key, bytes)
        return bytes
    }

    // Pictures the agent handed back show in the chat by themselves: each is fetched once into the app's cache
    // (`handed-images/`, newest HANDED_IMAGE_KEEP files), so reopening a chat, the viewer, Save and Share need no
    // new download. A path linked in a reply has no known size; its copy counts as fresh for a few minutes.
    private val handedLocks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    private fun handedImageTarget(file: Attachment): java.io.File {
        val dir = java.io.File(app.cacheDir, "handed-images")
        val name = "%08x-%d-".format(file.path.hashCode(), file.size) + file.name.replace(Regex("[^\\w.-]"), "_").takeLast(80)
        return java.io.File(dir, name)
    }

    /** The cached copy of a handed-back picture when it is there and still the same file, else null. */
    private fun handedImageCached(file: Attachment): java.io.File? {
        val target = handedImageTarget(file)
        if (!target.isFile) return null
        val fresh = if (file.size >= 0) target.length() == file.size
        else System.currentTimeMillis() - target.lastModified() < HANDED_UNSIZED_FRESH_MS
        return target.takeIf { fresh }
    }

    /** A handed-back picture in the cache, downloaded first when needed (one download per file at a time). */
    private suspend fun handedImage(file: Attachment): java.io.File {
        handedImageCached(file)?.let { return it }
        val lock = handedLocks.getOrPut(file.downloadKey) { kotlinx.coroutines.sync.Mutex() }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                handedImageCached(file)?.let { return@withLock it }
                val client = api ?: error("Not connected to Krewd")
                if (file.size > HANDED_IMAGE_MAX) error("Too big to show here; tap to download")
                val target = handedImageTarget(file)
                val dir = target.parentFile!!.apply { mkdirs() }
                val part = java.io.File(dir, target.name + ".part")
                try {
                    client.downloadFile(file.path, file.size.takeIf { it >= 0 }, 0, output = { part.outputStream() }) { done, total ->
                        if (maxOf(done, total) > HANDED_IMAGE_MAX) throw java.io.IOException("Too big to show here; tap to download")
                    }
                    target.delete()
                    if (!part.renameTo(target)) error("Could not keep the picture")
                } finally {
                    part.delete()
                }
                dir.listFiles()?.filter { it.name != target.name }?.sortedByDescending { it.lastModified() }
                    ?.drop(HANDED_IMAGE_KEEP - 1)?.forEach { it.delete() }
                target
            }
        }
    }

    /** Saves the original picture (not the decoded copy) to Pictures/Krewd, where the gallery finds it. */
    fun saveImage(ref: ImageRef) {
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    val bytes = imageBytes(ref)
                    val mime = imageMime(ref, bytes)
                    val resolver = app.contentResolver
                    val name = ref.name.substringAfterLast('/').ifBlank { "image" }.let { n ->
                        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                        if (n.contains('.') || ext == null) n else "$n.$ext"
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Krewd")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not save to Pictures")
                    try {
                        resolver.openOutputStream(uri)!!.use { it.write(bytes) }
                        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                    name
                }
                toast("Saved $name to Pictures/Krewd")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(e.message ?: "Could not save the picture")
            }
        }
    }

    /** Shares the original picture with another app (the system share sheet). */
    fun shareImage(ref: ImageRef) {
        scope.launch {
            try {
                val uri = withContext(Dispatchers.IO) {
                    if (ref is ImageRef.Local) return@withContext Uri.parse(ref.uri) to (ref.mime ?: "image/*")
                    val bytes = imageBytes(ref)
                    val dir = java.io.File(app.cacheDir, "shared-images").apply { mkdirs() }
                    dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }
                    val file = java.io.File(dir, ref.name.substringAfterLast('/').ifBlank { "image" })
                    file.writeBytes(bytes)
                    androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.images", file) to imageMime(ref, bytes)
                }
                val send = Intent(Intent.ACTION_SEND).setType(uri.second).putExtra(Intent.EXTRA_STREAM, uri.first)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                app.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(e.message ?: "Could not share the picture")
            }
        }
    }

    private fun imageMime(ref: ImageRef, bytes: ByteArray): String {
        val known = when (ref) {
            is ImageRef.Local -> ref.mime
            is ImageRef.Sent -> ref.file.mime
            is ImageRef.Handed -> ref.file.mime
            is ImageRef.Tool, is ImageRef.Small -> null
            is ImageRef.Diagram -> "image/png"
        }?.takeIf { it.startsWith("image/") }
        if (known != null) return known
        val ext = ref.name.substringAfterLast('.', "").lowercase()
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outMimeType ?: "image/png"
    }

    private val _files = MutableStateFlow<Map<String, FileLoad>>(emptyMap())
    /** Handed-back files by [Attachment.downloadKey]: downloading (how much has arrived), saved, or broken off. */
    val files: StateFlow<Map<String, FileLoad>> = _files.asStateFlow()
    private val APK_MIME = "application/vnd.android.package-archive"
    private val saved = java.util.concurrent.ConcurrentHashMap<String, Uri>() // key -> its finished copy in Downloads
    private val partial = java.util.concurrent.ConcurrentHashMap<String, Uri>() // key -> the unfinished copy to resume
    private val downloadJobs = HashMap<String, Job>() // key -> its running download
    private val stoppingJobs = HashMap<String, Job>() // key -> a paused or cancelled download still winding down
    private val pausing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet() // keys paused (keep the copy)
    private val downloadConns = HashMap<Job, AtomicReference<java.net.HttpURLConnection?>>() // its connection, to close on cancel

    init {
        // Saved and broken-off downloads from earlier runs, while their files are still there.
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                prefs.downloads().mapNotNull { (key, value) ->
                    val uri = Uri.parse(value.substringAfter('|'))
                    if (exists(uri)) {
                        val load = when (value.substringBefore('|')) {
                            "done" -> FileLoad.Done
                            "pause" -> {
                                // How much is saved: the copy's length over the file's size (the key's end).
                                val size = key.substringAfterLast('|').toLongOrNull() ?: 0L
                                val have = runCatching { app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: 0L
                                FileLoad.Paused(if (size > 0) (have.toFloat() / size).coerceIn(0f, 1f) else 0f)
                            }
                            else -> FileLoad.Failed
                        }
                        if (load == FileLoad.Done) saved[key] = uri else partial[key] = uri
                        pausing.apply { if (load is FileLoad.Paused) add(key) }
                        key to load
                    } else {
                        prefs.setDownload(key, null)
                        null
                    }
                }.toMap()
            }
            _files.update { found + it }
        }
    }

    /**
     * Saves a file the agent handed back to Downloads/Krewd (once), then opens it. A paused download, or one that
     * broke off, resumes where it stopped. With [pick] the owner chooses the app that opens it.
     */
    fun openSharedFile(file: Attachment, open: Boolean = true, pick: Boolean = false) {
        val key = file.downloadKey
        if (key in downloadJobs) {
            if (pick) toast("Still downloading ${file.name}")
            return
        }
        saved[key]?.let { uri ->
            if (exists(uri)) {
                if (!open || !view(uri, file.mime, pick)) toast("Saved ${file.name} to Downloads/Krewd")
                return
            }
            saved.remove(key)
            prefs.setDownload(key, null)
        }
        val client = api ?: run { toast("Not connected to Krewd"); return }
        pausing.remove(key)
        val before = when (val now = _files.value[key]) {
            is FileLoad.Paused -> now.progress
            else -> 0f
        }
        _files.update { it + (key to FileLoad.Running(before)) }
        val conn = AtomicReference<java.net.HttpURLConnection?>()
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // A pause just before this may still be closing the same copy: let it finish first.
                stoppingJobs[key]?.join()
                val uri = withContext(Dispatchers.IO) { saveToDownloads(client, file, conn) }
                saved[key] = uri
                prefs.setDownload(key, "done|$uri")
                _files.update { it + (key to FileLoad.Done) }
                if (!open || !view(uri, file.mime, pick)) toast("Saved ${file.name} to Downloads/Krewd")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A cancelled download ends with the closed connection's error: not a failure to show.
                if (currentCoroutineContext()[Job]?.isActive != false) {
                    partial[key]?.let { prefs.setDownload(key, "part|$it") }
                    _files.update { it + (key to FileLoad.Failed) }
                    toast(e.message ?: "Download failed")
                }
            } finally {
                val me = currentCoroutineContext()[Job]
                downloadConns.remove(me)
                if (downloadJobs[key] === me) downloadJobs.remove(key)
                if (stoppingJobs[key] === me) stoppingJobs.remove(key)
            }
        }
        downloadJobs[key] = job
        downloadConns[job] = conn
        job.start()
    }

    // In-app previews (ui/FilePreview.kt): Markdown, PDF and HTML open inside the app, from a copy in the cache.

    private val _preview = MutableStateFlow<FilePreview?>(null)
    val preview: StateFlow<FilePreview?> = _preview.asStateFlow()
    private var previewJob: Job? = null

    /** A handed-back file: Markdown, PDF and HTML open in the app; anything else downloads and opens as before. */
    fun openHandedFile(file: Attachment) {
        if (PreviewKind.of(file.name, file.mime) != null) openPreview(file) else openSharedFile(file)
    }

    private val abouts = object : android.util.LruCache<String, Pair<Long, FileAbout>>(300) {}

    /** What was last known of a file, to show at once. */
    fun keptAbout(path: String): FileAbout? = abouts.get(path)?.second

    /** What the preview of a handed-back file says; asked for again after a minute, since a file can change. */
    suspend fun fileAbout(path: String): FileAbout {
        val now = android.os.SystemClock.elapsedRealtime()
        abouts.get(path)?.let { (at, about) -> if (now - at < 60_000) return about }
        val client = api ?: withTimeoutOrNull(Timing.CONNECT_TIMEOUT_MS.toLong()) { apiFlow.filterNotNull().first() } ?: error("Not connected to Krewd")
        return withContext(Dispatchers.IO) { client.fileAbout(path) }.also { abouts.put(path, now to it) }
    }

    private val sources = FileSources(app) { path, from, to -> (api ?: throw java.io.IOException("Not connected to Krewd")).openFile(path, from, to) }

    /** What a handed-back video or sound plays from: its copy in Downloads when that is still the same file, else Krewd. */
    fun playSource(file: Attachment, about: FileAbout?): androidx.media3.exoplayer.source.MediaSource {
        val copy = saved[file.downloadKey]?.takeIf { uri ->
            val size = runCatching { app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull()
            size != null && (about == null || size == about.size)
        }
        return if (copy != null) sources.saved(copy) else sources.remote(file.path, about?.version)
    }

    /** A link in a reply that names a previewable file by its path (`/home/.../outputs/a.md`, `file://...`). */
    fun previewPath(uri: String): Attachment? {
        val path = linkedPath(uri) ?: return null
        val name = path.substringAfterLast('/').ifBlank { return null }
        val kind = PreviewKind.of(name, null) ?: return null
        return Attachment(name, path, -1, kind.mime)
    }

    /** A link in a reply that names a picture by its path: it opens in the image viewer. */
    fun imagePath(uri: String): Attachment? {
        val path = linkedPath(uri) ?: return null
        val name = path.substringAfterLast('/').ifBlank { return null }
        if (!isImageFile(null, name)) return null
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase()) ?: "image/*"
        return Attachment(name, path, -1, mime)
    }

    private fun linkedPath(uri: String): String? = when {
        uri.startsWith("file://") -> Uri.decode(uri.removePrefix("file://"))
        uri.startsWith("/") || uri.startsWith("~/") -> uri
        else -> null
    }

    fun openPreview(file: Attachment) {
        val kind = PreviewKind.of(file.name, file.mime) ?: return
        previewJob?.cancel()
        _preview.value = FilePreview(file, kind)
        previewJob = scope.launch {
            try {
                val local = withContext(Dispatchers.IO) { previewCopy(file, kind) }
                _preview.update { if (it?.file == file) it.copy(local = local) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _preview.update { if (it?.file == file) it.copy(error = e.message ?: "Could not open ${file.name}") else it }
            }
        }
    }

    fun closePreview() {
        previewJob?.cancel()
        _preview.value = null
    }

    /** Secondary actions of a preview: save the file to Downloads/Krewd, or share the preview's copy. */
    fun downloadPreview() {
        val p = _preview.value ?: return
        val size = p.local?.length() ?: p.file.size
        openSharedFile(p.file.copy(size = size), open = false)
    }

    fun sharePreview() {
        val p = _preview.value ?: return
        val local = p.local ?: return toast("Still loading ${p.file.name}")
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.images", local)
            val send = Intent(Intent.ACTION_SEND).setType(p.kind.mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            app.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { toast(it.message ?: "Could not share ${p.file.name}") }
    }

    /**
     * The file in the app's cache (`previews/`, newest [PREVIEW_KEEP] files): fetched once per path and size, at most
     * [PreviewKind.maxBytes]. Unknown sizes (a path linked in a reply) are fetched again each time.
     */
    private suspend fun previewCopy(file: Attachment, kind: PreviewKind): java.io.File {
        val client = api ?: withTimeoutOrNull(Timing.CONNECT_TIMEOUT_MS.toLong()) { apiFlow.filterNotNull().first() }
            ?: error("Not connected to Krewd")
        val dir = java.io.File(app.cacheDir, "previews").apply { mkdirs() }
        val name = "%08x-".format(file.path.hashCode()) + file.name.replace(Regex("[^\\w.-]"), "_").takeLast(80)
        val target = java.io.File(dir, name)
        if (file.size >= 0 && target.isFile && target.length() == file.size) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val part = java.io.File(dir, "$name.part")
        try {
            client.downloadFile(file.path, file.size.takeIf { it >= 0 }, 0, output = { part.outputStream() }) { done, total ->
                if (maxOf(done, total) > kind.maxBytes) throw java.io.IOException("${file.name} is too big to preview here; use Download")
                if (!currentCoroutineContextActive()) throw CancellationException("Preview closed")
            }
            target.delete()
            if (!part.renameTo(target)) error("Could not keep the preview copy")
        } finally {
            part.delete()
        }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(PREVIEW_KEEP)?.forEach { it.delete() }
        return target
    }

    private fun currentCoroutineContextActive(): Boolean = previewJob?.isActive != false

    /** Pauses [file]'s download: what has arrived stays (hidden in Downloads/Krewd) and resumes from there. */
    fun pauseSharedFile(file: Attachment) {
        val key = file.downloadKey
        val job = downloadJobs.remove(key) ?: return
        val progress = (_files.value[key] as? FileLoad.Running)?.progress ?: 0f
        pausing.add(key)
        stopDownload(key, job)
        _files.update { it + (key to FileLoad.Paused(progress)) }
    }

    /**
     * Stops [file]'s download (running, paused or broken off) and deletes its half-written copy; the chip is as
     * new again.
     */
    fun cancelSharedFile(file: Attachment) {
        val key = file.downloadKey
        pausing.remove(key)
        val job = downloadJobs.remove(key)
        if (job != null) {
            stopDownload(key, job) // saveToDownloads deletes the copy as it stops
        } else {
            scope.launch {
                stoppingJobs[key]?.join()
                val uri = partial.remove(key) ?: return@launch
                prefs.setDownload(key, null)
                withContext(Dispatchers.IO) { runCatching { app.contentResolver.delete(uri, null, null) } }
            }
        }
        _files.update { it - key }
    }

    private fun stopDownload(key: String, job: Job) {
        stoppingJobs[key] = job
        job.cancel()
        // Closing the connection ends a read that is waiting on the network straight away.
        downloadConns[job]?.get()?.let { c -> Thread { runCatching { c.disconnect() } }.start() }
    }

    private suspend fun saveToDownloads(client: KrewdApi, file: Attachment, conn: AtomicReference<java.net.HttpURLConnection?>): Uri {
        val job = currentCoroutineContext()[Job]
        val key = file.downloadKey
        val resolver = app.contentResolver
        // A broken-off download goes on in its unfinished copy; otherwise a new, hidden (pending) copy.
        val old = partial[key]
        val have = old?.let { uri -> runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() }
        val uri = if (old != null && have != null && have >= 0) old else {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, file.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Krewd")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            (resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not save to Downloads")).also {
                partial[key] = it
                prefs.setDownload(key, "part|$it")
            }
        }
        val from = if (uri == old) have ?: 0L else 0L
        try {
            var shown = -1
            client.downloadFile(
                file.path, file.size, from,
                onConnect = { conn.set(it); if (job?.isActive == false) it.disconnect() },
                output = { resumed -> resolver.openOutputStream(uri, if (resumed) "wa" else "wt") ?: error("Could not write to Downloads") },
            ) { done, total ->
                if (job?.isActive == false) throw CancellationException("Download cancelled")
                // Every whole percent, so the chip's shade moves smoothly without flooding the UI.
                val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                if (percent != shown) {
                    shown = percent
                    _files.update { if (it[key] is FileLoad.Running) it + (key to FileLoad.Running(percent / 100f)) else it }
                }
            }
            if (job?.isActive == false) throw CancellationException("Download cancelled")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            partial.remove(key)
            return uri
        } catch (e: Exception) {
            // Paused or failed: the copy stays, to resume from. Cancelled: nothing half-downloaded is left behind.
            if (job?.isActive == false) {
                if (key in pausing) {
                    prefs.setDownload(key, "pause|$uri")
                } else {
                    runCatching { resolver.delete(uri, null, null) }
                    partial.remove(key)
                    prefs.setDownload(key, null)
                }
            }
            throw e
        }
    }

    /** Opens a saved file in an app that can show it, with [pick] the one the owner chooses; false when no app can. */
    private fun view(uri: Uri, mime: String, pick: Boolean = false): Boolean {
        // An APK needs this app to be allowed to install apps; without it the installer opens and does nothing.
        if (mime == APK_MIME && !app.packageManager.canRequestPackageInstalls()) {
            toast("Allow Krewd to install apps, then tap the file again")
            val settings = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { app.startActivity(settings) }.isSuccess
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = if (pick) Intent.createChooser(intent, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK) else intent
        return runCatching { app.startActivity(opened) }.isSuccess
    }

    private fun exists(uri: Uri): Boolean = runCatching { app.contentResolver.openFileDescriptor(uri, "r")?.close() }.isSuccess

    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun toast(text: String) = _state.update { it.copy(message = text) }

    /** Emergency: the server stops its agents and exits; systemd starts it again. It tells every open app first, this
     *  one too ("restarting" on the live connection), which then reconnects by itself. */
    fun restartBackend() = act { it.restartServer() }

    // the agents' browser

    fun refreshTabs() = act { client -> setTabs(client.browserTabs()) }

    /** Keeps the tab pills in a stable order: tabs stay where they are, new ones go to the end. */
    private fun setTabs(tabs: BrowserTabs) {
        val ids = tabs.tabs.map { it.id }
        synchronized(tabOrder) {
            tabOrder.retainAll(ids.toSet())
            ids.filterNot { it in tabOrder }.forEach { tabOrder.add(it) }
        }
        val byId = tabs.tabs.associateBy { it.id }
        val ordered = synchronized(tabOrder) { tabOrder.mapNotNull { byId[it] } }
        _state.update { s ->
            val selected = s.browserTabId?.takeIf { it in byId } ?: ordered.firstOrNull()?.id
            // A tab picked for a chat goes with its page, folded too (then no live view is there to notice).
            val closed = if (tabs.available) s.pipTabs.filterValues { it !in byId }.keys else emptySet()
            s.copy(browser = tabs.copy(tabs = ordered), browserTabId = selected, pipTabs = s.pipTabs - closed, pipFolds = s.pipFolds - closed)
        }
    }

    fun selectTab(id: String) = _state.update { it.copy(browserTabId = id) }

    /** A chat another page was opened from: where the owner was in it, its own Back trail, and the page under it. */
    private class ChatFrom(
        val chat: String, val place: ChatPlace?, val trail: List<String>, val tab: Int,
        val card: String?, val cardOverChat: Boolean, val routine: String?, val routineDetail: Routine?,
    )

    /** The chat the Browser screen was opened from; null when it was opened from the nav bar. */
    private var browserFrom: ChatFrom? = null

    private fun leavingChat(): ChatFrom? = _state.value.let { s ->
        s.openSessionId?.let {
            ChatFrom(it, readChatPlace?.invoke(), chatTrail.toList(), s.navTab, s.openCardId, s.cardOverChat, s.openRoutineId, s.routineDetail)
        }
    }

    /** Back in that chat, as it was. */
    private fun returnTo(from: ChatFrom) {
        _state.update {
            val card = from.card?.takeIf { id -> it.card(id) != null }
            it.copy(navTab = from.tab, openCardId = card, cardOverChat = from.cardOverChat && card != null, openRoutineId = from.routine, routineDetail = from.routineDetail)
        }
        chatTrail.clear()
        chatTrail.addAll(from.trail)
        // Deleted meanwhile: the chat before it, else the page it was opened from.
        if (knows(from.chat)) showSession(from.chat, from.place) else backFromChat()
    }

    /** A place in a chat: the lowest row on the screen, and how far it is scrolled (px). */
    class ChatPlace(val row: Any, val offset: Int)

    /** Where the owner is in the chat on the screen, null at its end; the chat's screen sets it. */
    var readChatPlace: (() -> ChatPlace?)? = null
    private var chatPlace: Pair<String, ChatPlace>? = null

    /** Where to open the chat [id]: set by Back from the browser, else null (its end). */
    fun chatPlace(id: String?): ChatPlace? = chatPlace?.takeIf { it.first == id }?.second

    /** Opens the Browser screen on a tab from the open chat (its picture-in-picture or menu): Back returns to that chat. */
    fun openBrowserAt(tabId: String?) {
        browserFrom = leavingChat()
        // The page the chat was opened from (a routine's, a card's) would be over the browser.
        _state.update {
            it.copy(navTab = NavTab.BROWSER, browserTabId = tabId ?: it.browserTabId, openCardId = null, openRoutineId = null, routineDetail = null)
        }
        closeSession()
    }

    /** Back from a tab of the nav bar: from the browser to the chat it was opened from (as it was), else Home. */
    fun backFromTab() {
        val from = browserFrom?.takeIf { _state.value.navTab == NavTab.BROWSER }
        browserFrom = null
        if (from == null) return navigate(NavTab.TASKS)
        returnTo(from)
    }

    private fun knows(chat: String): Boolean = _state.value.let { s -> s.session(chat) != null || s.archived.orEmpty().any { it.id == chat } }

    fun newTab(url: String? = null, done: (BrowserTab) -> Unit = {}) = act { client ->
        val tab = client.newTab(url)
        setTabs(client.browserTabs())
        _state.update { it.copy(browserTabId = tab.id) }
        launchMain { done(tab) }
    }

    fun closeTab(id: String) = act { client ->
        client.closeBrowserTab(id)
        if (_state.value.browserTabId == id) _state.update { it.copy(browserTabId = null) }
        setTabs(client.browserTabs())
    }

    /** Closes every tab no agent is using right now (Browser > All tabs > Close unused). */
    fun closeUnusedTabs() = act { client ->
        val (closed, held) = client.closeUnusedTabs()
        setTabs(client.browserTabs())
        _state.update {
            it.copy(message = (if (closed == 1) "Closed 1 tab" else "Closed $closed tabs") +
                if (held > 0) " · $held in use by an agent stayed" else "")
        }
    }

    /** The size of the live view on the phone (CSS pixels and scale), for laying a tab out vertically. */
    @Volatile var viewBox: Triple<Int, Int, Float>? = null

    /**
     * Vertical (laid out for the phone) or horizontal (the normal 1080p window), per tab. The server keeps
     * it, and drops vertical when an agent uses the tab, so coming back never undoes the agent's layout.
     */
    fun setTabVertical(tabId: String, on: Boolean) {
        val box = viewBox
        if (on && box == null) return
        markTab(tabId) { it.copy(vertical = on) }
        act { client ->
            try {
                if (on) client.setTabView(tabId, true, box!!.first, box.second, box.third) else client.setTabView(tabId, false, 0, 0, 0f)
            } catch (e: ApiException) {
                markTab(tabId) { it.copy(vertical = false) }
                throw e
            }
        }
    }

    private fun markTab(tabId: String, change: (BrowserTab) -> BrowserTab) = _state.update { s ->
        val b = s.browser ?: return@update s
        s.copy(browser = b.copy(tabs = b.tabs.map { if (it.id == tabId) change(it) else it }))
    }

    /** Opens the chat of the agent using a tab (from the view-only bar). */
    fun openChatOf(sessionId: String) {
        // The chat this screen was opened from: the same as Back.
        if (browserFrom?.chat == sessionId) return backFromTab()
        navigate(NavTab.TASKS)
        openSession(sessionId)
    }

    /** Standard (up to 30 fps) or high quality (sharper, up to 60 fps) live view; the stream restarts with the new setting. */
    fun setHighQuality(on: Boolean) {
        prefs.setHighQuality(on)
        _state.update { it.copy(highQuality = on) }
        val tabId = watched ?: return
        api?.let { startStream(it, tabId, keepFrame = true) }
    }

    /** Lays the tab out for the phone (vertical) or the normal 1080p window (horizontal). */
    fun applyView(tabId: String, vertical: Boolean, width: Int, height: Int, scale: Float) = act { client ->
        client.setTabView(tabId, vertical, width, height, scale)
    }

    fun inputCursor(engineId: String?): Boolean = prefs.cursorMode(engineId)

    fun setInputCursor(engineId: String?, cursor: Boolean) = prefs.setCursorMode(engineId, cursor)

    fun addTabToChat(sessionId: String, tab: BrowserTab) {
        _state.update { s ->
            val list = s.draftTabs[sessionId].orEmpty().filterNot { it.id == tab.id } + tab
            s.copy(draftTabs = s.draftTabs + (sessionId to list))
        }
        openSession(sessionId)
    }

    fun removeDraftTab(sessionId: String, tabId: String) = _state.update { s ->
        s.copy(draftTabs = s.draftTabs + (sessionId to s.draftTabs[sessionId].orEmpty().filterNot { it.id == tabId }))
    }

    fun showPip(sessionId: String, tabId: String) {
        _state.update { s -> s.copy(pipTabs = s.pipTabs + (sessionId to tabId), pipFolds = s.pipFolds - sessionId, goneTabs = s.goneTabs - tabId) }
        openSession(sessionId)
    }

    /** Folds a chat's picture-in-picture into a tab at its edge ([y]: how high it was on the screen, px). The task keeps running. */
    fun foldPip(sessionId: String, right: Boolean, y: Float) = _state.update { s ->
        s.copy(pipFolds = s.pipFolds + (sessionId to PipFold(s.session(sessionId)?.browserView?.key, right, y)))
    }

    /** A tap on that tab: the live view is back. */
    fun unfoldPip(sessionId: String) = _state.update { it.copy(pipFolds = it.pipFolds - sessionId) }

    /** The corner the picture-in-picture rests in (right, bottom), the same in every chat while the app runs. */
    var pipCorner: Pair<Boolean, Boolean> = true to false

    /** Drops picked tabs that have closed: while one is folded no live view notices. Quiet: it runs by itself. */
    suspend fun checkPickedTabs() {
        val client = api ?: return
        withContext(Dispatchers.IO) { runCatching { setTabs(client.browserTabs()) }.onFailure { android.util.Log.w("Krewd", "checking a picked tab failed", it) } }
    }

    /**
     * Streams [tabId] live into [frame], for whichever screen shows it. One stream at a time. [sharp]: the Browser
     * screen, which also gets a full-size frame once the page is still (the picture-in-picture does not).
     */
    fun watchTab(tabId: String, sharp: Boolean = true) {
        if (watched == tabId && streamJob?.isActive == true && sharp == streamSharp) return
        watched = tabId
        streamSharp = sharp
        // Until the screen has measured itself ([streamSize]): the Browser screen's last size, else the display's.
        streamBox = if (sharp) screenBox ?: app.resources.displayMetrics.let { it.widthPixels to it.heightPixels } else PIP_BOX to PIP_BOX
        val client = api
        if (client == null) {
            // Offline (starting up or reconnecting): the stream starts when the connection is back.
            stopStream()
            return
        }
        startStream(client, tabId)
    }

    /** [sharp] as given to [watchTab]: a screen that leaves late does not end the stream the next one has taken over. */
    fun unwatch(tabId: String, sharp: Boolean = true) {
        if (watched != tabId || sharp != streamSharp) return
        watched = null
        stopStream()
        _frame.value = null
    }

    /** The watched tab's picture now covers [width] x [height] pixels (measured, zoomed, rotated, resized). */
    fun streamSize(tabId: String, width: Int, height: Int) {
        if (watched != tabId || width <= 0 || height <= 0) return
        val box = width to height
        if (streamSharp) screenBox = box
        if (box == streamBox) return
        streamBox = box
        val live = tabLive ?: return
        scope.launch(Dispatchers.IO) {
            // A failed send means the socket is going: the next one says hello with this size.
            runCatching { live.resize(width, height) }
        }
    }

    // Input goes out one request at a time, in order; pointer moves are merged so only the latest is sent.
    private val inputQueue = ArrayDeque<Triple<String, JSONObject, ((JSONObject) -> Unit)?>>()
    private val inputSignal = Channel<Unit>(Channel.CONFLATED)

    fun tabInput(tabId: String, event: JSONObject, onResult: ((JSONObject) -> Unit)? = null) {
        synchronized(inputQueue) {
            val last = inputQueue.lastOrNull()
            if (event.isMove() && last != null && last.first == tabId && last.second.isMove() && last.third == null) {
                inputQueue.removeLast()
            }
            inputQueue.addLast(Triple(tabId, event, onResult))
        }
        inputSignal.trySend(Unit)
    }

    private fun JSONObject.isMove() = optString("type") == "mouse" && optString("action") == "move"

    private fun startInputWorker() = scope.launch(Dispatchers.IO) {
        for (signal in inputSignal) {
            while (true) {
                val next = synchronized(inputQueue) { inputQueue.removeFirstOrNull() } ?: break
                val client = api ?: continue
                try {
                    // Up the tab's socket when it is open: no request per event, and the server does them in order,
                    // merging what queues up. Otherwise (an older server, or the socket just dropped) a request each.
                    val live = tabLive?.takeIf { it.tabId == next.first && !it.closed }
                    val sent = live != null && runCatching {
                        live.input(next.second, next.third?.let { callback ->
                            { result: JSONObject ->
                                if (result.optBoolean("ok")) launchMain { callback(result) }
                                else if (result.optInt("status") == 404) refreshTabs()
                            }
                        })
                    }.isSuccess
                    if (sent) continue
                    val result = client.browserInput(next.first, next.second)
                    next.third?.let { callback -> launchMain { callback(result) } }
                } catch (e: ApiException) {
                    if (e.code == 404) refreshTabs()
                } catch (e: Exception) {
                    // A dropped pointer move is harmless; the next one carries the position.
                }
            }
        }
    }

    private fun startStream(client: KrewdApi, tabId: String, keepFrame: Boolean = false) {
        stopStream()
        if (!keepFrame) _frame.value = null
        if (_state.value.streamError != null) _state.update { it.copy(streamError = null, streamFailures = 0) }
        streamJob = scope.launch(Dispatchers.IO) {
            var failures = 0
            while (watched == tabId) {
                try {
                    val onFrame = { frame: BrowserFrame ->
                        failures = 0
                        if (watched == tabId) _frame.value = frame
                        if (_state.value.streamError != null) _state.update { it.copy(streamError = null, streamFailures = 0) }
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val live = if (now < noTabLiveUntil) null else try {
                        val box = streamBox
                        (api ?: client).openTabLive(tabId, _state.value.highQuality, box.first, box.second, streamSharp, Timing.CONNECT_TIMEOUT_MS)
                    } catch (e: LiveSocket.Refused) {
                        if (e.status != 403 && e.status != 404) throw e
                        // A server without the tab socket (older than 0.57): the old stream, and ask again later.
                        noTabLiveUntil = now + NO_TAB_LIVE_MS
                        null
                    }
                    if (live != null) {
                        // Stopped while the socket was opening (opening cannot be interrupted): not this stream's any more.
                        if (!isActive) {
                            live.close()
                            break
                        }
                        tabLive = live
                        try {
                            // The size may have been measured while the socket opened.
                            val box = streamBox
                            if (watched == tabId) live.resize(box.first, box.second)
                            live.read(onFrame)
                        } finally {
                            if (tabLive === live) tabLive = null
                            live.close()
                        }
                    } else {
                        val box = streamBox
                        val s = (api ?: client).openBrowserStream(tabId, _state.value.highQuality, box.first, box.second)
                        stream = s
                        s.read(onFrame)
                    }
                } catch (e: Exception) {
                    if (watched != tabId || !isActive) break  // stopped on purpose: nothing failed
                    failures++
                    // The phone's session ran out while the tab was open: the next try signs in again.
                    if (e is ApiException && e.code == 401) (api ?: client).dropSession()
                    val gone = e is ApiException && e.code == 404
                    val why = when {
                        gone -> "That tab is closed"
                        e is ApiException && e.code == 503 -> "The browser is not running"
                        e is ApiException -> "The live view failed (HTTP ${e.code})"
                        else -> "No connection"
                    }
                    _state.update { it.copy(streamError = why, streamFailures = failures) }
                    if (gone) {
                        // A closed tab has nothing more to show: its picture-in-picture goes (the server clears the
                        // chat's view too), instead of a frozen last frame.
                        _state.update { s -> s.copy(pipTabs = s.pipTabs.filterValues { it != tabId }, pipFolds = s.pipFolds - s.pipTabs.filterValues { it == tabId }.keys, goneTabs = s.goneTabs + tabId) }
                        refreshTabs()
                        break
                    }
                }
                delay(if (failures > 3) 5_000 else 1_000)
            }
        }
    }

    private fun stopStream() {
        streamJob?.cancel()
        streamJob = null
        val s = stream
        stream = null
        val live = tabLive
        tabLive = null
        // Closing unblocks the reading thread; do it off the main thread.
        if (s != null || live != null) scope.launch(Dispatchers.IO) {
            runCatching { s?.close() }
            runCatching { live?.close() }
        }
    }

    // security: this phone's keys, the owner's security key, fingerprint-signed requests

    /** Signs one request with the presence key after the owner's fingerprint; returns the X-Krewd-Presence header. */
    private suspend fun presence(client: KrewdApi, method: String, path: String, text: String, title: String, subtitle: String): String {
        val nonce = withContext(Dispatchers.IO) { client.nonce("presence").getString("nonce") }
        val front = activity?.get() ?: throw java.io.IOException("Open Krewd to confirm")
        val message = "krewd-presence-v1\n$nonce\n$method\n$path\n${b64(sha256(text.toByteArray()))}"
        val sig = withContext(Dispatchers.Main) { Presence.sign(front, title, subtitle, message.toByteArray()) }
        return "$nonce.${b64(sig)}"
    }

    private var keyJob: Job? = null

    /** Stops waiting for the owner key (the owner tapped Cancel). */
    fun cancelKeyStep() {
        keyJob?.cancel()
        _state.update { it.copy(securityStep = null) }
    }

    fun loadSecurity() = act { client ->
        val o = client.securityState()
        val devices = o.optJSONArray("devices").objects().map(Device::from)
        val keys = o.optJSONArray("keys").objects().map(OwnerKey::from)
        _state.update { it.copy(devices = devices, ownerKeys = keys, passkeyRpId = o.optStringOrNull("passkey_rp_id")) }
    }

    /**
     * What an owner passkey signs for [purpose] (the server's challenge_param). The "krewd-u2f-v1" label is from the
     * first version, when owner keys were U2F; every paired device's proof is over it, so it stays.
     */
    private fun ownerChallenge(purpose: String, nonce: String, payload: String): ByteArray =
        sha256("krewd-u2f-v1\n$purpose\n$nonce\n$payload".toByteArray())

    /**
     * An owner passkey's signature over what the server expects for [purpose], as the request's `passkey` field.
     * [n] is the nonce answer, which lists the keys; Android offers the phone's passkey and the security key.
     */
    private suspend fun ownerSign(front: android.app.Activity, n: JSONObject, purpose: String, payload: String,
                                  allowPasskeys: List<Pair<String, List<String>>>? = null): JSONObject {
        val rp = n.optStringOrNull("passkey_rp_id") ?: throw java.io.IOException("Passkeys are not set up on the Krewd server")
        val allow = allowPasskeys ?: n.optJSONArray("keys").objects().map(OwnerKey::from)
            .mapNotNull { k -> k.credentialId?.let { it to k.transports } }
        if (allow.isEmpty()) throw java.io.IOException("No passkey is registered with Krewd yet")
        _state.update { it.copy(securityStep = "Confirm with your passkey (security key: plug it in or hold it to the back, enter its PIN, touch it)") }
        return JSONObject().put("passkey", Passkeys.sign(front, rp, ownerChallenge(purpose, n.getString("nonce"), payload), allow))
    }

    private fun JSONObject.merge(other: JSONObject): JSONObject = apply { other.keys().forEach { put(it, other.get(it)) } }

    /** A client for pairing: the normal check, or, for a phone with no pin yet, the capturing one (see Tls.Capture). */
    private fun pairingClient(settings: ConnectionSettings, setup: Credentials): KrewdApi {
        var last: Exception? = null
        for (address in settings.addresses) {
            val normal = KrewdApi(address, setup, settings.pin)
            try {
                normal.probe(4_000)
                return normal
            } catch (e: Exception) {
                last = e
            }
            if (settings.pin.isBlank()) {
                val capturing = KrewdApi(address, setup, "", Tls.Capture())
                try {
                    capturing.probe(4_000)
                    return capturing
                } catch (e: Exception) {
                    last = e
                }
            }
        }
        throw last ?: java.io.IOException("Add the server's address first")
    }

    /**
     * Pairs this phone with an owner key. The first phone (setup token) makes the owner's first passkey, on this
     * phone or with [onSecurityKey] on the security key, and signs with it; later phones need only a registered
     * key. Afterwards the token is gone from this phone.
     */
    fun pairPhone(name: String, onSecurityKey: Boolean = false, done: (String?) -> Unit) {
        val front = activity?.get() ?: return done("Open Krewd first")
        keyJob = scope.launch {
            val error = try {
                _state.update { it.copy(securityStep = "Getting ready…") }
                val settings = prefs.load()
                val setup = Credentials(settings.token, "")
                val (client, n, keys) = withContext(Dispatchers.IO) {
                    val client = pairingClient(settings, setup)
                    Keys.delete()
                    Triple(client, client.nonce("pair"), Keys.ensure())
                }
                val first = !n.optBoolean("paired")
                if (first && settings.token.isBlank()) throw java.io.IOException("This server is not set up yet: open the code from ./master.sh token first")
                val nonce = n.getString("nonce")
                val deviceId = java.util.UUID.randomUUID().toString()
                val pinSeen = client.pinSeen()
                val (deviceKey, presenceKey) = keys
                val payload = "$deviceId|${b64(sha256(deviceKey))}|${b64(sha256(presenceKey))}|$pinSeen"
                val register = ownerChallenge("register", nonce, "")
                val body = JSONObject().put("nonce", nonce).put("device_id", deviceId).put("name", name.ifBlank { android.os.Build.MODEL })
                    .put("pin_seen", pinSeen).put("device_key", b64(deviceKey)).put("presence_key", b64(presenceKey))
                    .put("device_sig", b64(Keys.signWithDevice("krewd-device-v1\npair\n$nonce\n$pinSeen".toByteArray())))
                when {
                    first -> {
                        // Set up with a passkey: make it, then sign this phone's keys with it (two fingerprint prompts).
                        val rp = n.optStringOrNull("passkey_rp_id") ?: throw java.io.IOException("Passkeys are not set up on the Krewd server")
                        _state.update { it.copy(securityStep = if (onSecurityKey) "Register your security key: plug it in or hold it to the back, enter its PIN, touch it" else "Save a passkey for Krewd") }
                        val reg = Passkeys.create(front, rp, register, emptyList(), securityKey = onSecurityKey)
                        body.put("passkey_registration", reg).put("key_name", if (onSecurityKey) "Security key passkey" else "Passkey (${android.os.Build.MODEL})")
                        val transports = reg.optJSONArray("transports").let { a -> (0 until (a?.length() ?: 0)).map { a!!.getString(it) } }
                        body.merge(ownerSign(front, n, "pair", payload, allowPasskeys = listOf(reg.getString("credential_id") to transports)))
                    }
                    else -> body.merge(ownerSign(front, n, "pair", payload))
                }
                _state.update { it.copy(securityStep = "Checking with Krewd…") }
                val result = withContext(Dispatchers.IO) { client.pair(body, withToken = first) }
                val capture = client.captured()
                val pin = if (capture != null && !capture.trustedBySystem) capture.pin.orEmpty() else settings.pin
                val paired = settings.copy(token = "", deviceId = result.getString("device_id"), pin = pin)
                prefs.save(paired)
                creds = Credentials.of(paired).also { it.session = result.optStringOrNull("session") }
                _state.update { it.copy(settings = prefs.load(), message = "This phone is set up with your passkey") }
                connect()
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                "Cancelled"
            } catch (e: Exception) {
                e.message ?: "Pairing failed"
            } finally {
                _state.update { it.copy(securityStep = null) }
            }
            done(error)
        }
    }

    /** Removes a phone or browser from Krewd, confirmed with an owner passkey. */
    fun removeDevice(device: Device, done: (String?) -> Unit) {
        val front = activity?.get() ?: return done("Open Krewd first")
        val client = api ?: return done("Not connected to Krewd")
        keyJob = scope.launch {
            val error = try {
                val n = withContext(Dispatchers.IO) { client.nonce("revoke") }
                val body = JSONObject().put("nonce", n.getString("nonce")).merge(ownerSign(front, n, "revoke", device.id))
                withContext(Dispatchers.IO) { client.revokeDevice(device.id, body) }
                if (device.current) forgetThisPhone() else loadSecurity()
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                "Cancelled"
            } catch (e: Exception) {
                e.message ?: "Could not remove the phone"
            } finally {
                _state.update { it.copy(securityStep = null) }
            }
            done(error)
        }
    }

    /** This phone was removed from Krewd: drop its keys, so it can be set up again. */
    private fun forgetThisPhone() {
        Keys.delete()
        prefs.save(prefs.load().copy(deviceId = ""))
        _state.update { it.copy(settings = prefs.load(), devices = null, ownerKeys = null) }
        connect()
    }

    /**
     * Adds an owner key, a passkey: made on this phone ([kind] "passkey") or on the security key ("security-key"),
     * confirmed with a key already registered.
     */
    fun addOwnerKey(kind: String, done: (String?) -> Unit) {
        val front = activity?.get() ?: return done("Open Krewd first")
        val client = api ?: return done("Not connected to Krewd")
        keyJob = scope.launch {
            val error = try {
                _state.update { it.copy(securityStep = "Getting ready…") }
                val n = withContext(Dispatchers.IO) { client.nonce("add-key") }
                val nonce = n.getString("nonce")
                val register = ownerChallenge("register", nonce, "")
                val body = JSONObject().put("nonce", nonce).put("kind", "passkey")
                val onKey = kind == "security-key"
                val rp = n.optStringOrNull("passkey_rp_id") ?: throw java.io.IOException("Passkeys are not set up on the Krewd server")
                val existing = n.optJSONArray("keys").objects().map(OwnerKey::from).mapNotNull { it.credentialId }
                _state.update { it.copy(securityStep = if (onKey) "Register your security key: plug it in or hold it to the back, enter its PIN, touch it" else "Save a passkey for Krewd") }
                val reg = Passkeys.create(front, rp, register, existing, securityKey = onKey)
                body.put("passkey_registration", reg).put("name", if (onKey) "Security key passkey" else "Passkey (${android.os.Build.MODEL})")
                val blob = unb64(reg.getString("attestation_object"))
                // An owner key already registered signs for the new one (its exact registration).
                body.merge(ownerSign(front, n, "add-key", b64(sha256(blob))))
                _state.update { it.copy(securityStep = "Checking with Krewd…") }
                withContext(Dispatchers.IO) { client.addOwnerKey(body) }
                _state.update { it.copy(message = if (onKey) "Security key passkey added: it works in the app and in browsers" else "Passkey added: it can now set up and remove phones") }
                loadSecurity()
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                "Cancelled"
            } catch (e: Exception) {
                e.message ?: "Could not add the key"
            } finally {
                _state.update { it.copy(securityStep = null) }
            }
            done(error)
        }
    }

    /** Removes an owner key, confirmed with an owner key (it may be the same one); phones added with it go too. */
    fun removeOwnerKey(key: OwnerKey, done: (String?) -> Unit) {
        val front = activity?.get() ?: return done("Open Krewd first")
        val client = api ?: return done("Not connected to Krewd")
        keyJob = scope.launch {
            val error = try {
                val n = withContext(Dispatchers.IO) { client.nonce("remove-key") }
                val body = JSONObject().put("nonce", n.getString("nonce")).merge(ownerSign(front, n, "remove-key", key.id))
                val result = withContext(Dispatchers.IO) { client.removeOwnerKey(key.id, body) }
                val gone = result.optJSONArray("phones_removed")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                _state.update { it.copy(message = "${key.name} removed" + if (gone.isNotEmpty()) ", with ${gone.size} phone(s) added with it" else "") }
                if (prefs.load().deviceId in gone) forgetThisPhone() else loadSecurity()
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                "Cancelled"
            } catch (e: Exception) {
                e.message ?: "Could not remove the key"
            } finally {
                _state.update { it.copy(securityStep = null) }
            }
            done(error)
        }
    }

    // the app's own settings on the server

    private fun syncPrefs(client: KrewdApi, fromSnapshot: JSONObject?) {
        val server = fromSnapshot ?: runCatching { client.serverPrefs() }.getOrNull() ?: return
        shareColors(client, server)
        if (server.length() == 0) {
            prefs.syncedValues().forEach { (k, v) -> runCatching { client.setPref(k, v) } }  // first time: this phone's picks
        } else {
            // Prompts saved on this phone before they were kept on the server: hand them over once.
            if (!server.has("saved_prompts") && prefs.hasSavedPrompts()) {
                runCatching { client.setPref("saved_prompts", org.json.JSONArray(prefs.savedPrompts())) }
            }
            prefs.apply(server)
            _state.update {
                it.copy(
                    highQuality = prefs.highQuality(), savedPrompts = prefs.savedPrompts(),
                    swipeToNote = prefs.swipeToNote(), codeWrap = prefs.codeWrap(), filesAsList = prefs.filesAsList(), glassClarity = prefs.glassClarity(), glassEnabled = prefs.glassEnabled(),
                )
            }
        }
    }

    /**
     * This phone's Material You colours (from the wallpaper, light and dark) as the `theme_scheme` pref, so the web
     * app's "Match phone" looks the same. Sent only when they changed; the web reads the roles it knows.
     */
    private fun shareColors(client: KrewdApi, server: JSONObject) {
        fun hex(c: androidx.compose.ui.graphics.Color) = "#%06x".format(c.toArgb() and 0xFFFFFF)
        fun roles(s: androidx.compose.material3.ColorScheme) = JSONObject(linkedMapOf(
            "primary" to hex(s.primary), "on-primary" to hex(s.onPrimary), "primary-container" to hex(s.primaryContainer),
            "on-primary-container" to hex(s.onPrimaryContainer), "secondary" to hex(s.secondary), "on-secondary" to hex(s.onSecondary),
            "secondary-container" to hex(s.secondaryContainer), "on-secondary-container" to hex(s.onSecondaryContainer),
            "tertiary" to hex(s.tertiary), "on-tertiary" to hex(s.onTertiary), "tertiary-container" to hex(s.tertiaryContainer),
            "on-tertiary-container" to hex(s.onTertiaryContainer), "error" to hex(s.error), "on-error" to hex(s.onError),
            "error-container" to hex(s.errorContainer), "on-error-container" to hex(s.onErrorContainer), "surface" to hex(s.surface),
            "on-surface" to hex(s.onSurface), "on-surface-variant" to hex(s.onSurfaceVariant),
            "surface-container-lowest" to hex(s.surfaceContainerLowest), "surface-container-low" to hex(s.surfaceContainerLow),
            "surface-container" to hex(s.surfaceContainer), "surface-container-high" to hex(s.surfaceContainerHigh),
            "surface-container-highest" to hex(s.surfaceContainerHighest), "outline" to hex(s.outline), "outline-variant" to hex(s.outlineVariant),
            "inverse-surface" to hex(s.inverseSurface), "inverse-on-surface" to hex(s.inverseOnSurface), "inverse-primary" to hex(s.inversePrimary),
            "scrim" to hex(s.scrim),
        ) as Map<*, *>)
        try {
            val light = roles(androidx.compose.material3.dynamicLightColorScheme(app))
            val dark = roles(androidx.compose.material3.dynamicDarkColorScheme(app))
            val old = server.optJSONObject("theme_scheme")
            if (old?.optJSONObject("light")?.toString() == light.toString() && old.optJSONObject("dark")?.toString() == dark.toString()) return
            client.setPref("theme_scheme", JSONObject().put("light", light).put("dark", dark))
        } catch (e: Exception) {
            android.util.Log.w("Krewd", "sharing the phone's colours failed", e)
        }
    }

    // sign-in requests

    /** Sends the owner's values for a sign-in request: fingerprint first, then Krewd types them into the page. */
    fun fillSecret(ask: SecretAsk, values: Map<String, String>, done: (String?) -> Unit) {
        val client = api ?: return done("Not connected to Krewd")
        scope.launch {
            val error = try {
                if (!_state.value.settings.paired) throw java.io.IOException("Set this phone up with your security key first (Settings > Security)")
                if (!client.secure) throw java.io.IOException("Not on an encrypted connection")
                val path = "/api/secrets/${ask.id}/fill"
                val text = JSONObject().put("values", JSONObject(values)).toString()
                val header = if (ask.sudo) presence(client, "POST", path, text, "Run as admin (sudo)", "sudo ${ask.command}".take(200))
                else if (ask.command != null) presence(client, "POST", path, text, "Secret for a command", ask.reason.ifBlank { "Krewd hands it to the command once" })
                else presence(client, "POST", path, text, "Sign in on ${ask.site}", ask.reason.ifBlank { "Krewd types it into the page" })
                val result = SecretAsk.from(JSONObject(withContext(Dispatchers.IO) {
                    client.send("POST", path, text, mapOf("X-Krewd-Presence" to header))
                }))
                _state.update { s -> s.copy(secrets = s.secrets.filterNot { it.id == ask.id }) }
                if (result.status == "filled") null else (result.error ?: "Not filled: ${result.status}")
            } catch (e: PresenceCancelled) {
                "Cancelled"
            } catch (e: Exception) {
                e.message ?: "Could not send it"
            }
            done(error)
        }
    }

    // agents' questions

    /** Sends the owner's answer to an agent's question; it goes back to the agent and stays in the chat. */
    fun answerAsk(ask: AgentAsk, text: String, done: (String?) -> Unit) {
        val client = api ?: return done("Not connected to Krewd")
        scope.launch {
            val error = try {
                withContext(Dispatchers.IO) {
                    client.send("POST", "/api/asks/${ask.id}/answer", JSONObject().put("text", text).toString(), emptyMap(), 20_000)
                }
                _state.update { s -> s.copy(asks = s.asks.filterNot { it.id == ask.id }) }
                null
            } catch (e: Exception) {
                e.message ?: "Could not send it"
            }
            done(error)
        }
    }

    /** Answers a location question with this phone's position (read when the owner tapped Share). */
    fun shareLocation(ask: AgentAsk, location: SharedLocation, done: (String?) -> Unit) {
        val client = api ?: return done("Not connected to Krewd")
        scope.launch {
            val error = try {
                withContext(Dispatchers.IO) {
                    client.send("POST", "/api/asks/${ask.id}/answer", JSONObject().put("location", location.toJson()).toString(), emptyMap(), 20_000)
                }
                _state.update { s -> s.copy(asks = s.asks.filterNot { it.id == ask.id }) }
                null
            } catch (e: Exception) {
                e.message ?: "Could not send it"
            }
            done(error)
        }
    }

    /** Allows an agent's phone question on [phoneId] (this phone or another of the owner's with phone control on). */
    fun allowPhone(ask: AgentAsk, phoneId: String, done: (String?) -> Unit) {
        val client = api ?: return done("Not connected to Krewd")
        scope.launch {
            val error = try {
                withContext(Dispatchers.IO) {
                    client.send("POST", "/api/asks/${ask.id}/answer", JSONObject().put("phone", phoneId).toString(), emptyMap(), 20_000)
                }
                _state.update { s -> s.copy(asks = s.asks.filterNot { it.id == ask.id }) }
                null
            } catch (e: Exception) {
                e.message ?: "Could not allow it"
            }
            done(error)
        }
    }

    /** Ends a chat's phone control from the app (Settings, or the chat). */
    fun stopPhone(sessionId: String) = act { client ->
        client.send("POST", "/api/phone/release", JSONObject().put("session_id", sessionId).toString(), emptyMap(), 20_000)
    }

    fun cancelAsk(ask: AgentAsk) = act { client ->
        client.send("POST", "/api/asks/${ask.id}/cancel", "{}", emptyMap(), 20_000)
        _state.update { s -> s.copy(asks = s.asks.filterNot { it.id == ask.id }) }
    }

    fun cancelSecret(ask: SecretAsk) = act { client ->
        client.send("POST", "/api/secrets/${ask.id}/cancel", "{}", emptyMap(), 20_000)
        _state.update { s -> s.copy(secrets = s.secrets.filterNot { it.id == ask.id }) }
    }

    /** Runs [block] with the server's API; a problem shows as a message. */
    private fun act(block: (KrewdApi) -> Unit) { track(block = block) }

    /** [act], for a control that shows a pick until the request is done. Null when there is no server to ask. */
    private fun track(silent: Boolean = false, block: (KrewdApi) -> Unit): Job? {
        val client = api
        if (client == null) {
            if (!silent) _state.update { it.copy(message = "Not connected to Krewd") }
            return null
        }
        return scope.launch(Dispatchers.IO) {
            try {
                block(client)
            } catch (e: Exception) {
                if (!silent) _state.update { it.copy(message = e.message ?: "Request failed") }
                // No answer at all: the connection may be dead too, so check it now instead of at the poll's timeout.
                if (e !is ApiException) kick(Kick.Resume)
            }
        }
    }

    private fun launchMain(block: () -> Unit) {
        scope.launch(Dispatchers.Main) { block() }
    }

    // Last in the class: everything above must be initialised before the loops start.
    init {
        startInputWorker()
        restoreOutbox()
        runOutbox()
        network.start()
        connect()
    }
}

/** What the live-activity notification shows for one running task. */
data class LiveTask(
    val sessionId: String,
    var title: String,
    val engine: String,
    var activity: String,
    var since: Long,
    var waiting: Boolean,
    /** "read", "write" or "think": which face the agent makes on the Krewd tab. */
    var kind: String = "think",
    /** Tool calls in the current turn, for the step count. */
    val toolIds: MutableSet<String> = LinkedHashSet(),
) {
    fun copy(): LiveTask = LiveTask(sessionId, title, engine, activity, since, waiting, kind, LinkedHashSet(toolIds))
}

/** What a running task is doing, for the UI: [kind] is read, write, think or needs. */
data class LiveInfo(val activity: String, val since: Long, val kind: String, val steps: Int)

/** How the owner confirms: the FIDO security key or a phone passkey. */

private fun sha256(data: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-256").digest(data)

private fun b64(data: ByteArray): String = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)

private fun unb64(text: String): ByteArray = android.util.Base64.decode(text, android.util.Base64.DEFAULT)

/** What to do when the server does not take this phone: shown with the reason, in Settings. */
/** The local-network search for the server runs at most this often. */
private const val DISCOVERY_EVERY_MS = 60_000L

/** A network switch often reports "lost" then "available": one check after it settles. */
private const val NETWORK_SETTLE_MS = 300L

const val RECONNECT_HINT = "On the server, run ./master.sh token, copy its krewd://connect link, then tap Paste connect code in Settings > Server."

/**
 * The krewd://connect link in pasted text, or null. A terminal copy can break the link over lines, so line breaks
 * inside it are dropped; a space or any character a link cannot hold (the next prompt, a quote) ends it.
 */
internal fun findConnectLink(text: String): String? {
    val start = text.indexOf("krewd://connect")
    if (start < 0) return null
    val link = StringBuilder()
    for (c in text.substring(start)) {
        when {
            c == '\n' || c == '\r' -> continue
            c.isLetterOrDigit() && c.code < 128 || c in "%&=?:/._~+-" -> link.append(c)
            else -> break
        }
    }
    return link.toString().takeIf { "?" in it }
}

/** What the Undo bar says of a project change just made, and what takes it back. */
class ProjectUndo(val text: String, val undo: (KrewdApi) -> Unit)

/** A card just marked Done or dismissed, while its Undo bar shows; [seq] tells two in a row apart. */
data class NeedUndo(val item: NeedItem, val action: String, val seq: Long)
