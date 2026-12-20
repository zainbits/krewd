package app.krewd.phone

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import app.krewd.KrewdApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Phone control's state, for the app's screens (Settings, the Allow card). */
object PhoneControl {
    /** The phone's link to Krewd is open (the service is on and reached the server). */
    internal val linkedFlow = MutableStateFlow(false)
    val linked: StateFlow<Boolean> = linkedFlow.asStateFlow()

    /** The chat using this phone now, if any: its id and title. */
    internal val grantFlow = MutableStateFlow<Pair<String, String>?>(null)
    val grant: StateFlow<Pair<String, String>?> = grantFlow.asStateFlow()

    internal var service: PhoneControlService? = null

    /** Whether "Krewd phone control" is on in Accessibility settings now (only while a chat uses the phone). */
    fun enabled(context: Context): Boolean {
        val mine = ComponentName(context, PhoneControlService::class.java).flattenToString()
        val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return on.split(':').any { it.equals(mine, ignoreCase = true) }
    }

    /**
     * Whether Krewd may switch its service on by itself: WRITE_SECURE_SETTINGS, which only adb can give
     * (`adb shell pm grant app.krewd android.permission.WRITE_SECURE_SETTINGS`; `./master.sh app` does it when it
     * installs). It stays through updates. Without it the owner flips the switch in Accessibility settings.
     */
    fun canSwitch(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /**
     * Turns the service on after the owner's Allow on this phone (it turns itself off when the chat is done, see
     * [PhoneControlService]). Other services stay as they are. False when Krewd may not ([canSwitch]).
     */
    fun turnOn(context: Context): Boolean {
        if (enabled(context)) {
            poke()
            return true
        }
        if (!canSwitch(context)) return false
        return runCatching {
            val resolver = context.contentResolver
            val mine = ComponentName(context, PhoneControlService::class.java).flattenToString()
            val others = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').filter { it.isNotBlank() && !it.equals(mine, ignoreCase = true) }
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others + mine).joinToString(":"))
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        }.getOrDefault(false)
    }

    /** The pill over the apps while an agent works (off: the Live Update alone). Kept on this phone. */
    private val pillFlow = MutableStateFlow<Boolean?>(null)

    fun pill(context: Context): StateFlow<Boolean?> {
        if (pillFlow.value == null) pillFlow.value = prefs(context).getBoolean("pill", false)
        return pillFlow.asStateFlow()
    }

    fun setPill(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("pill", on).apply()
        pillFlow.value = on
        service?.pillChanged(on)
    }

    internal fun pillOn(context: Context): Boolean = pill(context).value == true

    internal fun prefs(context: Context) = context.getSharedPreferences("phone_control", Context.MODE_PRIVATE)

    /** The system's Accessibility settings, where the owner turns the service on or off. */
    fun settingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Stops the chat using this phone (Settings, the Live Update's or the pill's Stop). */
    fun stop() {
        service?.stopFromPhone()
    }

    /** The app came to the front or the network changed: try the link again now instead of after its back-off. */
    fun poke() {
        service?.link?.poke()
    }
}

/**
 * Krewd phone control: lets an agent use this phone when the owner allows it for a chat (`krewd phone`, see the
 * server's phone.py). The service is on only while a chat uses the phone: payment and banking apps (Google Pay UPI)
 * refuse to work while an accessibility service from outside the Play Store is on. The owner's Allow on this phone
 * turns it on ([PhoneControl.turnOn], or the owner in Accessibility settings), and it turns itself off
 * ([disableSelf]) a few seconds after the grant ends, or [IDLE_OFF_MS] after it came on without one. While on it
 * keeps one link to Krewd ([PhoneLink]) and does nothing on the screen unless that link says a chat has a grant;
 * then a Live Update ([PhoneLive]) shows what it does with Stop, and the pill ([PhoneOverlay]) if the owner wants it. Commands
 * run one at a time: read the screen as text ([ScreenText]), take a screenshot, tap, type, scroll, swipe, press
 * Back/Home/Recents, open an app, wait for a change. Password fields are never read or typed into.
 */
class PhoneControlService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val busy = Mutex()
    internal var link: PhoneLink? = null
        private set
    private var overlay: PhoneOverlay? = null
    private var live: PhoneLive? = null
    @Volatile private var idleSince = SystemClock.elapsedRealtime()
    @Volatile private var refs: List<AccessibilityNodeInfo> = emptyList()
    @Volatile private var names: List<String?> = emptyList()
    @Volatile private var lastChange = 0L
    @Volatile private var grant: PhoneLink.Grant? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        PhoneControl.service = this
        overlay = PhoneOverlay(this) { stopFromPhone() }
        live = PhoneLive(this)
        idleSince = SystemClock.elapsedRealtime()
        val krewd = (application as KrewdApplication).krewd
        link = PhoneLink(
            context = this,
            scope = scope,
            name = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            api = { krewd.apiForPhone(15_000) },
            onGrant = ::granted,
            onRelease = ::released,
            onCommand = ::run,
            onLinked = { on ->
                PhoneControl.linkedFlow.value = on
                if (grant != null) onMain { show(if (on) PhoneOverlay.Doing.Idle else PhoneOverlay.Doing.Reconnecting, false) }
            },
        ).also { it.start() }
        // Off again when no chat uses the phone: soon after a grant ends, or a while after coming on without one.
        scope.launch {
            while (isActive) {
                delay(2_000)
                if (grant == null && SystemClock.elapsedRealtime() - idleSince > IDLE_OFF_MS) {
                    onMain { disableSelf() }
                    break
                }
            }
        }
    }

    /** What the agent does now, on the Live Update and the pill. Main thread. */
    private fun show(what: PhoneOverlay.Doing, busy: Boolean) {
        overlay?.doing(what, busy)
        live?.doing(what)
    }

    internal fun pillChanged(on: Boolean) = onMain {
        val g = grant ?: return@onMain
        if (on) {
            overlay?.show(g.title.ifBlank { "An agent" })
            overlay?.doing(PhoneOverlay.Doing.Idle, false)
        } else {
            overlay?.hide()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastChange = SystemClock.elapsedRealtime()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (PhoneControl.service === this) PhoneControl.service = null
        link?.close()
        link = null
        PhoneControl.linkedFlow.value = false
        PhoneControl.grantFlow.value = null
        overlay?.hide()
        live?.hide()
        scope.cancel()
    }

    private fun granted(g: PhoneLink.Grant) {
        grant = g
        refs = emptyList()
        PhoneControl.grantFlow.value = g.sessionId to g.title
        onMain {
            live?.show(g.sessionId, g.title, g.reason)
            if (PhoneControl.pillOn(this)) {
                overlay?.show(g.title.ifBlank { "An agent" })
                overlay?.doing(PhoneOverlay.Doing.Idle, false)
            }
        }
    }

    private fun released() {
        grant = null
        refs = emptyList()
        PhoneControl.grantFlow.value = null
        idleSince = SystemClock.elapsedRealtime() - IDLE_OFF_MS + RELEASE_OFF_MS
        onMain { overlay?.hide(); live?.hide() }
    }

    /**
     * The owner's Stop: ends it here at once and tells Krewd over the link, or through the app's own connection when
     * the link is down (the service turns off in a moment, so it cannot wait for the link to come back).
     */
    internal fun stopFromPhone() {
        val g = grant
        released()
        link?.stop()
        if (g != null && !PhoneControl.linkedFlow.value) (application as KrewdApplication).krewd.stopPhone(g.sessionId)
    }

    private fun onMain(block: () -> Unit) {
        mainExecutor.execute(block)
    }

    // commands

    private suspend fun run(sessionId: String, op: String, args: JSONObject): JSONObject {
        val g = grant
        if (g == null || g.sessionId != sessionId) return fail("phone control is not on for this chat on the phone")
        return busy.withLock {
            // Krewd's own screen holds the owner's Allow and Share cards: no agent may touch or see it, also blind
            // (a tap by position, typing into what has focus). Back, Home, Recents and open still leave it.
            val touches = op in TOUCHING || (op == "key" && args.optString("key") == "enter")
            if (touches && ScreenText.krewdShown(this@PhoneControlService)) return@withLock fail(ScreenText.KREWD_SHOWN)
            val doing = when (op) {
                "screen", "apps" -> PhoneOverlay.Doing.Reading
                "shot" -> PhoneOverlay.Doing.Shot
                "type" -> PhoneOverlay.Doing.Typing
                "scroll", "swipe" -> PhoneOverlay.Doing.Scrolling
                "open" -> PhoneOverlay.Doing.Opening
                "wait" -> PhoneOverlay.Doing.Waiting
                else -> PhoneOverlay.Doing.Tapping
            }
            withContext(Dispatchers.Main) { show(doing, true) }
            try {
                when (op) {
                    "screen" -> ok(readScreen(args.optBoolean("bounds")).also { refs = it.refs; names = it.names }.text)
                    "shot" -> screenshot()
                    "tap" -> tap(args, long = false)
                    "long" -> tap(args, long = true)
                    "type" -> type(args)
                    "scroll" -> scroll(args)
                    "swipe" -> swipe(args)
                    "key" -> key(args.optString("key"))
                    "open" -> open(args.optString("app"))
                    "apps" -> apps(args.optString("query"))
                    "wait" -> waitForChange(args.optDouble("seconds", 5.0))
                    else -> fail("unknown command $op")
                }
            } catch (e: Exception) {
                fail("the phone could not do it: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                withContext(Dispatchers.Main) { if (grant != null) show(PhoneOverlay.Doing.Idle, false) }
            }
        }
    }

    private fun ok(text: String) = JSONObject().put("ok", true).put("text", text)
    private fun fail(text: String) = JSONObject().put("ok", false).put("text", text)

    /** The element [n] from the last read, still on the screen. */
    private fun element(n: Int): AccessibilityNodeInfo {
        val node = refs.getOrNull(n - 1) ?: throw Problem("there is no element $n: read the screen again (krewd phone screen)")
        if (!node.refresh() || !node.isVisibleToUser) throw Problem("element $n is no longer on the screen: read it again")
        return node
    }

    private class Problem(message: String) : Exception(message)

    private fun describe(n: Int, node: AccessibilityNodeInfo): String {
        val facts = NodeFacts.of(node)
        return "[$n] ${facts.role}" + ((facts.label ?: names.getOrNull(n - 1))?.let { " \"$it\"" } ?: "")
    }

    private suspend fun tap(args: JSONObject, long: Boolean): JSONObject = try {
        if (args.has("ref")) {
            val n = args.getInt("ref")
            val node = element(n)
            val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
            var target: AccessibilityNodeInfo? = node
            var depth = 0
            fun takes(n: AccessibilityNodeInfo) = if (long) n.isLongClickable || n.offers(action) else n.isClickable || n.offers(action)
            while (target != null && depth < 6 && !takes(target)) {
                target = target.parent
                depth++
            }
            // A web page (Chrome, an app's WebView) reports a link's click as done and then ignores it: tap it instead.
            val done = !inWebPage(node) && target?.performAction(action) == true
            if (!done) {
                val r = Rect().also(node::getBoundsInScreen)
                val metrics = resources.displayMetrics
                if (!r.intersect(0, 0, metrics.widthPixels, metrics.heightPixels)) throw Problem("element $n is off the screen: scroll to it first")
                gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), if (long) 700 else 60)
            }
            settle()
            ok("${if (long) "Long-pressed" else "Tapped"} ${describe(n, node)}")
        } else {
            val x = args.getDouble("x").toFloat()
            val y = args.getDouble("y").toFloat()
            gesture(x, y, x, y, if (long) 700 else 60)
            settle()
            ok("${if (long) "Long-pressed" else "Tapped"} at ${x.roundToInt()},${y.roundToInt()}")
        }
    } catch (e: Problem) {
        fail(e.message!!)
    }

    private suspend fun type(args: JSONObject): JSONObject = try {
        var node = if (args.has("ref")) element(args.getInt("ref")) else findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw Problem("no field is focused: give one with --into N")
        val n = if (args.has("ref")) args.getInt("ref") else refs.indexOf(node).takeIf { it >= 0 }?.plus(1)
        if (node.isPassword) throw Problem("that is a password field: ask the owner to type it on the phone")
        if (!node.isEditable) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(350)
            node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: throw Problem("that is not a field you can type into")
            if (node.isPassword) throw Problem("that is a password field: ask the owner to type it on the phone")
        }
        val text = args.optString("text")
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val value = if (args.optBoolean("append")) existing + text else text
        val set = node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) },
        )
        if (!set) throw Problem("the field did not take the text")
        var entered = false
        if (args.optBoolean("enter")) {
            delay(150)
            entered = node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
        }
        settle()
        val where = n?.let { describe(it, node) } ?: "the focused ${NodeFacts.of(node).role.lowercase()}"
        ok("Typed ${text.length} characters into $where" + when {
            !args.optBoolean("enter") -> ""
            entered -> " and pressed the keyboard's action key"
            else -> ", but the field has no action key to press"
        })
    } catch (e: Problem) {
        fail(e.message!!)
    }

    private suspend fun scroll(args: JSONObject): JSONObject = try {
        val direction = args.optString("direction")
        var node: AccessibilityNodeInfo? = if (args.has("ref")) element(args.getInt("ref")) else biggestScrollable()
        var depth = 0
        while (node != null && !node.isScrollable && depth < 8) { node = node.parent; depth++ }
        val target = node ?: throw Problem("nothing on this screen scrolls")
        val action = when (direction) {
            "up" -> AccessibilityAction.ACTION_SCROLL_UP
            "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
            "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
            else -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        val before = layout(target)
        var done = target.performAction(action.id)
        if (!done && direction in setOf("up", "down")) {
            done = target.performAction(if (direction == "down") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        }
        if (done) settle()
        // Some apps (YouTube's feed) answer the scroll action and do not move: then a finger's swipe does it.
        if (!done || layout(target) == before) {
            val r = Rect().also(target::getBoundsInScreen)
            val (dx, dy) = when (direction) { "up" -> 0f to 1f; "down" -> 0f to -1f; "left" -> 1f to 0f; else -> -1f to 0f }
            val cx = r.exactCenterX(); val cy = r.exactCenterY()
            gesture(cx - dx * r.width() * 0.3f, cy - dy * r.height() * 0.3f, cx + dx * r.width() * 0.3f, cy + dy * r.height() * 0.3f, 350)
            settle()
        }
        val moved = layout(target) != before
        ok((if (moved) "Scrolled $direction" else "Nothing moved scrolling $direction (the end of the list?)") +
            (refs.indexOf(target).takeIf { it >= 0 }?.let { " in ${describe(it + 1, target)}" } ?: ""))
    } catch (e: Problem) {
        fail(e.message!!)
    }

    /**
     * Where the things inside a list are and what they say, to tell whether a scroll moved it. Digits are left out, so a
     * playing video's clock or a counter does not count as moving.
     */
    private fun layout(list: AccessibilityNodeInfo): String {
        list.refresh()
        val out = StringBuilder()
        var seen = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (seen >= 60 || depth > 4) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                child.refresh() // fresh bounds, not the cached ones from before the scroll
                if (!child.isVisibleToUser) continue
                seen++
                val r = Rect().also(child::getBoundsInScreen)
                val said = (child.text ?: child.contentDescription)?.toString().orEmpty().filterNot(Char::isDigit).take(40)
                out.append(r.left).append(',').append(r.top).append(':').append(said).append('|')
                walk(child, depth + 1)
            }
        }
        walk(list, 0)
        return out.toString()
    }

    /** Whether [node] is part of a web page (Chrome's pages and apps' WebViews report their root as a WebView). */
    private fun inWebPage(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 60) {
            if (n.className?.toString() == "android.webkit.WebView") return true
            n = n.parent
            depth++
        }
        return false
    }

    /**
     * The screen as text. Right after an app or a chat opens, its window can be there before anything is in it: an empty
     * read is tried again for up to [EMPTY_WAIT_MS] before it is answered.
     */
    private suspend fun readScreen(bounds: Boolean): ScreenRead {
        val until = SystemClock.elapsedRealtime() + EMPTY_WAIT_MS
        var read = ScreenText.read(this, bounds)
        while (read.refs.isEmpty() && !ScreenText.krewdShown(this) && SystemClock.elapsedRealtime() < until) {
            delay(300)
            read = ScreenText.read(this, bounds)
        }
        return read
    }

    private fun biggestScrollable(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || !node.isVisibleToUser) return
            if (node.isScrollable) {
                val r = Rect().also(node::getBoundsInScreen)
                val area = r.width() * r.height()
                if (area > bestArea) { best = node; bestArea = area }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        rootInActiveWindow?.let { walk(it, 0) }
        return best
    }

    private suspend fun swipe(args: JSONObject): JSONObject {
        gesture(args.getDouble("x").toFloat(), args.getDouble("y").toFloat(), args.getDouble("x2").toFloat(), args.getDouble("y2").toFloat(),
            args.optLong("ms", 300).coerceIn(50, 5000))
        settle()
        return ok("Swiped from ${args.getInt("x")},${args.getInt("y")} to ${args.getInt("x2")},${args.getInt("y2")}")
    }

    private suspend fun key(name: String): JSONObject {
        val done = when (name) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "enter" -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityAction.ACTION_IME_ENTER.id) == true
            else -> false
        }
        if (!done) return fail(if (name == "enter") "no focused field took the action key" else "the phone did not do $name")
        settle()
        return ok(when (name) {
            "back" -> "Pressed Back"; "home" -> "Went to the Home screen"; "recents" -> "Opened the recent apps"
            "notifications" -> "Opened the notifications"; else -> "Pressed the keyboard's action key"
        })
    }

    private data class App(val label: String, val pkg: String)

    private fun launcherApps(): List<App> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private suspend fun open(name: String): JSONObject {
        val wanted = name.trim()
        val apps = launcherApps()
        val app = apps.firstOrNull { it.pkg.equals(wanted, ignoreCase = true) }
            ?: apps.firstOrNull { it.label.equals(wanted, ignoreCase = true) }
            ?: apps.filter { it.label.contains(wanted, ignoreCase = true) }.let { found ->
                when {
                    found.size == 1 -> found[0]
                    found.size > 1 -> return fail("\"$wanted\" matches ${found.size} apps: ${found.take(8).joinToString { "${it.label} (${it.pkg})" }}; give the package")
                    else -> null
                }
            }
            ?: return fail("no app called \"$wanted\" on this phone (krewd phone apps lists them)")
        val launch = packageManager.getLaunchIntentForPackage(app.pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return fail("${app.label} cannot be opened from the launcher")
        val before = SystemClock.elapsedRealtime()
        withContext(Dispatchers.Main) { startActivity(launch) }
        withTimeoutOrNull(4000) { while (rootInActiveWindow?.packageName?.toString() != app.pkg) delay(150) }
        if (lastChange > before) settle()
        val front = rootInActiveWindow?.packageName?.toString()
        return if (front == app.pkg) ok("Opened ${app.label} (${app.pkg})")
        else ok("Asked to open ${app.label} (${app.pkg}); the screen shows ${front ?: "something else"} now: read it")
    }

    private fun apps(query: String): JSONObject {
        val all = launcherApps()
        val found = if (query.isBlank()) all else all.filter { it.label.contains(query, true) || it.pkg.contains(query, true) }
        if (found.isEmpty()) return ok("No app matches \"$query\".")
        return ok(found.take(300).joinToString("\n") { "${it.label} — ${it.pkg}" } +
            if (found.size > 300) "\n(${found.size - 300} more: narrow it with words)" else "")
    }

    private suspend fun waitForChange(seconds: Double): JSONObject {
        val start = SystemClock.elapsedRealtime()
        val changed = withTimeoutOrNull((seconds * 1000).toLong().coerceIn(0, 60_000)) {
            while (lastChange <= start) delay(100)
            true
        } == true
        if (changed) settle()
        return ok(if (changed) "The screen changed: read it" else "Nothing changed in ${seconds.roundToInt()} s")
    }

    /** After an action, until the screen has been still for 300 ms (at most 1.5 s), so the next read sees the result. */
    private suspend fun settle() {
        val start = SystemClock.elapsedRealtime()
        delay(120)
        while (SystemClock.elapsedRealtime() - start < 1500 && SystemClock.elapsedRealtime() - lastChange < 300) delay(60)
    }

    private suspend fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
        val metrics = resources.displayMetrics
        fun cx(v: Float) = v.coerceIn(0f, metrics.widthPixels - 1f)
        fun cy(v: Float) = v.coerceIn(0f, metrics.heightPixels - 1f)
        val path = Path().apply { moveTo(cx(x1), cy(y1)); lineTo(cx(x2), cy(y2)) }
        val done = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            overlay?.passTouches(true)
            val sent = dispatchGesture(
                GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, max(1L, ms))).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { done.complete(true) }
                    override fun onCancelled(gestureDescription: GestureDescription?) { done.complete(false) }
                },
                null,
            )
            if (!sent) done.complete(false)
        }
        val ok = withTimeoutOrNull(ms + 3000) { done.await() } ?: false
        withContext(Dispatchers.Main) { overlay?.passTouches(false) }
        if (!ok) throw Problem("the phone did not take the gesture")
    }

    private suspend fun screenshot(): JSONObject {
        withContext(Dispatchers.Main) { overlay?.setHidden(true) }
        delay(140) // the pill leaves the screen before the picture
        try {
            var result = capture()
            if (result is Shot.Again) { delay(1100); result = capture() }
            return when (result) {
                is Shot.Picture -> {
                    withContext(Dispatchers.Main) { overlay?.setHidden(false); overlay?.flash() }
                    JSONObject().put("ok", true).put("text", "").put("image", result.base64)
                }
                is Shot.Failed -> fail(result.why)
                Shot.Again -> fail("the phone allows a screenshot only every second or so: try again")
            }
        } finally {
            withContext(Dispatchers.Main) { overlay?.setHidden(false) }
        }
    }

    private sealed interface Shot {
        class Picture(val base64: String) : Shot
        class Failed(val why: String) : Shot
        data object Again : Shot
    }

    private suspend fun capture(): Shot {
        val done = CompletableDeferred<Shot>()
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                scope.launch { done.complete(runCatching { encode(screenshot) }.getOrElse { Shot.Failed("the picture could not be made: ${it.message}") }) }
            }

            override fun onFailure(errorCode: Int) {
                done.complete(
                    when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> Shot.Again
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> Shot.Failed("this screen does not allow screenshots (a secure app or field); read it as text instead")
                        else -> Shot.Failed("the phone could not take a screenshot (error $errorCode)")
                    },
                )
            }
        })
        return withTimeoutOrNull(8000) { done.await() } ?: Shot.Failed("the screenshot took too long")
    }

    /** The screenshot as a JPEG in base64, its longer side at most [MAX_SIDE]. */
    private fun encode(screenshot: ScreenshotResult): Shot {
        val buffer = screenshot.hardwareBuffer
        val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
        buffer.close()
        val bitmap = hardware?.copy(Bitmap.Config.ARGB_8888, false) ?: return Shot.Failed("the picture could not be read")
        hardware.recycle()
        val scale = MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height)
        val sized = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true) else bitmap
        val out = ByteArrayOutputStream()
        sized.compress(Bitmap.CompressFormat.JPEG, 82, out)
        if (sized !== bitmap) sized.recycle()
        bitmap.recycle()
        return Shot.Picture(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    companion object {
        /** Coming on without a grant (the owner switched it on by hand, or the grant ended while it was off): off after this. */
        private const val IDLE_OFF_MS = 120_000L

        /** After a grant ends: off this soon (time for Stop to reach Krewd). */
        private const val RELEASE_OFF_MS = 3_000L

        /** Commands that touch, type into or picture the screen: refused while Krewd itself is on it. */
        private val TOUCHING = setOf("tap", "long", "type", "scroll", "swipe", "shot")

        /** An empty screen read is tried again for this long (see readScreen). */
        private const val EMPTY_WAIT_MS = 3_000L

        /** A screenshot's longer side at most (a 1080 x 2400 screen becomes 720 x 1600): readable, and small to send. */
        private const val MAX_SIDE = 1600
    }
}
