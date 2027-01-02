package dev.airhand.phone

/** Search metadata for planner steps. A label can name any field, including an ordinary draft. */
internal object SearchBox {
    fun role(node: RawNode) = node.web == "searchBox" || AgentGate.searchRole(node.role)

    fun field(item: ScreenItem) = item.editable && !item.secret &&
        (AgentGate.searchRole(item.role) || AgentGate.searchRole(item.rowInfo?.id ?: item.id))
}
