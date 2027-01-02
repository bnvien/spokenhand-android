package dev.airhand.phone

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import dev.airhand.screenAvailable

class SettingsActivity : Screen() {
    /** [asked]: what stands there while the key is missing, with the word [missing] if a chosen model needs it. [kept]: the line of a saved one.
     * [optional]: that of one nobody needs. */
    private data class ProviderFields(val key: EditText, val remove: Button, val store: DeviceKey, val asked: View, val missing: View, val kept: View, val optional: View)
    private val providers = mutableMapOf<KeySlot, ProviderFields>()
    private val choice get() = phone.liveChoice()
    private val slots get() = EngineCopy.slots(choice)
    /** A key nobody needs has its field open after Add. */
    private var adding: KeySlot? = null
    private lateinit var save: Button
    private lateinit var formNote: TextView
    private var working = false
    private var running = false
    private var dialog: AlertDialog? = null

    private enum class Page(val title: String, val icon: Int) {
        HOME("Setup", R.drawable.mark),
        ASSISTANT("AI Models", R.drawable.setup_voice),
        PERMISSIONS("Permissions", R.drawable.setup_permissions),
        MEMORY("Memory", R.drawable.setup_memory),
        HISTORY("History", R.drawable.setup_chat),
        CALLS("Calls", R.drawable.chat_call),
        // What the owner reads as logs is called a recording in the code and on the disk.
        RECORDINGS("Logs", R.drawable.setup_record)
    }

    private var current = Page.HOME
    private lateinit var status: TextView
    private lateinit var keysSummary: TextView
    private lateinit var permissionsSummary: TextView
    /** The line below each permission. Read notifications has more to say and keeps its own. */
    private val grantLines = mutableMapOf<Grant, TextView>()
    /** Android asks no more for these. Only its app settings can still allow them. */
    private val refused = mutableSetOf<Grant>()
    private var noticeSwitch: Switch? = null
    private var noticeState: TextView? = null
    private val back = android.window.OnBackInvokedCallback { if (!working) show(Page.HOME) }

    override val followsNight = true

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = true)
        state?.getStringArrayList("refused")?.mapNotNullTo(refused) { name -> Grant.entries.find { it.name == name } }
        show(Page.entries.find { it.name == state?.getString("page") } ?: Page.HOME)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", current.name)
        outState.putStringArrayList("refused", refused.mapTo(ArrayList()) { it.name })
        super.onSaveInstanceState(outState)
    }

    private var refreshCopies: (() -> Unit)? = null
    private val expiry = Runnable { refreshCopies?.invoke() }

    private fun show(page: Page) = if (page == current) fill(page) else slide(deeper = page != Page.HOME) { fill(page) }

    private fun fill(page: Page) {
        window.decorView.removeCallbacks(expiry)
        refreshCopies = null
        pack.close()
        if (::status.isInitialized) clearInput()
        providers.clear()
        adding = null
        if (current != Page.HOME) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        current = page
        if (page != Page.HOME) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        title = page.title
        scrollPage().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusableInTouchMode = true
            requestFocus()
            with(column()) {
                addView(row().apply {
                    addView(ImageButton(context).apply {
                        setImageResource(R.drawable.setup_back)
                        imageTintList = ColorStateList.valueOf(link)
                        pressable(raised, 24)
                        contentDescription = "Back"
                        setOnClickListener { if (ready()) { if (current == Page.HOME) toChat() else show(Page.HOME) } }
                    }, dp(48), dp(48))
                    gap(14)
                    flex(stack().apply {
                        label(page.title, 23, bold = true).isAccessibilityHeading = true
                    })
                }, -1, -2)
                status = notice()
                gap(20)
                when (page) {
                    Page.HOME -> {
                        home()
                        // The version sits at the bottom of the main page, centred.
                        gap(24)
                        label("Version ${BuildConfig.VERSION_NAME}", 14, quiet).gravity = android.view.Gravity.CENTER_HORIZONTAL
                    }
                    // Without the keys nothing below works, so they come first.
                    Page.ASSISTANT -> { addView(keyCard(), -1, -2); gap(12); subscriptionCards(); assistantPage() }
                    Page.PERMISSIONS -> permissions()
                    Page.RECORDINGS -> recordings()
                    Page.MEMORY -> memoryCard()
                    Page.HISTORY -> historyCard()
                    Page.CALLS -> callsPage()
                }
            }
        }
        refresh()
    }

    private fun TextView.icon(res: Int) {
        // A switch keeps its icon at the start, beside its label.
        if (this is Switch) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(res, 0, 0, 0)
            compoundDrawableTintList = textColors
            compoundDrawablePadding = dp(10)
            return
        }
        // On buttons the icon sits right before the words, both centred together.
        setCompoundDrawablesRelative(null, null, null, null)
        val size = (textSize * 1.3f).toInt()
        val image = checkNotNull(getDrawable(res)).mutate().apply { setBounds(0, 0, size, size); setTint(currentTextColor) }
        val words = text.toString().trimStart('\uFFFC', ' ')
        text = android.text.SpannableStringBuilder()
            .append("\uFFFC", android.text.style.ImageSpan(image, android.text.style.ImageSpan.ALIGN_CENTER), 0)
            .append("  ").append(words)
        gravity = android.view.Gravity.CENTER
    }

    private fun button(name: String, image: Int, tone: Int = mint, color: Int = dark, click: () -> Unit) =
        action(name, tone, color, click).apply { icon(image) }

    private fun LinearLayout.item(image: Int, name: String, detail: String?, click: () -> Unit): TextView {
        lateinit var summary: TextView
        addView(row().apply {
            pressable(raised, 20, shrink = false)
            setPadding(dp(16), dp(16), dp(14), dp(16))
            isFocusable = true
            setOnClickListener { if (ready()) click() }
            addView(ImageView(context).apply {
                background = surface(mint, 14)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setImageResource(image)
                imageTintList = ColorStateList.valueOf(link)
            }, dp(44), dp(44))
            gap(14)
            flex(stack().apply {
                subheading(name)
                summary = label(detail.orEmpty(), 14, quiet)
                summary.setPadding(0, dp(4), 0, 0)
                if (detail == null) summary.visibility = View.GONE
            })
            gap(6)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.setup_next)
                imageTintList = ColorStateList.valueOf(quiet)
            }, dp(22), dp(22))
        }, -1, -2)
        gap(10)
        return summary
    }

    private fun LinearLayout.home() {
        // The chat's phone button starts and ends a call. Everything else of the former main page is here.
        // A line stands below a name only when something is missing or switched off that is needed.
        fun entry(page: Page, detail: String? = null) = item(page.icon, page.title, detail) { show(page) }
        keysSummary = entry(Page.ASSISTANT)
        entry(Page.CALLS, "Spoken answers off".takeIf { phone.muteVoice })
        // Memory has its own place on the main page.
        entry(Page.MEMORY)
        entry(Page.HISTORY)
        // Which skills go to the planner ahead and which when needed.
        item(R.drawable.setup_skills, SkillsActivity.TITLE, null) {
            if (ready()) startActivity(Intent(this@SettingsActivity, SkillsActivity::class.java))
        }
        // What the planner and the voice are always told, to read.
        item(R.drawable.setup_instructions, InstructionsActivity.TITLE, null) {
            if (ready()) startActivity(Intent(this@SettingsActivity, InstructionsActivity::class.java))
        }
        // The shortcuts that skip the planner, listed for review, each with a switch.
        item(R.drawable.setup_start, "Shortcuts", null) {
            if (ready()) startActivity(Intent(this@SettingsActivity, ShortcutsActivity::class.java))
        }
        permissionsSummary = entry(Page.PERMISSIONS)
        item(R.drawable.setup_export, DataActivity.TITLE, null) {
            if (ready()) startActivity(Intent(this@SettingsActivity, DataActivity::class.java))
        }
        entry(Page.RECORDINGS)
    }

    private fun LinearLayout.setting(name: String, image: Int?, enabled: Boolean, change: (Boolean) -> Unit) =
        Switch(context).apply {
            subheading(name)
            image?.let { icon(it) }
            minHeight = dp(48)
            isSaveEnabled = false
            isChecked = enabled
            setOnCheckedChangeListener { _, checked -> change(checked) }
        }.also { addView(it, -1, -2) }

    /** Every permission once, in the order of the list that the main page counts. */
    private fun LinearLayout.permissions() {
        grantLines.clear()
        for (grant in Grant.entries) when (grant) {
            Grant.READ_NOTIFICATIONS -> readNotifications(grant)
            Grant.SCREEN -> shareScreen(grant)
            else -> grantLines[grant] = item(grant.icon, grant.title, "") { manage(grant) }
        }
    }

    // Off until the owner turns it on; Android then asks for notification access.
    private fun LinearLayout.readNotifications(grant: Grant) {
        addView(card().apply {
            noticeSwitch = setting(grant.title, grant.icon, NoticeReader.switchedOn(context)) { on ->
                NoticeReader.switch(context, on)
                if (on && !NoticeReader.granted(context)) settings(NoticeReader.settingsIntent(context))
                refresh()
            }
            label("Lets $APP_NAME read your notifications when you ask, and reply to a message through its notification. " +
                "It asks you first, with who it goes to and what it says. Android asks you to allow access to every app's notifications.",
                14, quiet)
            noticeState = label("", 14, link).apply {
                setPadding(0, dp(8), 0, 0)
                setOnClickListener { if (ready()) settings(NoticeReader.settingsIntent(context)) }
            }
        }, -1, -2)
        gap(10)
    }

    // Share screen sits at the bottom of Permissions.
    private fun LinearLayout.shareScreen(grant: Grant) {
        addView(card().apply {
            setting(grant.title, grant.icon, phone.shareScreen) {
                phone.shareScreen = it
                refresh()
            }.id = R.id.share_screen
            grantLines[grant] = label("", 14, quiet)
        }, -1, -2)
    }

    /**
     * Setup › Calls. A box for each thing, switches instead of radio buttons, and the wording as it stands here.
     */
    private fun LinearLayout.callsPage() {
        addView(card().apply { assistantName() }, -1, -2)
        gap(12)
        addView(card().apply { languages() }, -1, -2)
        gap(12)
        addView(card().apply { powerButton() }, -1, -2)
        gap(12)
        addView(card().apply {
            heading("What you hear and see")
            gap(6)
            lateinit var captions: Switch
            lateinit var why: TextView
            // Without spoken answers the captions come on before their eyes and stay on. The
            // owner's own choice is kept, and comes back with the spoken answers.
            fun follow() {
                val needed = phone.muteVoice
                captions.isEnabled = !needed
                captions.isChecked = phone.showsCaptions
                why.text = if (needed) CAPTIONS_NEEDED else CAPTIONS
            }
            setting("Spoken answers", null, !phone.muteVoice) { phone.muteVoice = !it; follow() }
            label("With this off, you read the answers on the screen instead. $APP_NAME then takes no step it knows to be final, such as " +
                "sending, calling or buying, because it can't ask you out loud first.", 14, quiet)
            divider()
            captions = setting("Captions", null, phone.showsCaptions) { if (!phone.muteVoice) phone.captions = it }
            why = label("", 14, quiet).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            follow()
            divider()
            subheading("Progress updates")
            gap(4)
            label("How much $APP_NAME says while it works. Quiet: almost nothing. Normal: what it is about to do, then a short line " +
                "when it takes longer. Chatty: every step.", 14, quiet)
            gap(10)
            dropdown("Progress updates", UpdateLevel.entries.map { it.label }, { phone.taskUpdates.ordinal }) {
                phone.taskUpdates = UpdateLevel.entries[it]
            }
        }, -1, -2)
        gap(12)
        addView(card().apply {
            heading("Floating buttons")
            gap(4)
            label("The icon that stays on top of your apps, and the small buttons beside it during a call.", 14, quiet)
            gap(6)
            // Stored the other way round, since December 18, 2026.
            setting("Keep the icon after a call", null, !phone.hideOrbAfterCall) { phone.hideOrbAfterCall = !it }
            label("With this off, the icon goes away when a call ends.", 14, quiet)
            divider()
            setting("Microphone button", null, phone.showMuteButton) { phone.showMuteButton = it }
            label("Shows a button that turns the microphone off and on.", 14, quiet)
            // Only while GPT Live 1.2 is the voice model.
            if (CameraButton.offered(model)) {
                divider()
                setting("Camera button", null, phone.showCameraButton) { phone.showCameraButton = it }
                label("Shows a button that lets $APP_NAME see through your camera.", 14, quiet)
            }
        }, -1, -2)
        gap(12)
        addView(card().apply {
            // From this length on, silence ends a call.
            heading(SessionCap.TITLE)
            gap(4)
            label(SessionCap.EXPLANATION, 14, quiet)
            gap(10)
            sessionLength()
        }, -1, -2)
    }

    private var powerSetUp: View? = null
    private var powerChosen: View? = null
    /** Android starts a call when the power button is held, once the app is its assistant. [refresh] shows which of the two stands. */
    private fun LinearLayout.powerButton() {
        fun choose() { if (ready()) settings(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        heading("Power button")
        gap(4)
        label("Hold it to start a call, from any app while the phone is unlocked.", 14, quiet)
        gap(8)
        powerSetUp = action("Set up") { choose() }.apply {
            id = R.id.setup_power
            contentDescription = "Set up the power button"
        }.also { addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }) }
        powerChosen = label("$APP_NAME is your assistant", 16, link, bold = true).apply {
            id = R.id.setup_power
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.setup_check, 0, 0, 0)
            compoundDrawableTintList = textColors
            compoundDrawablePadding = dp(8)
            isFocusable = true
            says("Change")
            setOnClickListener { choose() }
        }
    }

    private val pack by lazy { SpeechPack(this, ::packStands) }
    private var packLine: TextView? = null
    private var packButton: Button? = null
    /** What [packLine] says already. */
    private var packSaid: SpeechPack.State? = null
    private fun packStands(state: SpeechPack.State) {
        if (state == packSaid) return
        packSaid = state
        // Without bringing it into view: on opening the page the owner may be after something else.
        packLine?.text = when (state) {
            SpeechPack.State.THERE -> ""
            SpeechPack.State.MISSING -> "Your phone still has to download this language."
            SpeechPack.State.COMING -> "Your phone is downloading this language."
            SpeechPack.State.NONE -> "Your phone can’t write this language down by itself, so typing by voice won’t work."
        }
        packLine?.visibility = if (state == SpeechPack.State.THERE) View.GONE else View.VISIBLE
        packButton?.visibility = if (state == SpeechPack.State.MISSING) View.VISIBLE else View.GONE
    }

    /** What the assistant speaks and which words stop it. The app's own pages stay in English, whatever is chosen. Another choice changes only
     * what stands below the field, so that the page stays where it is. */
    private fun LinearLayout.languages() {
        heading("Language")
        gap(4)
        label("What you and your assistant speak.", 14, quiet)
        gap(10)
        lateinit var note: TextView
        val below = stack()
        dropdown("Language", Languages.all.map { it.name }, { Languages.all.indexOfFirst { it.code == phone.language.code } }) {
            if (PhoneService.active?.inSession == true) return@dropdown note.tell("End the call to change the language.")
            phone.language = Languages.all[it]
            note.tell("")
            pack.close()
            packStands(SpeechPack.State.THERE)
            below.removeAllViews()
            below.languageWords()
            pack.look()
        }
        // The page's own line is far up from here.
        note = notice()
        packSaid = null
        packLine = notice()
        packButton = action("Download", mint, dark) { pack.fetch() }.apply { visibility = View.GONE }
        addView(packButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        if (getSystemService(android.app.LocaleManager::class.java).systemLocales.let { !it.isEmpty && it[0].language != Language.ENGLISH }) {
            gap(12)
            label("Your phone isn’t set to English. That isn’t supported yet: $APP_NAME knows the buttons of your apps by their English names.", 14, red, true)
        }
        below.languageWords()
        addView(below, -1, -2)
    }

    private fun LinearLayout.languageWords() {
        val now = phone.language
        // The English words stay good in every language.
        fun words(of: Language.() -> List<String>) = label((now.of() + Languages.english.of()).distinct().joinToString(", "), 16)
        divider()
        subheading("Stop it with")
        gap(4)
        words { stop }
        divider()
        subheading("End a call with")
        gap(4)
        words { goodbye }
        if (!now.announces) {
            divider()
            label("Messages, calls and purchases: $APP_NAME asks first, and only your yes does it.", 14, quiet)
        }
    }

    private fun LinearLayout.memoryCard() {
        addView(card().apply {
            setting("Memory", R.drawable.setup_memory, phone.rememberFacts) { phone.rememberFacts = it }
            // What memory is, not when it is sent.
            label("Things about you and the people you know that $APP_NAME keeps from one conversation to the next, such as who your wife is " +
                "or how you like your coffee. It saves only what you ask it to. Long term is for what lasts, short term for what matters only for now.", 14, quiet)
            gap(8)
            label("While Memory is on, the AI models can see what is saved. OpenAI can get these details even before you call. " +
                "If you turn it off, everything stays on this phone and isn't used.", 14, quiet)
            gap(12)
            addView(button("Manage memory", R.drawable.setup_memory) {
                if (ready()) startActivity(Intent(this@SettingsActivity, MemoryActivity::class.java))
            }, -1, -2)
        }, -1, -2)
    }

    /** The conversations of calls, and what the chat keeps beside its words. */
    private fun LinearLayout.historyCard() {
        addView(card().apply {
            // On by default, for a fresh install and an upgrade alike.
            setting("Save conversations", R.drawable.setup_chat, phone.rememberConversations) { phone.rememberConversations = it }
            label("What you and ${OwnName.speaker} said, kept encrypted on this phone. $APP_NAME looks here only when you ask about an earlier " +
                "conversation. If you turn it off, nothing new is saved and $APP_NAME no longer looks here.", 14, quiet)
            gap(12)
            addView(button("Saved conversations", R.drawable.setup_chat) {
                if (ready()) startActivity(Intent(this@SettingsActivity, ConversationsActivity::class.java))
            }, -1, -2)
            divider()
            addView(row().apply {
                minimumHeight = dp(48)
                flex(stack().apply { subheading("Attachments").apply {
                    maxLines = 1
                    setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.setup_attach, 0, 0, 0)
                    compoundDrawableTintList = textColors
                    compoundDrawablePadding = dp(10)
                    gravity = Gravity.CENTER_VERTICAL
                } })
                gap(8)
                chatSummary = TextView(context).apply { id = R.id.setup_chat_total; textSize = 14f; setTextColor(quiet); maxLines = 1 }.also { addView(it, -2, -2) }
            }, -1, -2)
            label("The files and photos you send in the chat, and the pictures $APP_NAME finds for you on the web. They stay encrypted on this " +
                "phone until you delete them. The message in the chat stays.", 14, quiet)
            gap(12)
            addView(button("Manage attachments", R.drawable.setup_attach) {
                if (ready()) startActivity(Intent(this@SettingsActivity, AttachmentsActivity::class.java))
            }, -1, -2)
        }, -1, -2)
    }

    /** What the attachments take, on the page History. Counted in the background. */
    private var chatSummary: TextView? = null
    private fun countChat() {
        val line = chatSummary.takeIf { current == Page.HISTORY } ?: return
        Thread({
            val kept = phone.chat.kept() ?: return@Thread
            val words = if (kept.isEmpty()) "None" else KindSquare.total(kept)
            runOnUiThread { if (!isDestroyed && chatSummary === line) line.text = words }
        }, "setup-chat").start()
    }

    private fun LinearLayout.notice() = label("", 14, red, true).apply {
        visibility = View.GONE
        setPadding(0, dp(10), 0, 0)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun TextView.tell(message: String, tone: Int = red) {
        setTextColor(tone)
        text = message
        visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        if (message.isNotEmpty()) post { requestRectangleOnScreen(Rect(0, 0, width, height)) }
    }

    private val model get() = phone.voiceModel

    private var sample: android.media.MediaPlayer? = null

    private fun playSample(model: String, voice: String) {
        sample?.release()
        sample = null
        runCatching {
            assets.openFd(sampleOf(model, voice)).use { file ->
                sample = android.media.MediaPlayer().apply {
                    setDataSource(file.fileDescriptor, file.startOffset, file.length)
                    setOnCompletionListener { it.release(); if (sample === it) sample = null }
                    prepare()
                    start()
                }
            }
        }
    }

    private fun hasSample(model: String, voice: String) =
        runCatching { assets.openFd(sampleOf(model, voice)).close() }.isSuccess

    private fun sampleOf(model: String, voice: String) = "voices/$model/$voice.m4a"

    private fun LinearLayout.voiceDropdown(model: String) {
        val voices = VoiceAgents.voices(model)
        fun title(v: String) = v.replaceFirstChar { it.uppercase() }
        val field = TextView(context).apply {
            text = title(phone.voiceFor(model))
            textSize = 16f
            setTextColor(dark)
            minHeight = dp(52)
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(raised)
                setStroke(dp(1), quiet)
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.setup_expand, 0)
            compoundDrawableTintList = ColorStateList.valueOf(link)
            contentDescription = "Voice, ${title(phone.voiceFor(model))}. Opens a list."
        }
        val popup = android.widget.ListPopupWindow(this@SettingsActivity).apply {
            anchorView = field
            isModal = true
            height = minOf(dp(420), resources.displayMetrics.heightPixels / 2)
            setBackgroundDrawable(surface(raised, 12))
        }
        popup.setAdapter(object : android.widget.BaseAdapter() {
            override fun getCount() = voices.size
            override fun getItem(position: Int) = voices[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup?): View {
                val voice = voices[position]
                val chosen = voice == phone.voiceFor(model)
                return LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52)
                    setPadding(dp(16), 0, dp(6), 0)
                    addView(TextView(context).apply {
                        text = title(voice)
                        textSize = 16f
                        setTextColor(if (chosen) link else dark)
                        if (chosen) setTypeface(typeface, android.graphics.Typeface.BOLD)
                        if (chosen) {
                            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.setup_check, 0, 0, 0)
                            compoundDrawableTintList = ColorStateList.valueOf(link)
                            compoundDrawablePadding = dp(8)
                        }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    if (hasSample(model, voice)) addView(android.widget.ImageButton(context).apply {
                        setImageResource(R.drawable.setup_start)
                        imageTintList = ColorStateList.valueOf(link)
                        background = null
                        contentDescription = "Play ${title(voice)} sample"
                        isFocusable = false
                        setOnClickListener { playSample(model, voice) }
                    }, dp(48), dp(48))
                }
            }
        })
        popup.setOnItemClickListener { _, _, position, _ ->
            popup.dismiss()
            sample?.release()
            sample = null
            phone.setVoice(model, voices[position])
            field.text = title(voices[position])
            field.contentDescription = "Voice, ${title(voices[position])}. Opens a list."
            if (PhoneService.active?.inSession == true) status.tell("Voice changes next call.", link)
        }
        popup.setOnDismissListener { sample?.release(); sample = null }
        field.setOnClickListener { if (ready()) { popup.width = field.width; popup.show() } }
        addView(field, -1, -2)
    }

    private var keepName: (() -> Unit)? = null
    /** What the owner calls the assistant. Kept when the field is left, by Done, Back or another app. */
    private fun LinearLayout.assistantName() {
        val title = heading("Assistant's name")
        gap(4)
        label("What you call your assistant. Leave it empty for $APP_NAME.", 14, quiet)
        gap(10)
        val box = field(APP_NAME, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            id = R.id.setup_name
            filters = arrayOf(android.text.InputFilter { source, start, end, _, _, _ ->
                val words = source.subSequence(start, end).toString()
                OwnName.allowed(words).takeIf { it != words }
            }, android.text.InputFilter.LengthFilter(OwnName.MOST))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setText(phone.assistantName)
        }
        title.labelFor = R.id.setup_name
        fun keep() {
            val name = OwnName.clean(box.text.toString())
            if (name != phone.assistantName) {
                phone.assistantName = name
                if (PhoneService.active?.inSession == true) status.tell("Name changes next call.", link)
            }
            if (box.text.toString() != name) box.setText(name)
        }
        box.setOnFocusChangeListener { _, focused -> if (!focused) keep() }
        // Android closes the keyboard itself after this.
        box.setOnEditorActionListener { _, _, _ -> keep(); false }
        keepName = { if (box.isAttachedToWindow) keep() }
        addView(box, -1, -2)
    }

    // A drop-down with the voice list's look, for a short fixed list.
    /** Any whole number of minutes. Kept as it is typed; an empty field keeps the last length. */
    private fun LinearLayout.sessionLength() = addView(row().apply {
        val box = field("${SessionCap.DEFAULT_MINUTES}", InputType.TYPE_CLASS_NUMBER).apply {
            filters = arrayOf(android.text.InputFilter.LengthFilter(SessionCap.DIGITS))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            contentDescription = "${SessionCap.TITLE} in minutes"
            setText("${phone.sessionCapMinutes}")
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    val length = SessionCap.typed(s.toString()) ?: return
                    if (length == phone.sessionCapMinutes) return
                    phone.sessionCapMinutes = length
                    if (PhoneService.active?.inSession == true) status.tell("${SessionCap.TITLE} changes next call.", link)
                }
            })
            setOnFocusChangeListener { _, focused -> if (!focused) setText("${phone.sessionCapMinutes}") }
        }
        addView(box, dp(96), -2)
        gap(12)
        label("minutes", 16)
    }, -1, -2)

    /** A name, and below it, smaller, what belongs to it. */
    private fun entry(words: String): CharSequence {
        val end = words.indexOf('\n').takeIf { it > 0 } ?: return words
        return android.text.SpannableString(words).apply {
            setSpan(android.text.style.RelativeSizeSpan(14f / 16), end, words.length, 0)
            setSpan(android.text.style.ForegroundColorSpan(quiet), end, words.length, 0)
        }
    }

    /** [brief]: closed, it shows only the first line of what is chosen. */
    private fun LinearLayout.dropdown(name: String, options: List<String>, selected: () -> Int, brief: Boolean = false, pick: (Int) -> Unit) {
        val field = TextView(context).apply {
            textSize = 16f
            setTextColor(dark)
            minHeight = dp(52)
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(raised)
                setStroke(dp(1), quiet)
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.setup_expand, 0)
            compoundDrawableTintList = ColorStateList.valueOf(link)
        }
        fun show() {
            val chosen = options.getOrElse(selected()) { options.first() }
            field.text = if (brief) chosen.substringBefore('\n') else entry(chosen)
            field.contentDescription = "$name, $chosen. Opens a list."
        }
        show()
        val popup = android.widget.ListPopupWindow(this@SettingsActivity).apply {
            anchorView = field
            isModal = true
            setBackgroundDrawable(surface(raised, 12))
        }
        popup.setAdapter(object : android.widget.BaseAdapter() {
            override fun getCount() = options.size
            override fun getItem(position: Int) = options[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup?): View {
                val chosen = position == selected()
                return TextView(this@SettingsActivity).apply {
                    text = entry(options[position])
                    textSize = 16f
                    minHeight = dp(52)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    setTextColor(if (chosen) link else dark)
                    if (chosen) {
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.setup_check, 0, 0, 0)
                        compoundDrawableTintList = ColorStateList.valueOf(link)
                        compoundDrawablePadding = dp(8)
                    }
                }
            }
        })
        popup.setOnItemClickListener { _, _, position, _ ->
            popup.dismiss()
            if (position != selected()) pick(position)
            show()
        }
        field.setOnClickListener { if (ready()) { popup.width = field.width; popup.show() } }
        addView(field, -1, -2)
    }

    private fun LinearLayout.assistantPage() {
        addView(card().apply {
            // Eagerness and voice are one section, in this order, laid out like the Planner section.
            // With one voice model there is nothing to choose.
            heading("Voice")
            gap(4)
            label("The AI that listens and talks with you in a call: ${VoiceAgents.name(model)} from OpenAI. It hands everything that needs your phone " +
                "to the planner. OpenAI receives the sound of the call, the results of tasks and the first lines on your screen.", 14, quiet)
            gap(16)
            subheading("Eagerness")
            label("How soon it responds after you stop talking. High is quicker, but it may jump in while you pause mid-sentence.", 14, quiet)
            gap(6)
            // Every choice on this page is a drop-down.
            dropdown("GPT Live eagerness", listOf("Low", "Medium", "High"),
                { LIVE_EAGERNESS_LEVELS.indexOf(phone.liveEagerness) }) {
                phone.liveEagerness = LIVE_EAGERNESS_LEVELS[it]
                if (PhoneService.active?.inSession == true) status.tell("Eagerness changes next call.", link)
            }
            gap(16)
            // The voice is a drop-down, not an action button, and each voice can be heard
            // from a sample bundled with the app (assets/voices/<model>/<voice>.m4a; no sample, no play button).
            subheading("Voice")
            gap(6)
            voiceDropdown(model)
        }, -1, -2)
        gap(12)
        addView(card().apply {
            // Model, speed and effort are three lists in one section, in this order. A box for each AI.
            heading("Planner")
            gap(4)
            label("The AI that works out the steps on your phone, does them and looks things up on the web.", 14, quiet)
            val current = LineProfile.find(choice?.brain)
            val models = Engines.plannerModels()
            gap(16)
            subheading("Model")
            gap(6)
            dropdown("Planner model", models.map { it.title }, { models.indexOfFirst { it.model == current?.model } }) {
                val currentChoice = choice ?: return@dropdown
                val info = models[it]
                val next = Engines.choice(currentChoice.id, Engines.atSpeed(info.model, LineProfile.find(currentChoice.brain)?.speed ?: ServiceTier.DEFAULT).id)
                when {
                    PhoneService.active?.inSession == true -> status.tell("End the call to change the model.")
                    running && (slots != EngineCopy.slots(next) || !configured()) -> status.tell("End the call to change providers.")
                    !Engines.usable(next) -> status.tell(Engines.NEEDS_PICTURES)
                    else -> confirm("Use ${info.title}?", "Use planner", "${EngineCopy.recipient(next)} receives your request and screen.") {
                        // This yes names the company and the screen. Sharing the screen stays as it was.
                        phone.plannerChoice = next.brain
                        show(Page.ASSISTANT)
                    }
                }
            }
            if (current != null) {
                val plan = ChatGpt.running(current) !== current
                val speeds = Engines.speeds(current.model)
                gap(16)
                subheading("Speed")
                label(if (plan) EngineCopy.SUBSCRIPTION else EngineCopy.speedNote(current.model), 14, quiet)
                gap(6)
                dropdown("Planner speed", speeds.map { if (plan) EngineCopy.speedName(it.speed) else EngineCopy.speed(it) }, { LineProfile.find(choice?.brain)?.let(ChatGpt::running).let { now -> speeds.indexOfFirst { it.speed == now?.speed } } }) {
                    phone.plannerChoice = speeds[it].id
                    if (PhoneService.active?.inSession == true) status.tell("The new speed starts with your next request.", link)
                }
            }
            gap(16)
            subheading("Effort")
            label("Medium thinks longer on each step: slower, and it costs a little more.", 14, quiet)
            gap(6)
            dropdown("Planner effort", listOf("Low", "Medium"), { if (phone.plannerMedium) 1 else 0 }) {
                if (PhoneService.active?.inSession == true) status.tell("End the call to change effort.")
                else phone.plannerMedium = it == 1
            }
        }, -1, -2)
        gap(12)
        addView(helperCard(), -1, -2)
        gap(12)
        if (QuickChoice.ON) {
            addView(quickCard(), -1, -2)
            gap(12)
        }
        // Only the small ear for a spoken "Stop" ([StopModel]) still runs on the phone, where final actions are announced. Nothing to switch.
        if (Languages.now.announces) addView(card().apply {
            heading("On your phone")
            gap(4)
            label("A tiny AI listens for \"Stop\" while $APP_NAME announces a final action. It works without the internet.", 14, quiet)
        }, -1, -2)
        // There is no “Check recipients” switch: before every final action the owner hears whom it is for.
    }

    private fun helperCard() = card().apply {
        heading("Helper")
        gap(4)
        label("The AI that finds pictures, sums up long conversations and sorts what you add while a task is running. It uses low effort.", 14, quiet)
        gap(16)
        subheading("Model")
        gap(6)
        label(OpenAiProfile.SOL_LOW.title, 16)
        gap(16)
        subheading("Speed")
        val plan = Helper.current.slot == KeySlot.CHATGPT
        val speeds = ServiceTier.entries
        label(if (plan) EngineCopy.SUBSCRIPTION else EngineCopy.speedNote(speeds), 14, quiet)
        gap(6)
        dropdown("Helper speed", speeds.map { if (plan) EngineCopy.speedName(it) else EngineCopy.helperSpeed(it) }, { speeds.indexOf(phone.helperSpeed) }) {
            phone.helperSpeed = speeds[it]
            if (PhoneService.active?.inSession == true) status.tell("The new speed starts with your next request.", link)
        }
    }

    /** The very small AI beside the planner. It gets no picture, so sharing the screen stays as it is. */
    private fun quickCard() = card().apply {
        heading("Decision model")
        gap(4)
        label(QuickChoice.ABOUT, 14, quiet)
        gap(16)
        subheading("Model")
        gap(6)
        val models = QuickModel.entries
        dropdown("Decision model", models.map { "${it.title}\n${it.slot.provider}" }, { models.indexOf(phone.quickModel) }, brief = true) {
            val next = models[it]
            if (PhoneService.active?.inSession == true) status.tell("End the call to change the model.")
            else confirm("Use ${next.title}?", "Use", QuickChoice.receives(next)) {
                phone.quickModel = next
                show(Page.ASSISTANT)
            }
        }
    }

    private fun LinearLayout.recordings() {
        addView(card().apply {
            val grants = phone.diagnosticCopies
            setting("Keep logs", R.drawable.setup_record, phone.recordSessions) {
                phone.recordSessions = it
                refreshCopies?.invoke()
            }
            label("A written record of what $APP_NAME did in each session: your requests, its steps and the text on the screen. It helps to find out " +
                "what went wrong. The last ${SessionRecorder.KEEP} are kept, encrypted on this phone. No sound is recorded.", 14, quiet)
            gap(16)
            var updating = false
            val copies = setting("Readable copies", R.drawable.setup_export, grants.active() != null) { checked ->
                if (!updating) {
                    if (checked) chooseDuration() else grants.disable()
                    refreshCopies?.invoke()
                }
            }
            label("Save new session files and step pictures in Download/Airhand. They may include names, numbers and messages.", 14, quiet)
            gap(8)
            val until = label("", 14, bold = true)
            gap(8)
            label("$APP_NAME deletes these copies when the time you choose is over, also if you turn this off earlier. To keep one, move it to another folder.", 14, quiet)
            gap(20)
            val export = button("Export logs", R.drawable.setup_export) {
                val app = phone
                val save = app.recorder.prepareExport(app.exports) ?: return@button
                app.io.execute {
                    val where = runCatching(save)
                    runOnUiThread {
                        android.widget.Toast.makeText(this@SettingsActivity, where.fold(
                            { path -> when {
                                path != null -> "Saved to $path. Cleanup in 24 hours."
                                grants.active() == null -> "Readable copies are off."
                                else -> "No logs exported."
                            } },
                            { "Couldn’t export." }), android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
            addView(export, -1, -2)
            refreshCopies = {
                val current = grants.active()
                updating = true
                copies.isEnabled = phone.recordSessions
                copies.isChecked = current != null
                updating = false
                export.isEnabled = current != null
                export.alpha = if (current == null) 0.5f else 1f
                window.decorView.removeCallbacks(expiry)
                until.text = when {
                    !phone.recordSessions -> "Turn on Keep logs to make copies."
                    current == null -> "Off. Choose 1, 7 or 30 days to enable copies and export."
                    else -> {
                        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                            java.text.DateFormat.MEDIUM).format(java.util.Date(current.until))
                        window.decorView.postDelayed(expiry, (current.until - System.currentTimeMillis()).coerceAtLeast(1L))
                        "On until $time."
                    }
                }
            }
            refreshCopies?.invoke()
            gap(8)
            label("Export saves all kept logs in one readable file. Cleanup starts after 24 hours.", 14, quiet)
            gap(20)
            addView(button("Delete all logs", R.drawable.setup_delete, paper, red) {
                fun delete(readable: ExportShelf?) {
                    phone.resetConversation(keep = false)
                    fun notifyUser(message: String) = runOnUiThread {
                        android.widget.Toast.makeText(this@SettingsActivity, message, android.widget.Toast.LENGTH_LONG).show()
                    }
                    phone.recorder.deleteAll(readable, failed = { notifyUser("Couldn’t delete everything.") }) {
                        notifyUser(if (readable == null) "Logs deleted." else "Logs and copies deleted.")
                    }
                }
                confirm("Delete all logs?", "Delete", "Clears the conversation. You can also delete the readable copies, pictures and exports in Download/Airhand.",
                    other = "Delete with copies" to { delete(phone.exports) }) { delete(null) }
            }, -1, -2)
        }, -1, -2)
    }

    private fun chooseDuration() {
        if (!phone.recordSessions || !ready()) return
        val days = DiagnosticCopies.periods
        val labels = days.map { if (it == 1) "1 day" else "$it days" }.toTypedArray()
        val prompt = AlertDialog.Builder(this).setTitle("Save readable copies for how long?")
            .setItems(labels) { selected, index ->
                if (selected === dialog && dialog?.window?.decorView?.hasWindowFocus() == true &&
                    screenAvailable() && !isFinishing && !isDestroyed && !working && phone.recordSessions) {
                    phone.diagnosticCopies.enable(days[index])
                    refreshCopies?.invoke()
                }
            }.setNegativeButton("Cancel", null).create()
        openDialog(prompt)
    }

    /** One line of a card below a rule, with a word to tap at its end. */
    private fun line(words: String, action: Button) = stack().apply {
        clipChildren = false
        addView(View(context).apply { setBackgroundColor(ScreenTone.between(night)) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(10); bottomMargin = dp(2) })
        addView(row().apply {
            clipChildren = false
            flex(stack().apply { label(words, 16) })
            addView(action, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = -dp(14) })
        }, -1, -2)
    }

    /** The ChatGPT subscription, and what each model runs on. */
    private fun LinearLayout.subscriptionCards() {
        val chatGpt = phone.subscription
        addView(card().apply {
            clipToPadding = false
            clipChildren = false
            heading("AI subscriptions")
            gap(4)
            label("Use a subscription you already have, such as ChatGPT Plus or Pro.", 14, quiet)
            lateinit var why: TextView
            if (chatGpt.signedIn) {
                addView(line("ChatGPT · Signed in", action("Sign out", raised, red) {
                    if (!ready()) return@action
                    if (PhoneService.active?.inSession == true) why.tell("End the call to change this.") else chatGpt.signOut()
                }.apply { textSize = 14f; contentDescription = "Sign out of ChatGPT" }), -1, -2)
                addView(action("Manage ChatGPT usage", raised, link) { if (ready()) browse(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/settings/usage"))) }.apply { textSize = 14f },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = -dp(14) })
            } else {
                gap(14)
                addView(action("Continue with ChatGPT", if (night) Color.WHITE else Color.BLACK, if (night) Color.BLACK else Color.WHITE) {
                    if (!ready()) return@action
                    if (running) why.tell("End the call to sign in.") else { clearInput(); chatGpt.signIn(::startActivity) }
                }, -1, -2)
            }
            why = notice()
            if (chatGpt.words.isNotEmpty()) { gap(10); label(chatGpt.words, 14, if (chatGpt.working) quiet else red).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        }, -1, -2)
        gap(12)
        addView(card().apply {
            heading("API key or subscription")
            gap(4)
            label("Choose what your AI models run on.", 14, quiet)
            val users = EngineCopy.users(LineProfile.find(choice?.brain)?.provider?.slot, KeySlot.OPENAI)
            users[KeySlot.OPENAI]?.let { names ->
                divider()
                subheading("OpenAI models")
                label(names, 14, quiet)
                lateinit var radios: RadioGroup
                lateinit var why: TextView
                fun now() = if (phone.onSubscription) 1 else 0
                choice(null, listOf("API key", "Subscription"), now(), "OpenAI models", own = true) {
                    if (it != now()) {
                        // The group takes the tapped one only after this, so what is saved is put back behind it.
                        if (PhoneService.active?.inSession == true) { why.tell("End the call to change this."); radios.post { radios.check(radios.getChildAt(now()).id) } } else phone.onSubscription = it == 1
                    }
                }
                radios = getChildAt(childCount - 1) as RadioGroup
                if (!chatGpt.signedIn) radios.getChildAt(1).apply { isEnabled = false; alpha = .45f }
                why = notice()
                if (phone.onSubscription && !chatGpt.signedIn) band("Sign in again", "Sign in to ChatGPT again, or choose API key to go on now.")
                else if (phone.limitReached) band("Usage limit reached", "Choose API key to go on now, or check your limit in ChatGPT.")
            }
            users[KeySlot.ANTHROPIC]?.let { names ->
                divider()
                subheading("Claude models")
                label(names, 14, quiet)
                gap(10)
                label("API key", 16)
            }
            divider()
            subheading("Always on API credits")
            fun fixed(part: String, slot: KeySlot) { gap(8); addView(row().apply { flex(stack().apply { label(part, 16) }); label("${slot.provider} key", 16, quiet).layoutParams = LinearLayout.LayoutParams(-2, -2) }, -1, -2) }
            fixed("Voice", KeySlot.OPENAI)
            if (QuickChoice.ON) fixed("Decision model", phone.quickModel.slot)
        }, -1, -2)
        gap(12)
    }

    private fun LinearLayout.band(title: String, words: String) {
        gap(8)
        addView(stack().apply {
            background = surface(0x26FF9F1C, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            label(title, 15, ScreenTone.warning(night), bold = true)
            label(words, 15, ScreenTone.warning(night))
        }, -1, -2)
    }

    private fun browse(intent: Intent) = try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { status.tell("This phone has no browser.") }

    /** AI Models anew, at the place where it was. */
    private fun again() {
        if (current != Page.ASSISTANT || isFinishing || isDestroyed) return
        // Two changes can come before the page is drawn once.
        findViewById<View>(R.id.page_scroll)?.let { if (it.isLaidOut) place = it.scrollY }
        fill(Page.ASSISTANT)
        findViewById<View>(R.id.page_scroll).let { page ->
            page.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean { page.viewTreeObserver.removeOnPreDrawListener(this); page.scrollTo(0, place); return true }
            })
        }
    }
    private var place = 0

    /** Once, after the first sign-in. */
    private fun greet() {
        val prompt = AlertDialog.Builder(this).setTitle("You’re using your ChatGPT subscription")
            .setMessage("OpenAI models now run on it. Voice and Decision model stay on your API key.\n\nYou can set a limit for $APP_NAME in ChatGPT.")
            .setPositiveButton("Got it") { _, _ -> phone.subscription.greeted() }.create()
        dialog = prompt
        prompt.setOnDismissListener { if (dialog === prompt) dialog = null }
        prompt.show()
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).isAllCaps = false
    }

    /** The first card of AI Models: every company's key ([Missing.stands]). A missing one has its name, "Missing" and a field; the others take a single line. */
    private fun keyCard() = card().apply {
        // The word Remove stands at the card's own edge, and its pressed look reaches past it.
        clipToPadding = false
        clipChildren = false
        heading("API keys")
        gap(4)
        label("$APP_NAME works with your own keys. They are protected by Android Keystore.", 14, quiet)
        for (slot in KeySlot.keys) {
            val store = DeviceKey(context, slot)
            val key = field("Enter your API key", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
                id = if (slot == KeySlot.OPENAI) R.id.provider_key else View.generateViewId()
                // A password's field would write in typewriter letters.
                typeface = Typeface.DEFAULT
                transformationMethod = PasswordTransformationMethod.getInstance()
                setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NEXT
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                filters = arrayOf(InputFilter.LengthFilter(513))
            }
            lateinit var missing: View
            val asked = stack().apply {
                gap(16)
                subheading(slot.provider).labelFor = key.id
                gap(2)
                missing = label(KeyState.MISSING.word, 14, red, bold = true)
                gap(8)
                addView(key, -1, -2)
            }
            val remove = action("Remove", raised, red) { confirmRemoval(slot) }.apply {
                textSize = 14f
                contentDescription = "Remove ${slot.provider} key"
            }
            val add = action("Add", raised, link) { if (ready()) { adding = slot; refreshDetails(); key.requestFocus() } }.apply {
                textSize = 14f
                contentDescription = "Add ${slot.provider} key"
            }
            val kept = line("${slot.provider} · ${KeyState.SAVED.word}", remove)
            val optional = line("${slot.provider} · ${KeyState.OPTIONAL.word}", add)
            for (part in listOf(asked, kept, optional)) addView(part, -1, -2)
            providers[slot] = ProviderFields(key, remove, store, asked, missing, kept, optional)
        }
        // No estimated usage section here.
        formNote = notice()
        save = action("Save on this phone", sea, Color.WHITE, ::saveSettings)
        addView(save, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
    }

    private fun refreshDetails() {
        val missing = phone.missing()
        for ((slot, fields) in providers) {
            fun View.only(shown: Boolean) { visibility = if (shown) View.VISIBLE else View.GONE }
            val state = missing.stands(slot, fields.store.configured)
            // With a key saved, no empty box.
            fields.kept.only(state == KeyState.SAVED)
            val asks = asks(state, slot == adding, fields.key.length() > 0)
            // Save takes every field, so nothing stays in one that is out of sight.
            if (!asks) fields.key.text.clear()
            fields.optional.only(state == KeyState.OPTIONAL && !asks)
            fields.asked.only(asks)
            fields.missing.only(state == KeyState.MISSING)
        }
        save.visibility = if (providers.values.none { it.asked.visibility == View.VISIBLE }) View.GONE else View.VISIBLE
    }

    private fun ready() = !working && !isFinishing && !isDestroyed &&
        hasWindowFocus() && screenAvailable()

    private fun configured() = phone.missing().keys.isEmpty()

    private fun refresh() {
        countChat()
        val service = PhoneService.active
        running = service?.inSession == true
        when (current) {
            Page.HOME -> phone.missing().let {
                keysSummary.missing(it.keyLine)
                permissionsSummary.missing(it.grantLine)
            }
            Page.CALLS -> {
                pack.look()
                val chosen = AssistantService.selected(this)
                powerSetUp?.visibility = if (chosen) View.GONE else View.VISIBLE
                powerChosen?.visibility = if (chosen) View.VISIBLE else View.GONE
            }
            Page.PERMISSIONS -> {
                for ((grant, line) in grantLines) if (grant.needed && !allowed(grant)) line.missing("Needed · ${stands(grant)}") else line.calm(stands(grant))
                val on = NoticeReader.switchedOn(this)
                val granted = NoticeReader.granted(this)
                noticeSwitch?.let { if (it.isChecked != on) it.isChecked = on }
                noticeState?.text = when {
                    on && granted -> "On · Manage notification access"
                    on -> "Waiting for Android's notification access · Open"
                    granted -> "Off · Android still allows access · Manage"
                    else -> ""
                }
                noticeState?.visibility = if (on || granted) View.VISIBLE else View.GONE
            }
            Page.ASSISTANT -> {
                refreshDetails()
                if (phone.subscription.greets && dialog == null && hasWindowFocus()) greet()
            }
            else -> Unit
        }
    }

    /** Back to the chat, also when Android opened this page without one below it. */
    private fun toChat() {
        if (isTaskRoot) startActivity(Intent(this, ChatActivity::class.java))
        finish()
    }

    private fun allowed(grant: Grant) = phone.allowed(grant)

    /** Something that is missing, below its name: in red, and always said in words too. Empty: no line. */
    private fun TextView.missing(words: String) {
        text = words
        setTextColor(red)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
    }
    private fun TextView.calm(words: String) {
        text = words
        setTextColor(quiet)
        typeface = Typeface.DEFAULT
    }

    /** The line below a permission's name: how it stands, or what it is for. */
    private fun stands(grant: Grant): String {
        val on = allowed(grant)
        return when (grant) {
            Grant.CONTROLS -> if (on) "On · Accessibility" else "Enable in Accessibility"
            Grant.MEDIA -> if (on) "On · Manage notification access" else grant.use
            Grant.SCREEN -> EngineCopy.recipient(choice).let {
                getString(if (Pictures.allowed) R.string.share_screen_detail_pictures else R.string.share_screen_detail, it, if (" and " in it) "get" else "gets")
            }
            else -> when {
                on -> "Allowed · Manage access"
                grant in refused -> "Open app settings"
                else -> grant.use
            }
        }
    }

    /** A tap on a permission's row. */
    private fun manage(grant: Grant) {
        if (!ready()) return
        when (grant) {
            Grant.CONTROLS -> confirm(grant.title, "Open settings", "Enable $APP_NAME controls to read and operate apps.") {
                settings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            Grant.MICROPHONE, Grant.CAMERA, Grant.CONTACTS, Grant.PHONE_CALLS ->
                if (allowed(grant) || grant in refused) settings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                else requestPermissions(arrayOf(grant.asked()), ASK + grant.ordinal)
            Grant.NOTIFICATIONS -> settings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            Grant.BRIGHTNESS -> settings(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            Grant.MEDIA -> confirm("Control hidden players?", "Open settings",
                "Android requires notification access to find the current app’s media session. " +
                    "This is a broad permission. $APP_NAME requests no notification content and uses it only " +
                    "for Play and Pause when controls are hidden. Visible buttons work without it.") {
                settings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            // These two have a switch instead of a row.
            Grant.READ_NOTIFICATIONS, Grant.SCREEN -> Unit
        }
    }

    private fun Grant.asked() = checkNotNull(permission) { name }

    private fun settings(intent: Intent) {
        clearInput()
        status.tell("")
        try { startActivity(intent) }
        catch (_: RuntimeException) {
            if (intent.action == Settings.ACTION_VOICE_INPUT_SETTINGS)
                settings(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            else status.tell("Open Android Settings to change this permission.")
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (isFinishing || isDestroyed) return
        val grant = Grant.entries.getOrNull(code - ASK)?.takeIf { it.permission != null } ?: return
        val given = allowed(grant)
        if (!given && !shouldShowRequestPermissionRationale(grant.asked())) refused += grant else refused -= grant
        // Contacts and phone calls say it in their own line.
        val thing = when (grant) { Grant.MICROPHONE -> "microphone"; Grant.CAMERA -> "camera"; else -> null }
        if (thing != null) status.tell(when {
            given -> ""
            grant in refused -> "Allow the $thing in app settings."
            else -> "Tap ${grant.title} to try again."
        })
        refresh()
    }

    private fun saveSettings() {
        if (!ready()) return
        val values = providers.keys.associateWith { slot ->
            val input = providers.getValue(slot).key.text
            ByteArray(input.length) { i -> input[i].let { if (it.code < 128) it.code.toByte() else 0 } }
        }
        clearInput()
        fun clearValues() = values.values.forEach { it.fill(0) }
        // One key at a time is fine: a field that was left empty stays missing.
        val some = values.values.any { it.isNotEmpty() }
        for ((slot, value) in values) {
            val valid = if (value.isEmpty()) some || providers.getValue(slot).asked.visibility != View.VISIBLE
                else DeviceKey.valid(value, slot)
            if (!valid) {
                clearValues()
                return formNote.tell("Enter a valid key without spaces for ${slot.provider}.")
            }
        }
        storeChanges(R.string.save_error, "Saved on this phone.") {
            try {
                for ((slot, value) in values) {
                    if (value.isNotEmpty()) providers.getValue(slot).store.save(value)
                }
            } finally { clearValues() }
        }
    }

    private fun confirmRemoval(slot: KeySlot) {
        val store = providers.getValue(slot).store
        if (!ready() || !store.configured) return
        confirm("Remove the saved key for ${slot.provider}?", "Remove",
            "Revoke access separately with the provider.") {
            if (running) PhoneService.active?.floating?.stop()
            storeChanges(R.string.remove_error, "Local key removed.") {
                store.forget()
            }
        }
    }

    private fun storeChanges(error: Int, success: String, change: () -> Unit) {
        working = true
        formNote.tell("")
        val editors = listOf(save) +
            providers.values.flatMap { listOf(it.key, it.remove) }
        editors.forEach { it.isEnabled = false }
        phone.io.execute {
            val ok = runCatching(change).isSuccess
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                working = false
                editors.forEach { it.isEnabled = true }
                refresh()
                if (ok) {
                    formNote.tell(success, link)
                } else {
                    formNote.tell(getString(error))
                }
            }
        }
    }

    private fun confirm(title: String, positive: String, message: String, other: Pair<String, () -> Unit>? = null, accept: () -> Unit) {
        clearInput()
        val prompt = AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton("Cancel", null).setPositiveButton(positive, null)
            .apply { if (other != null) setNeutralButton(other.first, null) }.create()
        openDialog(prompt)
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).icon(
            if (positive == "Delete" || positive == "Remove") R.drawable.setup_delete else R.drawable.setup_check)
        fun choose(run: () -> Unit) {
            if (prompt !== dialog || prompt.window?.decorView?.hasWindowFocus() != true ||
                !screenAvailable() || isFinishing || isDestroyed || working) return
            prompt.dismiss()
            dialog = null
            run()
        }
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { choose(accept) }
        if (other != null) prompt.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { choose(other.second) }
    }

    private fun openDialog(prompt: AlertDialog) {
        dialog = prompt
        prompt.setOnDismissListener { if (dialog === prompt) dialog = null }
        prompt.show()
        prompt.getButton(AlertDialog.BUTTON_NEGATIVE).icon(R.drawable.setup_cancel)
    }

    private fun clearInput() {
        providers.values.forEach { it.key.text.clear() }
        currentFocus?.clearFocus()
        window.decorView.windowInsetsController?.hide(WindowInsets.Type.ime())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        phone.subscription.changed = ::again
        again()
        refreshCopies?.invoke()
        refresh()
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (!::status.isInitialized) return
        if (focus) {
            refreshCopies?.invoke()
            refresh()
        } else providers.values.forEach { it.key.text.clear() }
    }

    override fun onPause() {
        phone.subscription.changed = {}
        window.decorView.removeCallbacks(expiry)
        pack.close()
        dialog?.dismiss()
        dialog = null
        keepName?.invoke()
        clearInput()
        super.onPause()
    }

    internal companion object {
        /** The first of Android's questions. Each permission has a number of its own from here on. */
        const val ASK = 20
        private const val CAPTIONS = "Shows what $APP_NAME says below the icon."
        private const val CAPTIONS_NEEDED = "Stays on while Spoken answers is off, so you can read the answers."
        /** Whether a company's key has a field: a needed one, one that Add was tapped for, and one in which something stands already. */
        fun asks(state: KeyState, adding: Boolean, filled: Boolean) = state == KeyState.MISSING || state == KeyState.OPTIONAL && (adding || filled)
    }
}
