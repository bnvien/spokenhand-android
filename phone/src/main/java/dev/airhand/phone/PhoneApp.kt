package dev.airhand.phone

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.airhand.screenAvailable
import java.util.concurrent.Executors

/** Personal memory's Setup card, Manage memory page and switch. */
internal const val MEMORY_SHOWN = true

internal class PhoneApp : Application() {
    val vault by lazy { DeviceKey(this) }
    /** The open voice call, if any. See [OpenCall]. */
    val call by lazy {
        val wake = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "airhand:call").apply { setReferenceCounted(false) }
        OpenCall(service = { on -> if (on) CallService.start(this) else CallService.stop(this) },
            // The limit is only a net: every end of a call releases it.
            awake = { on -> if (on) wake.acquire(SessionCap.most(sessionCapMinutes)) else if (wake.isHeld) wake.release() },
            read = { slot, use -> DeviceKey(this, slot).unseal(use) },
            background = { work -> kotlin.concurrent.thread(isDaemon = true, name = "airhand-call-keys") { work() } }, ready = ::renewed)
    }
    /** The same for a typed message that is being answered: its keys, a wake lock and [TypingService], and nothing afterwards. */
    val typing by lazy {
        val wake = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "airhand:typing").apply { setReferenceCounted(false) }
        OpenCall(service = { on -> if (on) TypingService.start(this) else TypingService.stop(this) },
            awake = { on -> if (on) wake.acquire(TYPING_MS) else if (wake.isHeld) wake.release() },
            read = { slot, use -> DeviceKey(this, slot).unseal(use) },
            background = { work -> kotlin.concurrent.thread(isDaemon = true, name = "airhand-typing-keys") { work() } }, ready = ::renewed)
    }
    /** What the summary of an ended call needs on a locked phone. */
    val summaryKey by lazy {
        val wake = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "airhand:summary").apply { setReferenceCounted(false) }
        SummaryKey { on -> if (on) wake.acquire(SUMMARY_MS) else if (wake.isHeld) wake.release() }
    }
    /** A call is over: it is saved and summed up, and the credential lent for that goes behind it. */
    fun callEnded(transcript: SessionTranscript, seconds: Long) {
        conversations.ended(transcript, seconds)
        summaryWorker.execute(summaryKey::done)
    }
    /** The sign-in to the subscription can't be renewed once the phone is locked, so one that ends soon is renewed now. */
    private fun renewed(slot: KeySlot) {
        if (slot == KeySlot.CHATGPT) runCatching { subscription.plan.authorize(AccessWindow(android.os.SystemClock::elapsedRealtime, ::screenOn), ChatGpt.CALL_MS) {} }
    }
    fun screenOn() = screenAvailable()
    /** Prepares the next call's line. Null while that is switched off or the accessibility service is not running. */
    @Volatile var instant: InstantPhone? = null
    /** The key an open call or a typed message holds. */
    fun lend(slot: KeySlot, use: (ByteArray) -> Unit) = call.key(slot, use) || typing.key(slot, use)
    /** The screen can be used, or a call is open and goes on without it. Only for what needs no screen. */
    fun reachable() = screenAvailable() || call.open
    val model by lazy { OpenAI(vault, NextNetwork.of(this), DeviceKey(this, KeySlot.ANTHROPIC), DeviceKey(this, KeySlot.GOOGLE), subscription.plan, ::googleRefused) }
    @Volatile private var googleTold = false
    /** Said once, until there is another key. */
    @Synchronized private fun googleRefused(words: String) { if (!googleTold) { googleTold = true; tell(words) } }
    fun keyChanged(slot: KeySlot) {
        // The copies first: what asks again after its connection was closed must not find the old key.
        typing.changed(slot)
        call.changed(slot)
        summaryKey.changed(slot)
        // Renewed: what is open on it stays good.
        if (slot == KeySlot.CHATGPT && providerReady(slot)) return
        FasterPlanner.keyChanged(slot)
        desk.keyChanged(slot)
        when (slot) {
            // A line prepared with the key before is not used any more.
            KeySlot.OPENAI -> instant?.lines?.changed()
            KeySlot.GOOGLE -> googleTold = false
            KeySlot.ANTHROPIC, KeySlot.CHATGPT -> Unit
        }
        if (slot == KeySlot.CHATGPT) subscription.tell()
    }
    /** A live session's conversation, kept across sessions started soon after each other. See [SessionThread]. */
    @Volatile var thread = watched(SessionThread())
        private set
    /** The rolling conversation summary, one background worker. */
    private val summaryWorker = Executors.newSingleThreadExecutor()
    private val conversationSummary by lazy {
        ConversationSummary(call = { fold ->
            model.summarise(fold, AccessWindow(android.os.SystemClock::elapsedRealtime) { reachable() && fold.stands() })
        }, background = { job -> summaryWorker.execute(job) })
    }
    private fun watched(fresh: SessionThread) = fresh.also { t ->
        t.transcript.saves = { rememberConversations }
        t.transcript.grew = { conversationSummary.maybe(t.transcript); conversations.grew(t.transcript) }
        t.transcript.retracted = { conversations.retracted(t.transcript.snapshots()) }
    }
    private val phoneLock by lazy { DeviceLock(this) }
    /** Remembered conversations: saved on this phone, searched only when the planner asks. */
    val conversations: ConversationArchive by lazy {
        ConversationArchive(SqliteArchiveStore.opener(this), enabled = { rememberConversations },
            summarise = { fold ->
                // A lock doesn't end it. Made private, deleted or no longer saved does.
                PhoneService.testSummary?.invoke(fold) ?: model.summarise(fold, AccessWindow(android.os.SystemClock::elapsedRealtime) { fold.stands() }, summaryKey)
            }, background = { job -> summaryWorker.execute(job) },
            erase = { SqliteArchiveStore.erase(SqliteArchiveStore.folder(this)).also { io.execute { runCatching { chat.sweepPhotos() }; runCatching { desk.emptied() } } } },
            // A deleted conversation is gone. When it is a session the planner still carries,
            // the conversation is replaced, as every way of forgetting does (never a partial scrub); its other sessions
            // stay saved and can be recalled.
            deleted = { key -> if (thread.transcript.carries(key)) resetConversation(NewConversation.STARTED) },
            lock = phoneLock, retractions = RetractionFile(SqliteArchiveStore.folder(this)),
            live = { thread.transcript }, changed = { chat.changed() })
    }
    private val chatFolder by lazy { java.io.File(noBackupFilesDir, "chat") }
    private val chatPair by lazy { DevicePair(this, chatFolder) }
    val fileDesk by lazy { FileDesk(this, ChatFiles(java.io.File(chatFolder, "files"), DeviceSealer.chatFiles(this))) }
    val chatPhotos by lazy { ChatPhotos(java.io.File(chatFolder, "photos"), DeviceSealer.chatPhotos(this), chatPair.seal) }
    internal val chatOutbox by lazy { ChatOutbox(java.io.File(chatFolder, "outbox"), chatPair.seal) }
    /** The chat, the app's first page. */
    val chat: ChatStore by lazy {
        ChatStore(conversations, chatOutbox, chatPhotos,
            live = { if (call.open) thread.transcript.storeKey() else null }, files = fileDesk.files, erased = { ChatPictures.forgetLent(this, it) })
    }
    val desk by lazy { ChatDesk(this) }
    /** Setup › Export and import. */
    val data by lazy { DataDesk(this) }
    /** The chat page there is, and what stood in its message bar when a call took its place: in the memory only, until the chat opens
     * again. Main thread. */
    var chatPage: java.lang.ref.WeakReference<ChatActivity>? = null
    var draft: ChatActivity.Draft? = null
    /** The chat is what the owner is looking at. */
    @Volatile var chatInFront = false
    /** A call was opened or has ended, or Android has bound or left the service. From any thread; the chat in front shows it at once. */
    @Volatile var callChanged: () -> Unit = {}

    /** "Put this in the chat", said in a call. True once it is sealed on the disk, on a locked phone too. */
    fun putInChat(text: String, private: Boolean = false): Boolean {
        val item = ChatItem(ChatItem.fresh(), System.currentTimeMillis(), ChatItem.Kind.FROM_CALL, text, private = private)
        if (!chat.add(item)) return false
        // Both know it from here on. A long one is known by its beginning and kept whole beside it.
        thread.transcript.chat(item.key, owner = false, SessionThread.clip(text, 1_200), full = text.takeIf { it.length > 1_200 }, private = private)
        return true
    }
    /** The same for found pictures. Null once they are there, else what to say. Without room for them their sentence is still written. */
    fun putPictures(text: String, found: List<ShownPicture>): String? {
        val (kept, full) = keep(found)
        val item = ChatItem(ChatItem.fresh(), System.currentTimeMillis(), ChatItem.Kind.FROM_CALL, if (full) "$text\n\n${ChatPhotos.NO_ROOM}" else text, pictures = kept)
        if (!chat.add(item)) { kept.forEach { chatPhotos.remove(it.photo) }; return AgentLoop.NOT_IN_CHAT }
        thread.transcript.chat(item.key, owner = false, item.told)
        return if (kept.isEmpty()) ChatPhotos.NO_ROOM else null
    }

    /** The page with the drawing on it, as a photo of the chat: on this phone only, and no researcher is told of it. Null once it is there, else what to say. */
    internal fun putDrawing(picture: ByteArray): String? {
        val photo = try { chatPhotos.add(picture, ChatPhotos.DRAWING_BYTES) } catch (_: ChatPhotos.Full) { return ChatPhotos.NO_ROOM } catch (_: Exception) { return AgentLoop.NOT_IN_CHAT }
        val item = ChatItem(ChatItem.fresh(), System.currentTimeMillis(), ChatItem.Kind.FROM_CALL, "", photo = photo, private = true)
        if (!chat.add(item)) { chatPhotos.remove(photo); return AgentLoop.NOT_IN_CHAT }
        thread.transcript.chat(item.key, owner = false, "[a picture of the page with the drawing]", private = true)
        return null
    }

    /** Seals the pictures. True: not all of them had room, or one could not be stored. */
    fun keep(found: List<ShownPicture>): Pair<List<ChatItem.Picture>, Boolean> {
        val kept = found.mapNotNull { p -> runCatching { ChatItem.Picture(chatPhotos.add(p.bytes), p.page.toString(), p.caption, p.width, p.height) }.getOrNull() }
        return kept to (kept.size < found.size)
    }

    private val webPictures by lazy {
        WebPictures(WebFetch({ java.net.InetAddress.getAllByName(it).toList() }, { url, picture, ms, began -> (PhoneService.testDial ?: WebFetch.android).open(url, picture, ms, began) },
            android.os.SystemClock::elapsedRealtime), ChatPictures::anew, ChatPictures::sheet, android.os.SystemClock::elapsedRealtime) { TimingLog.i("AirhandTiming", it) }
    }

    /** One question to a researcher. Of a search for pictures, what it found is loaded too. */
    internal fun lookUp(step: Act.Lookup, permit: AccessWindow, progress: (String) -> Unit, picture: ResearchPicture.Attachment?,
                        conversation: String?, firstLine: ((String) -> Unit)? = null): WebEvidence? {
        val test = PhoneService.testSearch
        val found = if (test != null) test(step, permit, picture) else model.search(step, permit, progress, picture, conversation, firstLine)
        return if (step !is Act.FindPictures || found == null) found else found.copy(album = webPictures.album(found.pictures, found.pages, permit))
    }
    /** Closes remembered conversations when the phone locks. Its own thread: the summary worker can be in a long call. */
    private val lockWorker = Executors.newSingleThreadScheduledExecutor()
    private val lockWatch = LockWatch({ lockWorker.execute(it) },
        { ms, look -> lockWorker.schedule(look, ms, java.util.concurrent.TimeUnit.MILLISECONDS) },
        again = { phoneLock.locked() && getSystemService(android.os.PowerManager::class.java).isInteractive && (conversations.waits() || chat.waits()) }) {
        conversations.lockChanged()
        chat.collect()
    }
    /** Owner's switch on the Memory page. On by default for a fresh install and an upgrade. */
    var rememberConversations: Boolean
        get() = preferences.getBoolean("remember_conversations", true)
        set(value) { preferences.edit().putBoolean("remember_conversations", value).apply() }
    /** Set by the screen service while it runs: it ends the live session and starts a fresh one, showing the notice. */
    @Volatile var conversationReset: (String) -> Unit = {}

    /**
     * Start over, forgetting anything in Memory and Delete all recordings: the conversation is replaced, never
     * cleared field by field. The screen service stops the running request, ends the live session and opens a new one.
     */
    /** [keep] false: a forget or Delete all recordings, where the last unsaved part is not saved either. */
    fun resetConversation(notice: String = NewConversation.STARTED, keep: Boolean = true) {
        val old = thread
        if (keep && old.transcript.size() > 0) conversations.now(old.transcript.snapshot())
        thread = watched(SessionThread())
        if (!keep) conversations.discard(old.transcript.storeKey())
        // A request being stopped may still hold the old one: it reads nothing more from it.
        old.clear()
        conversationReset(notice)
    }
    /** How the last general request ended. */
    @Volatile var lastAgent: AgentResult? = null
    private val preferences by lazy { getSharedPreferences("options", MODE_PRIVATE) }
    /** Keys of typed messages without an answer yet, so that a crash in between is told and not forgotten. Off the main thread. */
    var unanswered: Set<String>
        get() = preferences.getStringSet("chat_unanswered", null).orEmpty().toSet()
        @Synchronized set(value) { preferences.edit().putStringSet("chat_unanswered", value).commit() }
    /** The owner answered Android's question about notifications. */
    var askedForNotices: Boolean
        get() = preferences.getBoolean("asked_notices", false)
        set(value) { preferences.edit().putBoolean("asked_notices", value).apply() }
    /** Setup's "Let OpenAI see the screen while it works". Off until the person turns it on. */
    var shareScreen: Boolean
        get() = preferences.getBoolean("share_screen", false)
        set(value) { preferences.edit().putBoolean("share_screen", value).apply() }

    // A legacy panel selection must not bypass live setup on upgrade. Keep the debug probe override.
    var engineChoice: String?
        get() = when (val id = preferences.getString("engine_choice", Engines.FIRST_TRY)) {
            "panel" -> Engines.FIRST_TRY
            PANEL -> if (BuildConfig.DEBUG) null else Engines.FIRST_TRY
            else -> id?.let(Engines::stored)
        }
        set(value) { preferences.edit().putString("engine_choice", value ?: PANEL).apply() }

    /** Whatever an earlier version stored, a call starts with a voice model there is. */
    var voiceModel: String
        get() = VoiceAgents.stored(preferences.getString("voice_model", null))
        set(value) { preferences.edit().putString("voice_model", value).apply() }

    fun voiceFor(model: String) = VoiceAgents.storedVoice(model, preferences.getString("voice_$model", null))

    fun setVoice(model: String, voice: String) {
        require(model in VoiceAgents.ids && voice in VoiceAgents.voices(model))
        preferences.edit().putString("voice_$model", voice).apply()
        instant?.lines?.changed()
    }

    /** Setup's planner for live sessions, any of [Engines.planners]. Null keeps the live choice's own. */
    var plannerChoice: String?
        get() = Engines.storedPlanner(preferences.getString("engine_planner", null))
        set(value) { preferences.edit().putString("engine_planner", value).apply() }

    /** AI Models › Researcher and Helper. Each model keeps the speed that was chosen for it. */
    internal fun chosen(job: Job) = job.choice(preferences.getString("${job.key}_model", null)) { preferences.getString("${job.key}_speed_${it.id}", null) }
    /** From the next question on. */
    internal fun choose(job: Job, model: SearchModel, speed: ServiceTier? = null) {
        require(model in job.models && (speed == null || speed in model.speeds))
        preferences.edit().putString("${job.key}_model", model.id).apply { if (speed != null) putString("${job.key}_speed_${model.id}", speed.wire) }.apply()
        loadModels()
    }
    internal var researcherEffort: String
        get() = preferences.getString("researcher_effort", null)?.takeIf { it in ResearchSettings.efforts } ?: ResearchSettings.DEFAULT_EFFORT
        set(value) {
            preferences.edit().putString("researcher_effort", value).apply()
            loadModels()
        }
    private fun loadModels() = ResearchSettings.use(ChatGpt.running(chosen(Job.RESEARCHER)), ChatGpt.running(chosen(Job.HELPER)), researcherEffort)
    /** The owner's ChatGPT subscription. */
    val subscription by lazy { ChatGptDesk(this) }
    /** AI Models › API key or subscription: what OpenAI's planner, researcher and helper run on. The key is where everybody starts, and only the owner changes it. */
    var onSubscription: Boolean
        get() = preferences.getBoolean("openai_on_subscription", false)
        set(value) {
            preferences.edit().putBoolean("openai_on_subscription", value).remove("subscription_limit").apply()
            ChatGpt.on = value
            loadModels()
            subscription.tell()
        }
    /** The subscription's limit was met, and no request has worked on it since. */
    val limitReached get() = onSubscription && preferences.getBoolean("subscription_limit", false)
    private fun limit(met: Boolean) {
        if (met == limitReached) return
        preferences.edit().putBoolean("subscription_limit", met).apply()
        subscription.tell()
    }
    /** AI Models › Decision model. Not changed during a call. */
    internal var quickModel: QuickModel
        get() = QuickModel.stored(preferences.getString("quick_model", null))
        set(value) { preferences.edit().putString("quick_model", value.id).apply() }
    /** The keys a call or a typed message can need. */
    internal fun slots(brain: String?) = setOfNotNull(KeySlot.OPENAI, LineProfile.find(brain)?.let(ChatGpt::running)?.provider?.slot, ResearchSettings.researcher.model.slot, ResearchSettings.helper.model.slot, quickModel.slot)

    /** AI Models › GPT Live eagerness: "low" (default), "medium" or "high". Next call. */
    var liveEagerness: String
        get() = preferences.getString("live_eagerness", "low").takeIf { it in LIVE_EAGERNESS_LEVELS } ?: "low"
        set(value) { if (value in LIVE_EAGERNESS_LEVELS) { preferences.edit().putString("live_eagerness", value).apply(); instant?.lines?.changed() } }

    /** Setup › Calls › Call length, any whole number of minutes. Next call. */
    var sessionCapMinutes: Int
        get() = SessionCap.minutes(preferences.getInt("session_cap_minutes", SessionCap.DEFAULT_MINUTES))
        set(value) { preferences.edit().putInt("session_cap_minutes", SessionCap.minutes(value)).apply() }

    /** Setup › planner effort, Low (default) or Medium. */
    var plannerMedium: Boolean
        get() = preferences.getBoolean("planner_medium", false)
        set(value) { preferences.edit().putBoolean("planner_medium", value).apply(); PlannerLine.medium = value }

    /** Setup › Skills: which go to the planner ahead. From the next call and message. */
    internal fun loadSkills() = Skills.load(preferences.getStringSet("skills_sent", null).orEmpty().toSet()) { preferences.edit().putStringSet("skills_sent", it).apply() }

    /** The live configuration in use: the saved choice with the planner from Setup. Null when none is chosen. */
    fun liveChoice(): EngineChoice? = engineChoice?.let { id -> runCatching { Engines.choice(id, plannerChoice) }.getOrNull() }

    /** Setup › Calls › Assistant's name: what the owner calls the assistant, empty for the app's name. From the next call and message. */
    var assistantName: String
        get() = OwnName.given
        set(value) { OwnName.given = value; preferences.edit().putString("assistant_name", OwnName.given).apply(); instant?.lines?.changed() }

    /** On by default. */
    var hideOrbAfterCall: Boolean
        get() = preferences.getBoolean("hide_orb_after_call", true)
        set(value) { preferences.edit().putBoolean("hide_orb_after_call", value).apply() }

    /** Setup › Calls › show the microphone button beside the live icon. Off by default. */
    var showMuteButton: Boolean
        get() = preferences.getBoolean("show_mute_button", false)
        set(value) { preferences.edit().putBoolean("show_mute_button", value).apply() }

    /** Setup › Calls › show the camera button in a GPT Live 1.2 call. On by default. Hiding it
     * turns the camera off. */
    var showCameraButton: Boolean
        get() = preferences.getBoolean("show_camera_button", true)
        set(value) {
            preferences.edit().putBoolean("show_camera_button", value).apply()
            PhoneService.active?.cameraSetting()
        }

    /** Where the owner dragged the small camera picture, one place for the folded and one for
     * the unfolded screen. Null until the first drag: under the icon. */
    fun cameraPlace(unfolded: Boolean): LivePlacement.Share? {
        val key = cameraPlaceKey(unfolded)
        if (!preferences.contains(key + "_x") || !preferences.contains(key + "_y")) return null
        return LivePlacement.Share(preferences.getFloat(key + "_x", 0f), preferences.getFloat(key + "_y", 0f))
    }
    fun keepCameraPlace(unfolded: Boolean, place: LivePlacement.Share?) {
        val key = cameraPlaceKey(unfolded)
        preferences.edit().apply {
            if (place == null) remove(key + "_x").remove(key + "_y") else putFloat(key + "_x", place.x).putFloat(key + "_y", place.y)
        }.apply()
    }
    private fun cameraPlaceKey(unfolded: Boolean) = if (unfolded) "camera_place_unfolded" else "camera_place_folded"

    /** Setup › Calls › Spoken answers, stored the other way round; the words still show on screen. Off by default. */
    var muteVoice: Boolean
        get() = preferences.getBoolean("mute_voice", false)
        set(value) { preferences.edit().putBoolean("mute_voice", value).apply() }

    /** Setup › Calls › Captions, the owner's own choice. On by default. */
    var captions: Boolean
        get() = preferences.getBoolean("captions", true)
        set(value) { preferences.edit().putBoolean("captions", value).apply() }
    /** Without spoken answers the words always show: they are the only answer then. */
    val showsCaptions get() = captions || muteVoice

    /** Setup › Calls › Progress updates. Next task. */
    var taskUpdates: UpdateLevel
        get() = UpdateLevel.stored(preferences.getString("task_updates", null))
        set(value) { preferences.edit().putString("task_updates", value.name).apply() }

    /** Private capture is on by default. Turning it off revokes pending copies as well. */
    var recordSessions: Boolean
        get() = preferences.getBoolean("record_sessions", true)
        set(value) {
            preferences.edit().putBoolean("record_sessions", value).apply()
            if (!value) recorder.stopCapture()
        }

    val diagnosticCopies by lazy {
        val key = "diagnostic_copies_until"
        val saved = if (preferences.contains(key)) preferences.getLong(key, 0L) else null
        val times = listOf("diagnostic_files_since", "diagnostic_files_until", "diagnostic_files_earlier")
        val before = "diagnostic_files_past"
        val keep = if (times.all(preferences::contains)) times.map { preferences.getLong(it, 0L) }
            .let { DiagnosticCopies.Keep(it[0], it[1], it[2], DiagnosticCopies.read(preferences.getString(before, null).orEmpty())) } else null
        DiagnosticCopies(System::currentTimeMillis, saved, keep, {
            preferences.edit().putLong(times[0], it.since).putLong(times[1], it.until).putLong(times[2], it.earlier).putString(before, DiagnosticCopies.write(it.past)).apply()
        }) { until ->
            preferences.edit().putLong(key, until).apply()
        }
    }

    /** Private files are sealed outside backup. Downloads require a current, separate choice. */
    val recorder by lazy {
        SessionRecorder(java.io.File(noBackupFilesDir, "recordings"), KeystoreRecordSeal(), { recordSessions },
            BuildConfig.VERSION_NAME).also {
            it.copies = diagnosticCopies
            it.mirror = exports
            it.savedNames = { personalMemory.list().flatMap { f -> listOfNotNull(f.value.takeIf { f.person != null }, f.person?.name, f.person?.number) } }
        }
    }
    val exports by lazy { DownloadShelf(this) }

    /** Setup › Skills › App maps: the maps the owner had made or that grew from use, and what the last runs have to tell. */
    internal val maps by lazy { AppMapBook(java.io.File(noBackupFilesDir, "app-maps.bin"), DeviceSealer.appMaps(this)) }

    var rememberFacts: Boolean
        get() = MEMORY_SHOWN && preferences.getBoolean("personal_memory", true)
        set(value) {
            if (rememberFacts == value) return
            preferences.edit().putBoolean("personal_memory", value).apply()
            instant?.lines?.changed()
            resetConversation(if (value) "Memory is on." else "Memory is off.")
        }
    val personalMemory: PersonalMemory by lazy {
        memoryBook(this) { rememberFacts }.also { book ->
            book.changed = { instant?.lines?.changed() }
            // Forgetting anything, one fact or everything, clears the whole live conversation, as start over does.
            book.forgotten = { _ -> resetConversation(MemoryConversation.RESTARTED, keep = false) }
            book.cleared = { count -> resetConversation(MemoryConversation.cleared(count), keep = false) }
        }
    }

    /** One of this app's own pages is in front. */
    @Volatile var setupShowing = false
        private set

    private var setupPages = 0
    private fun ownPage(activity: Activity) = activity is ChatActivity || activity is SettingsActivity || activity is MemoryActivity ||
        activity is ConversationsActivity || activity is AttachmentsActivity || activity is SkillsActivity || activity is InstructionsActivity || activity is ShortcutsActivity || activity is MapAppActivity || activity is DataActivity
    private var page: java.lang.ref.WeakReference<Activity>? = null
    /** The call to open once none of Airhand's own pages is in front: the floating icon cannot start one over them. */
    private var callAfter: PhoneService? = null

    /** The chat's phone button, and a power hold while one of these pages is open: they close and the call opens. */
    fun leaveForCall(service: PhoneService): Boolean {
        val open = page?.get()?.takeIf { setupPages > 0 && !it.isFinishing } ?: return false
        callAfter = service
        // The chat can also lie under the page in front.
        chatPage?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { draft = it.leave() }
        open.finishAffinity()
        return true
    }

    override fun onCreate() {
        super.onCreate()
        // [FileReader]'s process has no rights and needs nothing of the app.
        if (android.os.Process.isIsolated()) return
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { recorder.crashed() }
            before?.uncaughtException(thread, e)
        }
        OldRoutes.wipe(this, preferences)
        Shortcuts.load(preferences)
        OwnName.given = preferences.getString("assistant_name", "").orEmpty()
        ThisPhone.line = ThisPhone.read(this)
        loadSkills()
        AppMaps.shelf = { maps.shelf() }
        PlannerLine.medium = plannerMedium
        ChatGpt.on = onSubscription
        ChatGpt.limit = ::limit
        loadModels()
        lockWatch.start(this)
        // Exports are for one plug-in: a day later the app deletes them.
        io.execute {
            // What requests cost was counted here until 4.16.5.
            if (getDatabasePath("estimates.db").exists()) deleteDatabase("estimates.db")
            // The first read removes a photo that a crash left without its item.
            runCatching { personalMemory.list() }
            maps.shelf()
            // Before anything has to be sealed on a locked phone.
            runCatching { chatPair.prepare() }.onFailure { android.util.Log.w("AirhandMemory", "Chat keys not ready reason=${it.javaClass.simpleName}") }
            runCatching { chat.collect() }
            runCatching { chat.sweepPhotos() }
            runCatching { ChatPictures.sweep(this) }
            runCatching { fileDesk.sweep() }
            runCatching { data.tidy() }
            recorder.sweep(exports)
            val cleared = "step_pictures_cleared"
            if (!preferences.contains(cleared) && recorder.clearShownPictures(exports)) preferences.edit().putBoolean(cleared, true).apply()
            ExportCleanup.schedule(this)
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                OwnPages.started(activity)
                if (ownPage(activity)) {
                    page = java.lang.ref.WeakReference(activity)
                    setupPages++
                    setupVisibility(true)
                }
            }
            override fun onActivityStopped(activity: Activity) {
                OwnPages.stopped(activity)
                if (ownPage(activity)) {
                    setupPages--
                    setupVisibility(setupPages > 0)
                    if (setupPages == 0) callAfter?.let { service ->
                        callAfter = null
                        if (service === PhoneService.active && service.floating.enabled && liveIssue() == null) service.floating.startLive()
                    }
                }
            }
            override fun onActivityPreCreated(activity: Activity, state: Bundle?) = OwnPages.created(activity)
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityDestroyed(activity: Activity) = OwnPages.destroyed(activity)
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
    }

    /** See [PhoneService.tell]. Without the service there is no overlay, only a toast. */
    fun tell(words: String) {
        PhoneService.active?.let { return it.tell(words) }
        if (screenAvailable()) IconMessageWindow.toast(this, words)
    }

    private fun setupVisibility(show: Boolean) {
        setupShowing = show
        PhoneService.active?.floating?.refresh()
    }

    private var speaker: OutcomeSpeech? = null
    val speech get() = speaker ?: OutcomeSpeech(this).also { speaker = it }
    var spoken: Boolean
        get() = preferences.getBoolean("spoken", false)
        set(value) {
            preferences.edit().putBoolean("spoken", value).apply()
            if (!value) {
                speaker?.close()
                speaker = null
            }
        }

    /** Results are spoken only when the owner asked for it and no screen reader is reading the same words. */
    val speaksAloud: Boolean get() = Aloud.speak(spoken,
        getSystemService(android.view.accessibility.AccessibilityManager::class.java)?.isTouchExplorationEnabled == true)

    fun say(kind: FeedbackKind) {
        if (speaksAloud) speech.speak(kind)
    }

    /** A finished request's result: a confirmed answer in its own words, else its fixed phrase. */
    fun say(result: AgentResult) {
        if (!speaksAloud) return
        val words = result.spoken.takeIf { result.state == AgentState.FINISH }?.let(SpokenAnswer::words)
        if (words != null) speech.speakAnswer(words) else speech.speak(result.feedback)
    }

    fun beQuiet() { speaker?.stop() }

    private companion object {
        const val PANEL = "probe-panel"
        /** Only a net: the end of the last answer releases the wake lock. */
        const val TYPING_MS = 15 * 60_000L
        /** Only a net: a long call's summary takes a few requests of at most 25 s. */
        private const val SUMMARY_MS = 3 * 60_000L
    }
    val io = Executors.newSingleThreadExecutor()
}

/**
 * TalkBack already reads each result from the pill's live region. Airhand's own voice on top of it would say the same
 * words twice at once, so it stays quiet while a screen reader explores by touch, whatever "Spoken answers" says.
 */
internal object Aloud {
    fun speak(setting: Boolean, screenReader: Boolean) = setting && !screenReader
}

/** GPT Live 1.2 speech eagerness choices, in menu order. */
internal val LIVE_EAGERNESS_LEVELS = listOf("low", "medium", "high")