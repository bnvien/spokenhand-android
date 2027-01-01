package dev.airhand.phone

/** The planner's rules as a conversation gets them that begins now. */
internal val LineWire.instructions get() = instructions(Skills.now())
