package dev.airhand.phone

/** Search metadata for planner steps. A label can name any field, including an ordinary draft. */
internal object SearchBox {
    fun role(node: RawNode) = node.web == "searchBox" || AgentGate.searchRole(node.role)

    fun field(item: ScreenItem) = item.editable && !item.secret &&
        (AgentGate.searchRole(item.role) || AgentGate.searchRole(item.rowInfo?.id ?: item.id))

    fun bar(item: ScreenItem) = item.tappable && !item.editable && !item.held && item.enabled &&
        !item.secret && !item.overlay && !item.settable

    /** A Type can name a control that first has to open its editor. */
    fun bar(view: ScreenView, act: Act): Act.Tap? {
        if (act !is Act.Type || view.otherInFront || !DescribedTargets.readable(view)) return null
        return view.items.singleOrNull { it.ref == act.ref && bar(it) }?.let { Act.Tap(it.ref) }
    }

    /** Follow the input focus, or the only editor when a tap has not focused it yet. */
    fun typing(before: ScreenView, after: ScreenView, act: Act.Type): Act.Type? {
        if (before.app != after.app || after.otherInFront || !DescribedTargets.readable(after)) return null
        val fields = after.items.filter { it.editable }
        val field = fields.singleOrNull { it.focused } ?: fields.singleOrNull() ?: return null
        if (!field.enabled || field.secret || field.overlay || act.submit && AgentGate.messageEditor(field)) return null
        return act.copy(ref = field.ref)
    }
}
