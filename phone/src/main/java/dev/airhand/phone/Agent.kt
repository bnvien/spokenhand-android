package dev.airhand.phone

/**
 * The contract between the general agent's parts. AgentLoop asks a Brain for one decision at a time
 * and a Hands to carry it out on the visible, unlocked screen. Keep this file free of Android types.
 */

/** One thing a person could see or use. [ref] is valid only for the ScreenView that contains it. */
internal data class ScreenItem(
    val ref: Int, val role: String, val text: String = "", val hint: String = "",
    val tappable: Boolean = false, val editable: Boolean = false, val scrollable: Boolean = false,
    val checked: Boolean? = null, val selected: Boolean = false, val enabled: Boolean = true,
    /** Left, top, right, bottom as thousandths of the screen. */
    val area: List<Int> = emptyList(),
    /** The control's resource name after the slash. May be empty. */
    val id: String = "",
    /** A password, PIN, one-time-code or payment-card field, decided from the field itself. Its value is never included. */
    val secret: Boolean = false,
    /** A field's text was longer than the 2,000 characters shown. */
    val truncated: Boolean = false,
    /** A scrolling list with an entry cut at its edge or past it, so there is more to scroll to. */
    val more: Boolean = false,
    /** Local review only. The planner and recording keep the short display label. */
    val rowInfo: RowInfo? = null,
    /** Local pointing only. Always a fixed caption, never a value or raw app label. */
    val deviceLabel: String? = null,
    /** Local only. This session filled an empty field and still owns the exact value. */
    val airhandText: Boolean = false,
    /** Local only. A field's full resource name with its package. Empty when unknown. */
    val viewId: String = "",
    /** Local only. Read from a window in front of the app's own window. */
    val overlay: Boolean = false,
    /** The row or list entry this control belongs to, by ref, such as the message a Reply button answers. */
    val within: Int? = null,
    /** "horizontal" for a list known to scroll only sideways, such as a tab pager or carousel; otherwise empty. */
    val axis: String = "",
    /** Local only. Identifies a direct child of a verified Samsung Clock NumberPicker. */
    val samsungPicker: SamsungPicker? = null,
    /** Local only. The control's own Android description exactly matches its displayed label. */
    val descriptionLabel: Boolean = false,
    /** A slider's or progress bar's level, such as "52%". Empty for other controls. */
    val value: String = "",
    /** Local only. Belongs to a system panel that shows for a moment over the app ([PassingPanel]). */
    val passing: Boolean = false,
    /** A slider the app lets Android set to a value. [value] says where it stands. */
    val settable: Boolean = false,
    /** Local only. It takes only a long press: a tap reaches it by touch alone, or what lies under the finger. */
    val held: Boolean = false,
    /** Local only. An identifier of this phone may stand in it, such as its IMEI ([DeviceIdentifiers]). The planner reads it like any
     * row; the voice is not told of it by itself ([PhoneNow]). */
    val unspoken: Boolean = false,
    /** Local Android editor metadata, for following a field which takes the input focus. */
    val focused: Boolean = false, val editorClass: String = ""
)

internal data class RowInfo(val text: String, val hint: String, val id: String, val popup: Boolean)

internal val ScreenItem.fullLabel get() = rowInfo?.text ?: text
internal val ScreenItem.fullHint get() = rowInfo?.hint ?: hint

/** A fresh look at the foreground app. [image] is a reduced screenshot subject to the diagnostic copy setting. */
internal data class ScreenView(
    val app: String, val appName: String, val items: List<ScreenItem>, val keyboard: Boolean = false,
    private val image: ByteArray? = null, val partial: Boolean = false, val id: Long = 0,
    /** The items belong to a dialog or sheet in front of the app, which cannot be used until it closes. */
    val dialog: Boolean = false,
    /** Packages holding an unsaved edit, from [ScreenReader.pendingEdits]. Local only, never sent to a model. */
    val edits: Set<String> = emptySet(),
    /** Set only on the copy given to the acting model in a live session. See [SessionThread]. */
    val thread: ThreadText? = null,
    /** The newest files of the chat, for a request's first question. Set only on the copy given to the acting model. */
    val files: List<String> = emptyList(),
    /** Android gave no content for this page. The only item is Airhand's own notice. */
    val unreadable: Boolean = false,
    /** Plain text items by ref, with a number for the block of text they stand in. Empty unless the whole page was read
     * from one window. Only for joining neighbouring lines of a copied text. Never sent to a model. */
    val blocks: Map<Int, Int> = emptyMap(),
    /** Local only. Each item's ref to the ref of its scrolling list, apart from pages around the editor. */
    val listEntries: Map<Int, Int> = emptyMap(),
    /** Refs of labels cut to fit. [ScreenItem.truncated] is for a field's text and stops a final action, which one long
     * list row elsewhere on the page must not do. A cut label is only barred from standing for the whole text. */
    val cut: Set<Int> = emptySet(),
    /** A private page, distinct from a readable page with a private field ([imageBlock]). */
    val secret: Boolean = false,
    /** The full text of cut labels and the items past the limit. Only for telling whether two looks are the same. */
    val beyond: List<String> = emptyList(),
    /** The window the items come from, by its app and Android's window ID. A mark belongs to one window. */
    val window: String = "",
    /** The page's own window, while a small popup over it was read together with it and [window] is that popup. */
    val under: String = "",
    /** Only from a focused, ordinary app window with no content tree. Never from the model or a privacy notice. */
    val unreadableTitle: String = "",
    /** A device identifier is visible, including under a dialog or outside the item budget. */
    val identifiers: Boolean = false,
    /** Local only. The window stack through focus crosses packages or has unknown ownership, or a small system panel lies over the
     * app ([PassingPanel]). The strict meaning, for final actions, warnings, saved conversations and saved facts. */
    val foreign: Boolean = false,
    /** Local only. [foreign] for nothing but such panels, which take no input and ask nothing. */
    val onlyPanels: Boolean = false,
    /** Local only. Where system panels that show for a moment lie over the app ([PassingPanel]), in thousandths. */
    val panels: List<List<Int>> = emptyList(),
    /** Local only. Payment evidence in the window title or a collapsed control. */
    val paymentMetadata: Boolean = false,
    /** Split screen: both sides, which app is where and which one is active. Empty when one app fills the screen. */
    val panes: List<Pane> = emptyList(),
    /** Local only. The window these controls are in, in pixels of the screen. Empty when unknown. */
    val front: List<Int> = emptyList(),
    /** Local only. Travels with the action target through copies and review reads. */
    val frame: FrameStamp? = null,
    val web: Map<String, Any?>? = null,
    /** Ordered language tags on the planner copy only. */
    val systemLocales: String = "",
    /** The phone's default browser by its launcher name ([DefaultBrowser]), on the planner copy only. Empty when none is set. */
    val browser: String = "",
    /** What the planner cannot use right now ([PlannerLimits]), on the planner copy only. */
    val unavailable: String = "",
    /** What works now that an earlier refusal may have said did not ([PlannerLimits.available]), on the planner copy only. */
    val available: String = "",
    /** The request was made in a voice call that can be ended. Set only on the planner copy, never sent. */
    val call: Boolean = false,
    /** A card of Airhand's own that closed as this request began ([ClosedCard]), on the planner copy only. Empty when there was none. */
    val card: String = "",
    /** What was done for this request while the owner was still speaking ([HeadStart.Opened]), on the planner copy only. Empty when nothing was. */
    val early: String = "",
    /** Image policy is independent of whether the person can still use other controls on this page. */
    val imageBlock: PictureBlock? = null,
    /** Local only. Android refuses pictures of this page, or was not asked for one yet: an app that forbids them means its content for the
     * owner's eyes. The planner works with the items; the voice is told nothing of the page by itself ([PhoneNow]). */
    val unshown: Boolean = false,
    /** The planner's own drawing that lies over this page ([Drawing.told]), on the planner copy only. No picture shows it. */
    val drawing: String = "",
    /** On the planner copy only, for the one call after a Recall: the untrusted_memory value as JSON. */
    val memory: String? = null,
    /** The phone is dark or locked during a call ([CallScreen.view]): no screen at all, only a note that says so. */
    val dark: Boolean = false,
    /** A message typed in the chat ([ChatScreen.view]): no screen either, and a note that says what works from there. */
    val chat: Boolean = false
) {
    /** Another window is really in front of the app: [foreign], but not for a small system panel alone, such as an edge handle that
     * is always there. Only for harmless steps: opening an app, back, home, playback, a repeated scroll, a search box. */
    val otherInFront: Boolean get() = foreign && !onlyPanels

    /** Why no picture of this page may be taken. */
    val captureBlock: PictureBlock? get() = imageBlock ?: when {
        secret -> PictureBlock.PRIVATE
        unreadable || panes.any { !it.readable } -> PictureBlock.UNKNOWN
        else -> null
    }

    /** Why this view gives no picture. With a private field on the page, only one that is black over that very place is given. */
    val pictureBlock: PictureBlock? get() = imageBlock ?: frame?.ticket?.blocked ?: PictureBlock.PRIVATE.takeIf { !blackened } ?: captureBlock

    val blackened: Boolean get() = items.all { !it.secret || frame?.blackens(it.area) == true }

    /** Identity only. Callers must obtain the candidate through [picture]. */
    fun samePicture(candidate: ByteArray) = candidate === image && pictureBlock == null

    /** Every delivery, including a retry or a kept view, requires a fresh check. */
    val picture: ByteArray? get() = image?.takeIf {
        Pictures.allowed && pictureBlock == null && frame?.ticket?.check() != false
    }

    /** For [SpotCheck] only, which compares on the phone and sends nothing. A later screenshot that failed retires [picture];
     * the comparison still needs the one the planner chose from. A private page retires this one too. */
    fun comparable(): ByteArray? = image?.takeIf {
        Pictures.allowed && it.isNotEmpty() && !secret && blackened &&
            (pictureBlock == null || pictureBlock == PictureBlock.UNKNOWN)
    }
}

internal enum class Direction { UP, DOWN, LEFT, RIGHT }

internal enum class ZoomDirection { IN, OUT }

internal enum class Alignment { TOP, CENTER, BOTTOM }

internal sealed interface Act {
    data class OpenApp(val name: String) : Act
    /** Opens one public Settings page directly. Only shows the page; it never changes a setting. */
    data class OpenSettings(
        val page: SettingsPage,
        /** The installed app the owner chose when several share the page's app name, such as two Clocks.
         * Set only on the phone from the owner's words, never by the model. */
        val app: String? = null
    ) : Act
    /** [double] taps twice quickly, for apps where a double-tap means something, such as liking a photo or zooming a map. */
    /** [level]: not a touch but the value to set the slider to, as the planner wrote it. It is a tap in every other way,
     * so whatever holds for a tap on that control holds for this: its review, warning, Stop window and private fields. */
    data class Tap(val ref: Int, val double: Boolean = false, val playbackPause: Boolean? = null, val level: String? = null) : Act {
        /** Local to this dispatch. A copy or repeat must not inherit the planner's name. */
        var plannedTarget: DescribedTarget? = null
        override fun toString() = "Tap(ref=$ref, double=$double)"
    }
    /** For a control that is visible in the image but missing from the items. Thousandths of the screen. */
    data class TapAt(val x: Int, val y: Int) : Act
    /** A quick finger from one spot to another, 0 and 1000 being the very edges of the screen ([Swiping]). */
    data class Swipe(val from: DropSpot, val to: DropSpot) : Act
    /** Faster planner only: a step for a screen that was still to come, or whose control was not found yet. Matched on the
     * screen that is there when its turn comes ([DescribedTargets]). The loop turns it into an ordinary act first; hands
     * never see it. Never a final action. */
    data class Later(val step: DescribedStep) : Act {
        override fun toString() = "Later(${step.op})"
    }
    data class LongPress(val ref: Int) : Act
    data class Type(val ref: Int, val text: String, val submit: Boolean = false) : Act
    /** [far]: on and on, to the top or the bottom of the page. Only the phone itself chooses that, never the planner. */
    data class Scroll(val ref: Int?, val direction: Direction, val far: Boolean = false) : Act
    /** A named target or an empty point. Undoing a move is an ordinary drag the planner chooses from its context. */
    data class DragDrop(val from: Int, val to: Int? = null, val spot: DropSpot? = null) : Act
    data class Zoom(val direction: ZoomDirection) : Act
    data class ScrollBy(val direction: Direction, val percent: Int) : Act
    data class Place(val ref: Int, val alignment: Alignment) : Act
    /** Brings text exactly as Android has it: of the item [ref], or of the page, as far as [reach] says. [part] of a long one, from 1. */
    data class ReadText(val ref: Int?, val reach: PageReader.Reach = PageReader.Reach.HERE, val part: Int = 1) : Act {
        override fun toString() = "ReadText"
    }
    /** Puts text on the clipboard, character for character: the phone takes it from the item [ref], from the page, or from [part] of
     * the chat's file [file], beginning with the words [from] and ending with [to]. Empty: from its beginning, to its end. Never a secret field.
     * An app's own copy button leaves no proof Airhand can read; this copy is confirmed. */
    data class Copy(val ref: Int?, val from: String = "", val to: String = "", val file: String = "", val part: Int = 0) : Act {
        override fun toString() = "Copy"
    }
    /** Copies what the planner itself read in a picture. Only when the owner [agreed], as it may not be exact. */
    data class CopyReading(val text: String, val agreed: Boolean) : Act {
        override fun toString() = "CopyReading"
    }
    /** The phone puts the clipboard into the field [ref], also what the owner copied. */
    data class Paste(val ref: Int, val where: Where = Where.CURSOR) : Act {
        /** At the cursor, on a line of its own after what is there, or in place of all of it. */
        enum class Where { CURSOR, LINE, ALL }
    }
    data object Back : Act
    data object Home : Act
    /**
     * A direct request to an app, written by the planner itself: an Android action, a data address,
     * an optional app by its name or package, a MIME type, typed extras, and whether a screen is expected to open.
     * The phone checks its form and safety, sends it, and reports what opened, that no app handles it, or why it was
     * refused. Its data never goes to a log.
     */
    data class Request(val action: String, val uri: String, val app: String, val mime: String,
                       val extras: List<Extra>, val screen: Boolean) : Act {
        data class Extra(val key: String, val type: String, val value: String)
        override fun toString() = "Request"
    }
    /** A system control with no request form: a volume, the flashlight or a media key. */
    data class Control(val control: SystemControl, val value: String) : Act
    /** A small move of Android itself, only ever chosen on the phone ([LocalMoves]). [value]: for the brightness, as in [Control]. */
    data class Own(val move: OwnMove, val value: String = "") : Act
    /** Looks up a saved contact's numbers and emails by name without opening Contacts. The matches go to the planner. */
    data class FindContact(val name: String) : Act {
        override fun toString() = "FindContact"
    }
    /** Reads the current notifications without opening an app. Their text goes to the planner as untrusted
     * data; [minutes] 0 means any age. */
    data class ReadNotices(val app: String, val who: String, val minutes: Int) : Act {
        override fun toString() = "ReadNotices"
    }
    /** Replies through a notification's own reply action: a final action, through the one guard. By [id] from a read,
     * or by [who] (and [app]) when there is none. */
    data class ReplyNotice(val id: String, val who: String, val app: String, val text: String) : Act {
        override fun toString() = "ReplyNotice"
    }
    /** A notification's own mark-as-read action, by its id from a read. */
    data class MarkNoticeRead(val id: String) : Act
    /** Removes a notification the owner could swipe away, by its id from a read. */
    data class DismissNotice(val id: String) : Act
    /** Locks the screen through Android's accessibility lock. Always the run's only step: nothing can be read after it. */
    data object Lock : Act
    data object Wait : Act
    data class LookCloser(val left: Int, val top: Int, val right: Int, val bottom: Int) : Act {
        init { require(left in 0 until right && right <= 1000 && top in 0 until bottom && bottom <= 1000) }
    }
    /** A standalone planner request. [request], the owner's own words, anchors the save to this exchange ([ReviewExchange.said]). */
    data class Remember(val kind: String, val value: String, val request: String,
                        /** True for now only, by the planner's judgement of the owner's words. */
                        val short: Boolean = false,
                        /** Keep the camera's picture this question carried. */
                        val picture: Boolean = false,
                        /** The planner's id of a saved item this one makes outdated, or empty. */
                        val replaces: String = "") : Act {
        override fun toString() = "Remember"
    }
    /** Deletes saved items at the owner's request, quoted in [request]: ids, or [SHORT] for every short-term one. */
    data class Forget(val items: List<String>, val request: String) : Act {
        override fun toString() = "Forget"
        companion object { const val SHORT = "short" }
    }
    /** Brings one saved photo to the next question. */
    data class SeePhoto(val id: String) : Act
    /** Reads a file of the chat: [parts] by their numbers, places with one of the words [find], and pages of a PDF as pictures ([look]). */
    data class ReadFile(val id: String, val parts: List<Int> = emptyList(), val find: List<String> = emptyList(), val look: Boolean = false) : Act {
        override fun toString() = "ReadFile"
    }
    /** Shapes over the page, as the planner wrote them ([Drawing.read]). Nothing on the page is touched. */
    data class Draw(val text: String) : Act {
        override fun toString() = "Draw"
    }
    /** Writes [text] in Airhand's own chat, for the owner to read later. [whole]: the saved answer as it is, copied by the
     * phone. It needs no screen. */
    data class PutInChat(val text: String, val whole: Boolean = false) : Act {
        override fun toString() = "PutInChat"
        companion object { const val MOST = 6_000 }
    }
    /** Looks for public pictures. The planner sees what was found before the owner does. */
    data class FindPictures(val query: String, val several: Boolean = false) : Act {
        /** How many may be shown. */
        val most get() = if (several) MOST else 1
        override fun toString() = "FindPictures"
        companion object {
            /** The most that are shown at once. */
            const val MOST = 4
        }
    }
    /** Puts found pictures in the chat, by their [numbers] in the newest find, with one sentence about them. */
    data class ShowPictures(val text: String, val numbers: List<Int>) : Act {
        override fun toString() = "ShowPictures"
    }
    /** Looks up remembered conversations with the planner's own [words] and an optional date range
     * (YYYY-MM-DD or empty). The result reaches the next planner call only, as untrusted_memory. */
    data class Recall(val words: List<String>, val from: String, val to: String) : Act {
        override fun toString() = "Recall"
    }
    /** One short question to the person. The run pauses and continues with the answer. [relation] names the owner's
     * relation a "Who is your <relation>?" asks about: only that answer may be saved to Memory. */
    data class Ask(val question: String, val relation: String? = null) : Act
    /** [evidence] is the planner’s stated basis, never permission to act. [photo]: the saved item whose photo the owner sees with it.
     * [endCall]: the owner asked for the call to end as the last part of this request. */
    data class Finish(val summary: String, val evidence: String, val announce: Boolean = true, val photo: String = "",
                      /** After a harmless move: other words that would only ask for it once more ([LastMove]). */
                      val again: List<String> = emptyList(), val endCall: Boolean = false) : Act
    data class GiveUp(val reason: String) : Act
    /** Shows the person a control and never touches it. Up to three with one answer. [label] is the model's own words. */
    data class Point(val ref: Int, val label: String) : Act
}

/** What carrying out an action would mean outside this screen. */
internal enum class Effect {
    /** Looking, navigating, typing into an unsent or unsaved form. */
    NONE,
    /** A reversible change the person asked for, such as saving an alarm or switching a setting. */
    CHANGE,
    /** Proposes a final action ([Decision.kind]). Sends and calls require local playback and a Stop window. */
    COMMIT
}

/** [note] is a few plain words shown to the person, such as "Opening Clock". */
internal data class Decision(
    val act: Act, val note: String, val effect: Effect = Effect.NONE,
    /** Up to three more actions on the same observed screen. No nested plans. */
    val following: List<Decision> = emptyList(),
    /** Ephemeral, untrusted observations for the next look. Never authority or spoken progress. */
    val notes: String = "",
    /** The saved person this Tap or Type is for, by the planner's fact id, and whether the owner asked for a text message. */
    val cite: Cite? = null,
    val showAnswer: Boolean = false,
    /** Untrusted hints for matching the visible destination and draft, never spoken directly. */
    val recipient: String = "",
    val message: String = "",
    /** What a final step does, as the planner says it. [AgentGate.Kind.OTHER] when it names none of the kinds. */
    val kind: AgentGate.Kind = AgentGate.Kind.OTHER
) {
    init { require(notes.length <= Notes.MOST && following.size <= 3 && following.all { it.following.isEmpty() }) }
}

internal data class Cite(val fact: String, val textMessage: Boolean)

/** What actually happened, observed after the action. */
internal sealed interface Done {
    /** [report]: what a direct request or system control did, in the phone's words, for the planner. */
    /** [turned]: a sideways move brought another picture, though all that can be read is the same. */
    data class Changed(val view: ScreenView, val report: String = "", val ended: Boolean = false, val turned: Boolean = false) : Done
    /** [ended]: the page was to move up or down, and its list says that it goes no further that way. Never told to the planner. */
    data class Unchanged(val view: ScreenView, val report: String = "", val ended: Boolean = false,
                         val contact: ContactDetails.Match? = null) : Done
    /** [untouched]: refused before anything was dispatched, so nothing on the screen may have happened. */
    data class Refused(val reason: String, val untouched: Boolean = false,
                       val interruptedFinal: InterruptedFinal? = null) : Done
}

/** Only the summary is for display. Speak the fixed feedback line, never screen content. */
internal enum class AgentState { FINISH, UNVERIFIED, ASK, COMMIT, GIVEUP, STOPPED, FAILED }

internal data class AgentResult(
    val state: AgentState, val summary: String, val steps: Int, val run: String,
    val feedback: FeedbackKind, val elapsedMs: Long,
    /** Controls to mark for an answer, on [seen]. */
    val points: List<Pointed> = emptyList(), val seen: ScreenView? = null,
    /** The answer cleared for speech. Any change to the summary must clear it. */
    val spoken: String? = null,
    /** Planner calls saved by plan moves in this run. */
    val plan: PlanCount? = null,
    /** Visible success only. Never silence a failure or an answer using its wording. */
    val quiet: Boolean = false,
    /** Only an announced call or message cancelled before a click. No recipient, text or authority. */
    val interruptedFinal: InterruptedFinal? = null,
    val detail: AnswerCard? = null,
    /** Go with the answer into the chat. */
    val pictures: List<ShownPicture> = emptyList(),
    /** Every part is done and the owner asked for the call to end after it. Only with [AgentState.FINISH]. */
    val endCall: Boolean = false,
    /** Nothing was done since the final step that the owner had said yes to, and they were told at once that it is done ([TaskStep.Confirmed]). */
    val confirmed: Boolean = false
)

internal data class Turn(val decision: Decision, val result: String)

/** Times from the start of the request to the first word, first complete step and whole answer. */
internal class AnswerNumbers(val firstMs: Long?, val wholeMs: Long, val tokens: Tokens, val thinking: Int?, val effort: String,
                             val searches: Int = 0, val searchMs: Long = 0, val stepMs: Long? = null) {
    override fun toString() = "first_ms=${firstMs ?: "none"} whole_ms=$wholeMs input_tokens=${tokens.input} cached_tokens=${tokens.read} " +
        "output_tokens=${tokens.output} thinking_tokens=${thinking ?: "unknown"} effort=$effort" +
        stepMs?.let { " step_ms=$it" }.orEmpty() +
        if (searches > 0) " searches=$searches search_ms=$searchMs" else ""
}

/** The planner's conversation began anew because it had grown too large ([RequestLimit]). Counts only. [held]: tokens it had, [next]: the most the
 * waiting question could add, [steps]: steps of the request told again. */
internal class Tidied(val held: Int, val next: Int, val steps: Int) {
    override fun toString() = "held_tokens=$held next_tokens=$next steps=$steps"
}

/** Synchronous callbacks on the deciding thread. The consumer checks the first step again before it runs. */
internal interface BrainProgress {
    /** Ephemeral evidence for this decision only, separate from history and recording. */
    val closer: CloserLook? get() = null
    /** A saved photo the planner asked for ([Act.SeePhoto]), for this decision only. */
    val photo: MemoryPhoto? get() = null
    /** What files of the chat say ([Act.ReadFile]), for this decision only. */
    val sight: FileSight? get() = null
    /** The owner's own words of this request and nothing else. The goal can hold more, such as all of Memory. */
    val said: List<String> get() = emptyList()
    /** What a small model chose for this request, if it is in by now ([QuickChoice]). Only the first question asks. */
    fun needs(): QuickChoice.Needs? = null
    /** Whether it says that the web comes first. Waits a moment for that. Null: not known. */
    fun web(): Boolean? = null
    fun note(note: String)
    fun first(step: Decision)
    /** The provider's whole answer is in, also one that cannot be used. */
    fun answered(numbers: AnswerNumbers) = Unit
    fun searching(active: Boolean) = Unit
    fun found(links: List<java.net.URI>) = Unit
    /** What the web said, without what the planner had noted before it. */
    fun finding(text: String) = Unit
    fun tidied(counts: Tidied) = Unit

    data object Silent : BrainProgress {
        override fun note(note: String) = Unit
        override fun first(step: Decision) = Unit
    }
}

/** Each question carries a picture and data of one moment, and one answer may plan steps that the phone finds on later screens. */
internal interface Brain : Engine {
    val taskMemory: MemoryTurn.Use? get() = null
    /** The camera's picture as this request's questions carried it. Only that very one may be saved. */
    val camera: CameraSight.View? get() = null

    /** Blocking, off the main thread. One provider call. */
    fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
             permit: AccessWindow, run: String): Decision

    fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
             permit: AccessWindow, run: String, progress: BrainProgress): Decision =
        next(goal, view, history, apps, permit, run)
}

internal interface Hands {
    /** Required for an audible final action. Missing playback must never silently authorize it. */
    val spokenFinal: SpokenFinal? get() = null
    /** Local-only, one explicit SMS destination. No draft, model or generic app launch. */
    fun openPersonalChat(contact: SavedContact, current: () -> Boolean): PersonalChat? = null
    /** A saved contact's name for a phone number, from Contacts only, for the warning before a direct call. */
    fun contactName(number: String): String? = null
    /** Why the phone would refuse a direct request, checked before any warning; null if it would go ahead. */
    fun requestRefusal(request: Act.Request): String? = null
    /** Why no finger may make the final [act], because the floating icon lies there, asked before any warning; null if it may. */
    fun fingerRefusal(act: Act, view: ScreenView): String? = null
    /** The notifications desk; null where there is none. */
    fun notices(): NoticeDesk? = null
    /** The default SMS app's package: the only app where citing a saved person opens their chat by number. */
    fun smsApp(): String? = UiFrame.MESSAGES
    val systemLocales: String get() = ""
    /** What the planner cannot use right now, told before it plans ([PlannerLimits]). */
    val unavailable: String get() = ""
    /** Whether Airhand may set the screen's brightness itself: Android's "modify system settings". */
    val setsBrightness: Boolean get() = false
    /** Whether the sound of some app is playing now, whichever app is in front. */
    val soundPlays: Boolean get() = false
    /** What works now, told before it plans ([PlannerLimits.available]). */
    val availableNow: String get() = ""
    /** New words of the owner take the place of the request. What they touched before belongs to the old one. */
    fun renewed() = Unit
    /** Names of apps the person can open. */
    fun apps(): List<String>
    /** Resolve a publisher-qualified launcher name locally. Package names stay on the phone. */
    fun qualifiedApp(name: String): String? = null
    /** Waits for the screen to settle. Null when it is locked, private or unavailable. */
    fun observe(): ScreenView?
    /** The same for a request that may need no picture. While the picture is on its way, [begins] is given the page as it was read, at once
     * and then every few milliseconds. When it says yes the look ends without a view, and [move] is next. */
    fun observe(begins: (ReadPage) -> Boolean): ScreenView? = observe()
    /** Makes [move] on [page], the one that the last look ended with. Only these hands still know what stands on it. */
    fun move(move: ReadPage.Move, page: ReadPage): Moved = Moved.NOT
    /** Read the current controls at dispatch time without settling or taking a screenshot. */
    fun quickLook(): ScreenView? = observe()
    /** One look for the app [name] that this run just opened: the page once it is in front, else null. */
    fun opened(name: String): ScreenView? = quickLook()?.takeIf { it.appName == name && !it.unreadable && !it.otherInFront }
    /** One look for the home screen: its page once the phone's own home app is in front, else null. Null also when that cannot be told. */
    fun atHome(): ScreenView? = null
    /** Whether [view] is the newest reading, with its picture, and nothing has happened on the screen since. */
    fun current(view: ScreenView): Boolean = false
    /** After an option was chosen and only its own label has changed: waits for the rest of the page. See [LateValues]. */
    fun awaitRest(after: ScreenView): ScreenView? = null
    /** Whether [view], the newest reading, shows a page that has nothing of its own yet. [again]: a later look at the same page. See [PageLoad]. */
    fun empty(view: ScreenView, again: Boolean = false): Boolean = false
    /** Both pictures from one fresh observation. Never a gesture or a cached frame. */
    fun closerLook(view: ScreenView, area: Act.LookCloser): CloserLook? = null
    /** The exact text of an item or the page for [Act.ReadText]. Null: it cannot be read now. */
    fun readText(act: Act.ReadText, view: ScreenView): FileSight? = null
    /** The owner's words for the step about to be performed, so the check just before acting sees them too. */
    fun owner(words: String, current: () -> Boolean = { true }) {}
    /** Re-reads the target just before acting and refuses if it moved or changed. */
    fun perform(act: Act, view: ScreenView): Done
    /** For an open-only request the foreground app is the result. Follow-up work still needs a full view. */
    fun performOpenOnly(act: Act.OpenApp, view: ScreenView): Done = perform(act, view, false)
    /** A private draft must stay on the verified conversation through field focus. */
    fun performPersonalType(act: Act.Type, view: ScreenView, current: (ScreenView) -> Boolean): Done {
        val fresh = quickLook()
        if (fresh == null || !sameApproval(view, fresh) || !current(fresh)) return Done.Refused(CHANGED, untouched = true)
        return perform(act, fresh)
    }
    /** Only after a routine review, including a verified intermediate form step. */
    fun performRoutine(act: Act, view: ScreenView): Done = perform(act, view)
    /** A batch has another step on the same screen. Hands can omit the intermediate screenshot. */
    fun perform(act: Act, view: ScreenView, more: Boolean): Done = perform(act, view)

    /**
     * A final action such as a send. If the person touched the screen since the last step, refuse with
     * [NOT_SENT] before dispatching anything. Check [current] at the control, after any waits
     * or fresh lookups. Its result is always read from a settled screen.
     * A final drag keeps its whole-screen comparison. Every other announced final action has no screen check: its
     * control is located on the current screen by [locate], or reported [MISSING].
     */
    fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction? = null, current: () -> Boolean): Done {
        val fresh = quickLook()
        if (!current()) return Done.Refused(CHANGED, untouched = true)
        val next = if (announcement != null) fresh?.let { locateFinal(act, view, it) } ?: return Done.Refused(MISSING, untouched = true)
            else act.takeIf { fresh != null && sameApproval(view, fresh) } ?: return Done.Refused(CHANGED, untouched = true)
        return if (current()) perform(next, checkNotNull(fresh), more = false) else Done.Refused(CHANGED, untouched = true)
    }

    companion object {
        /** Compare the exact post-notice approval, including every field, title, attachment and cut row.
         * Observation numbers, and optional pixels are not controls. */
        fun sameApproval(approved: ScreenView, fresh: ScreenView) =
            !fresh.unreadable && !fresh.secret && !fresh.partial && !fresh.foreign &&
                fresh.identifiers == approved.identifiers && fresh.panes == approved.panes &&
                fresh.window == approved.window && fresh.cut == approved.cut &&
                fresh.beyond == approved.beyond && AgentExecutor.sameScreen(approved, fresh)

        /** The announced act on the current screen: its control found by [locate], a coordinate with the same controls
         * under it. Null when the control is not there. */
        fun locateFinal(act: Act, view: ScreenView, fresh: ScreenView): Act? {
            if (fresh.app != view.app) return null
            fun ref(old: Int) = view.items.firstOrNull { it.ref == old }?.let { locate(it, view, fresh) }?.ref
            return when (act) {
                is Act.Tap -> ref(act.ref)?.let { act.copy(ref = it) }
                is Act.Type -> ref(act.ref)?.let { act.copy(ref = it) }
                is Act.LongPress -> ref(act.ref)?.let { act.copy(ref = it) }
                is Act.TapAt -> act.takeIf { ScreenReader.sameUnder(view, fresh, act.x, act.y) }
                else -> act
            }
        }

        /**
         * Finds the announced control for the final tap, which comes four or more seconds after the planner's read
         * (the announcement and the Stop window), when a keyboard closing and a list reflowing are normal. This is
         * locating the button, not a safety check: no distance limit and no comparison of anything else on screen.
         * The control with the same role and label, and without a label with the same id, if it has one; among
         * several, the one whose containing row or card has the same label as the original's; if that leaves several or none, the one nearest the original position.
         * Null only when no such control exists.
         */
        fun locate(old: ScreenItem, view: ScreenView, fresh: ScreenView): ScreenItem? {
            // A text field's value is the draft, not its label.
            fun label(item: ScreenItem) = if (item.editable) item.hint else item.text
            val same = fresh.items.filter { it.role == old.role && label(it) == label(old) && it.passing == old.passing &&
                (label(old).isNotBlank() || old.id.isEmpty() || it.id == old.id) }
            if (same.size <= 1) return same.singleOrNull()
            fun container(screen: ScreenView, item: ScreenItem) =
                screen.items.firstOrNull { it.ref == item.within }?.text?.substringBefore(" · ")?.trim()
            val home = container(view, old)
            val inRow = if (home == null) emptyList() else same.filter { container(fresh, it) == home }
            inRow.singleOrNull()?.let { return it }
            fun centre(area: List<Int>) = if (area.size == 4) (area[0] + area[2]) / 2 to (area[1] + area[3]) / 2 else null
            val from = centre(old.area)
            return inRow.ifEmpty { same }.minByOrNull { item ->
                val to = centre(item.area)
                if (from == null || to == null) Long.MAX_VALUE
                else (to.first - from.first).toLong().let { it * it } + (to.second - from.second).toLong().let { it * it }
            }
        }

        /** An announced final action whose control is no longer on the screen. Nothing was tapped. */
        const val MISSING = "I couldn’t find the button for the final step on the screen, so I didn’t tap it."
        /** For the planner. Stop has to work until the very moment of a final action. */
        const val NO_DRAG = "Once a drag moves, Stop cannot hold it any more, so a final one is not made. Nothing was touched. Use a button or a menu of the page."
        const val UNDER = "$APP_NAME’s own icon lies over that spot, so no final touch is made there. Nothing was pressed. Move the page so that it stands elsewhere, or Tap its ref."
        const val CHANGED = "I stopped before the final step. Repeat or type the full request."
        /**
         * The screen in front is another one than the step was planned on. A step that needs no page goes on, and so does one on the page when only the
         * small popup over it has closed: its control is looked for again. Back does not: it was meant for the popup. [strict]: a step that was
         * checked for the very same screen, such as a final one.
         */
        fun otherScreen(act: Act, view: ScreenView, fresh: ScreenView, strict: Boolean): Boolean {
            if (view.window == fresh.window && view.dialog == fresh.dialog) return false
            if (strict) return true
            if (act is Act.OpenApp || act is Act.OpenSettings || act is Act.Home || act is Act.Wait || AgentWire.direct(act) || AgentWire.reads(act)) return false
            return act is Act.Back || view.under.isEmpty() || view.under != fresh.window || fresh.dialog
        }
        const val NOT_SENT = "You touched the screen, so I stopped before the final step. Nothing was sent."
        /** A final step's typed submit was held after its text went in: nothing was sent. Any other Type says [FieldSwap.UNCONFIRMED]. */
        const val TYPED = "I typed the text but stopped before sending it. Nothing was sent. Repeat or type the full request."
    }
}
