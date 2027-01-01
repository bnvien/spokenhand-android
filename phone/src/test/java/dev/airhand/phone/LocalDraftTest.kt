package dev.airhand.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDraftTest {
    @Test fun charactersThatHideOrBreakTextAreUnsafe() {
        for (ch in listOf('\n', '\t', '\u0000', '\u200b', '\u202e', '\u2028', '\u2029', '\ufeff')) assertTrue("%04x".format(ch.code), LocalDraft.unsafeCharacter(ch))
        for (ch in "aÅđ7 .’“—\u00a0한!") assertFalse("%04x".format(ch.code), LocalDraft.unsafeCharacter(ch))
    }
}
