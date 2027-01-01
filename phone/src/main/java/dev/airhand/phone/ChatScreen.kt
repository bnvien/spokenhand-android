package dev.airhand.phone

/**
 * What a typed message of the chat gets in place of the phone's screen. Typed messages never control the phone: these hands
 * hold nothing they could act with, and refuse every step for certain, whoever asks. The planner is told so in the same place.
 */
internal object ChatScreen {
    val NOTE by lazy { Instructions.text("chat") }
    const val NOT_DONE = "Not done: a typed message never controls the phone. Do what works from the chat and Finish."
    /** The phone's own last word when a planner keeps asking for the phone. */
    const val REFUSED = "I can’t do that from the chat. Start a call and ask me there."
    /** Room for a typed message, in characters. */
    const val MOST = 4_000

    /** The photo that goes with a message: its own, or that of what it replies to. */
    fun photo(item: ChatItem) = item.photo.ifEmpty { item.quote?.photo.orEmpty() }

    /** The newest message whose first photo is still there. */
    fun attached(messages: List<ChatItem>, gone: (String) -> Boolean) = messages.lastOrNull { photo(it).isNotEmpty() && !gone(photo(it)) }
    fun photos(item: ChatItem) = item.allPhotos.ifEmpty { item.quote?.allPhotos.orEmpty() }
    /** The files that go with a message: its own, and those of what it replies to. */
    fun files(item: ChatItem) = (item.files + item.quote?.files.orEmpty()).distinctBy { it.id }
    /** What no researcher is told: a message with files, an answer that rests on one or on a saved detail, and what replies to either. [of]: an item by its key.
     * [deep]: so many replies are followed back. */
    fun private(item: ChatItem, deep: Int = 12, of: (String) -> ChatItem?): Boolean = item.private || files(item).isNotEmpty() || item.quote?.let { private(it, deep, of) } == true ||
        deep > 0 && item.to.isNotEmpty() && of(item.to)?.let { private(it, deep - 1, of) } == true
    /** The same for quoted words. Of a reply from before 4.16.5 whose source is gone or cannot be read nobody knows, so it is. The bubble of a call holds nothing private. */
    private fun private(quote: ChatItem.Quote, deep: Int, of: (String) -> ChatItem?): Boolean =
        quote.private ?: (ChatItem.NAME.matches(quote.key) && (deep == 0 || of(quote.key)?.let { private(it, deep - 1, of) } ?: true))
    /** [quote] as it is stored with a reply. */
    fun marked(quote: ChatItem.Quote, of: (String) -> ChatItem?) = quote.copy(private = quote.files.isNotEmpty() || private(quote, 12, of))
    /** Of a request, the newest first. More than a message can have are named, and ReadFile reads them. */
    fun files(messages: List<ChatItem>) = messages.asReversed().flatMap(::files).distinctBy { it.id }.take(THINGS)
    /** Photos and files on one message. */
    const val THINGS = 5
    /** What the planner reads as the request when nothing was typed. */
    fun wordless(item: ChatItem) = if (item.files.isEmpty()) (if (item.photos.isEmpty()) "Look at my photo." else "Look at my photos.")
        else if (item.photo.isEmpty()) if (item.files.size == 1) "Look at my file and say briefly what it is." else "Look at my files and say briefly what they are." else "Look at what I attached."

    /** [earlier]: the messages of the same request that [item] changed, the oldest first. The newest photo of all is attached. */
    fun view(item: ChatItem? = null, id: Long = 0, earlier: List<ChatItem> = emptyList(), gone: (String) -> Boolean = { false }): ScreenView {
        val attached = attached(earlier + listOfNotNull(item), gone)
        val read = files(earlier + listOfNotNull(item))
        fun about(it: ChatItem, name: String, its: String) = listOfNotNull(
            it.quote?.let { q -> if (q.text.isBlank() && q.files.isNotEmpty()) "$name replies to a message with files, sent by ${q.who}." else "$name replies to this text of the chat, written by ${q.who}: ${q.text}" },
            photo(it).takeIf(String::isNotEmpty)?.let { id -> "The photo of $its has the id $id" + (if (gone(id)) ChatItem.DELETED else "") + ". " + if (gone(id)) "" else if (it === attached) "It is attached." else "SeePhoto shows it." },
            photos(it).drop(1).takeIf { it.isNotEmpty() }?.let { more -> "More photos of $its: ${more.joinToString(", ") { p -> p + if (gone(p)) " (${ChatItem.DELETED.drop(2)})" else "" }}. " + if (it === attached) "They are attached, too." else "SeePhoto shows them." }) +
            files(it).map { f -> "${if (it.files.any { own -> own.id == f.id }) "A file of $its" else "A file of the message it replies to"}: ${f.told()}" + (if (gone(f.id)) ChatItem.DELETED else "") + ". " + if (gone(f.id)) "" else if (read.any { r -> r.id == f.id }) "It is attached." else "ReadFile reads it." }
        val notes = earlier.flatMap { val words = "message “${SessionThread.clip(it.text, 80)}”"; about(it, "The earlier $words", "the earlier $words") } +
            item?.let { about(it, if (earlier.isEmpty()) "The message" else "The newest message", "this message") }.orEmpty()
        return ScreenView("", "", (listOf(NOTE) + notes).mapIndexed { i, text -> ScreenItem(i + 1, "text", text) },
            id = id, imageBlock = PictureBlock.PRIVATE, dark = true, chat = true)
    }

    fun allows(act: Act) = CallScreen.allows(act) && act !is Act.PutInChat || act is Act.Recall || act is Act.SeePhoto || act is Act.ReadFile || act is Act.Copy && act.file.isNotEmpty()
}

internal class ChatHands(private val item: ChatItem, override val systemLocales: String = "", private val earlier: List<ChatItem> = emptyList(),
                         /** What the owner deleted while its message stayed. */
                         private val gone: (String) -> Boolean = { false }) : Hands {
    private var views = 0L
    override fun apps() = emptyList<String>()
    override fun observe() = ChatScreen.view(item, --views, earlier, gone)
    override fun opened(name: String): ScreenView? = null
    override fun requestRefusal(request: Act.Request) = ChatScreen.REFUSED
    override fun perform(act: Act, view: ScreenView) = Done.Refused(ChatScreen.NOT_DONE, untouched = true)
    override fun performPersonalType(act: Act.Type, view: ScreenView, current: (ScreenView) -> Boolean) = perform(act, view)
    override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean) = perform(act, view)
}
