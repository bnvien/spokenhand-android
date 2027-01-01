package dev.airhand.phone

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/** For a paid measurement on a computer (a script that is not in this repository): the app's own question for each line of words. Does nothing without its variable. */
class EarlyAppFixture {
    @Test fun write() {
        val from = System.getenv("AIRHAND_EARLY_CASES")
        assumeTrue(from != null)
        val file = checkNotNull(EngineJson.read(File(checkNotNull(from)).readText()))
        val apps = (file["apps"] as List<*>).map { it as String }
        for (model in QuickModel.entries) File("$from.${model.name.lowercase()}.out").writeText((file["cases"] as List<*>).joinToString("\n") {
            val case = it as Map<*, *>
            EngineJson.write(EarlyApp.body(case["words"] as String, case["front"] as String, apps, model))
        })
    }
}
