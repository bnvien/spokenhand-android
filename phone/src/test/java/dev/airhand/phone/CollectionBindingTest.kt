package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The same fixtures by evidence alone and in the whole. Real loop, gate, executor and book. */
internal class CollectionBindingTest {
    private val goal = "Compare the opening hours"
    private val savedAt = listOf(5,10,15,20,25,30)
    private val expected = savedAt.map { "Directory | Source $it closes at six." }
    private val empty = PhoneResearch.Selection("collect","",emptyList())

    private inner class Trial(val mode: String, val replace: Boolean = false, val prefix: Int = 33,
                              val invalid: String = "", val stream: Boolean = true) : Brain, Hands {
        val tried = mutableListOf<Act>()
        val events = mutableListOf<String>()
        val checked = mutableListOf<List<*>>()
        val memory = SessionActions().apply { keepApp("clock","Clock (One)") }
        var tick = 0L
        var d = 0
        var sourceNames: Any? = null
        var nextLimit = -1
        var first = ""
        var second = ""
        var rejection: Any? = null
        var seenHistory: Act? = null
        val book = PhoneResearch()
        val loop = AgentLoop(this,this,AccessWindow.agent({0L}){true},research=book,actions=memory,onResearch={
            events += it
            if (d==prefix+1 && it.startsWith("mode=collect") && mode=="launcher")
                memory.keepApp("clock","Clock (Two)")
        })
        override val info = EngineInfo(Part.BRAIN,"synthetic","Synthetic",runs=Runs.PHONE)
        override fun apps() = listOf("Directory","Clock (One)","Clock (Two)")
        override fun observe(): ScreenView {
            val n = tried.size + 1
            val app = if (mode=="launcher") "fiction.launcher" else "fiction.directory"
            val items = if (n <= prefix) listOf(
                ScreenItem(1,"text","Source $n closes at six.",area=listOf(10,20,900,80)),
                ScreenItem(2,"button","Next",tappable=true,area=listOf(10,110,300,250)))
            else {
                val row = ScreenItem(1,"row",if (mode=="outer" || mode=="nested") "Book now" else "Harbor",
                    tappable=true,area=listOf(0,100,990,500))
                val label = when(mode) { "child" -> "Sign in"; "launcher" -> "Clock"; else -> "Search" }
                val icon = ScreenItem(2,if(mode=="launcher") "tab" else "button", label, tappable=true,
                    id=if (mode=="plain" || mode=="launcher") "item" else "thumbnail",
                    area=listOf(30,160,160,320), within=if(mode=="nested") 4 else 1,
                    rowInfo=if (invalid=="clip") RowInfo("$label for the complete listing", "", "", false) else null)
                val note = ScreenItem(3,"text", "New line from selection",area=listOf(20,610,900,700))
                listOf(row,icon,note) + if (mode=="nested") listOf(row.copy(ref=4, text="Harbor", id="avatar",
                    area=listOf(10,120,400,430))) else emptyList()
            }
            return ScreenView(app,"Directory",items,id=++tick,window="$app#41",
                cut=if (invalid=="clip" && n>prefix) setOf(2) else emptySet())
        }
        override fun perform(act: Act, view: ScreenView): Done {
            tried += act
            return Done.Changed(observe())
        }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision = error("speculation")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            d++
            if (d<=prefix) {
                val sel = if (d in savedAt) empty.copy(source="A$d",refs=listOf(1)) else empty
                return Decision(Act.Tap(2),"Next",research=sel)
            }
            if (d==prefix+1) {
                val refs = when (invalid) { "missing" -> listOf(991); "clip" -> listOf(2); else -> listOf(3) }
                val step = Decision(Act.Tap(2),"Inspect",research=empty.copy(source=if (replace) "A5" else "New",refs=refs))
                val other = step.copy(act=Act.Tap(1))
                first = AgentGate.classify(view,apps,step).toString()
                val gate = AgentGate.classify(view,apps,other)
                second = if (gate is AgentGate.Check.Review) gate.action.kind.name else gate.javaClass.simpleName
                if (mode=="outer") assertEquals("BUY",second)
                if (stream) progress.first(step.copy(research=null))
                assertEquals(prefix,tried.size)
                if (mode=="stop") loop.stop()
                if (mode=="correct") assertTrue(loop.update("Compare the buses instead"))
                return step
            }
            check(d==prefix+2)
            if (prefix > 0) checked += view.research?.get("untrusted_sources") as List<*>
            sourceNames = view.research?.get("observed")
            rejection = view.research?.get("last_rejection")
            nextLimit = book.limit
            seenHistory = history.lastOrNull()?.decision?.act
            return if (prefix==0 || mode=="correct") Decision(Act.Ask("Which directory?"),"Ask")
                else Decision(Act.Finish("Six.","Sources"),"Answer",research=empty)
        }
        fun exercise() {
            val result = loop.start(goal,"bound")
            println("BIND "+EngineJson.write(mapOf("case" to "$mode/$prefix/$replace/$invalid/$stream","proposals" to d,
                "attempts" to tried.size,"target" to tried.getOrNull(prefix)?.toString(),"first" to first,"row" to second,
                "state" to result.state.name,"observed" to sourceNames,"checked" to checked,"limit" to nextLimit,
                "rejection" to rejection,"events" to events.takeLast(5))))
            val allowed = mode in listOf("approved","plain","launcher") && invalid!="missing"
            val keeps = allowed && invalid.isEmpty()
            assertEquals(List(prefix) { Act.Tap(2) },tried.take(prefix))
            assertEquals(prefix + if (allowed) 1 else 0, tried.size)
            if (mode=="stop") {
                assertEquals(AgentState.STOPPED,result.state)
                assertTrue(checked.isEmpty())
                return
            }
            assertEquals(if(prefix==0 || mode=="correct") AgentState.ASK else AgentState.FINISH,result.state)
            if (allowed) {
                val expectedTarget = if (mode=="launcher") Act.OpenApp("Clock (One)") else Act.Tap(2)
                assertEquals(expectedTarget,tried.last())
                assertEquals(expectedTarget,seenHistory)
            }
            if (mode=="correct") {
                assertEquals(emptyList<String>(),sourceNames)
                return
            }
            if (invalid.isNotEmpty()) assertEquals(if(invalid=="clip") "incomplete" else "missing_row",rejection)
            val beforeLabels = if(prefix==0) emptyList() else savedAt.map { "A$it" }
            val labels = if(keeps && !replace) beforeLabels+"New" else beforeLabels
            assertEquals(labels,sourceNames)
            val next = "Directory | New line from selection"
            if (prefix>0) {
                val lines = when { !keeps -> expected; replace -> listOf(next)+expected.drop(1); else -> expected+next }
                assertEquals(listOf(lines),checked)
            } else assertTrue(checked.isEmpty())
            assertEquals(AgentLoop.MAX_DECISIONS,nextLimit)
            if (mode in listOf("child","outer","nested") && invalid.isEmpty())
                assertEquals(1,events.count { "blocked=Tap" in it })
        }
    }

    @Test fun clippedApproved() = Trial("approved",invalid="clip").exercise()
    @Test fun stop() = Trial("stop",prefix=0,stream=false).exercise()
    @Test fun correction() = Trial("correct",prefix=0,stream=false).exercise()
}
