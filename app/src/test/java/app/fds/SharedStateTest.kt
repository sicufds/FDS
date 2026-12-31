package app.fds

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SharedStateTest {
    /** 崩溃是怎么来的：页面开始画之后才建的状态，页面一读就出错；先建好的没事。 */
    @Test fun lateStateBreaksThePage() {
        val early = mutableStateOf(1); val page = Snapshot.takeSnapshot(); val late = mutableStateOf(2)
        try { page.enter { assertEquals(1, early.value); assertThrows(IllegalStateException::class.java) { late.value } } } finally { page.dispose() }
    }

    /** 源码里每个放着共用界面状态的对象，都要在 SharedState 里。 */
    @Test fun everySharedStateIsLoadedFirst() {
        val root = listOf(File("src/main/java/app/fds"), File("app/src/main/java/app/fds")).first { it.isDirectory }
        val listed = File(root, "SharedState.kt").readText()
        val top = Regex("^(?:(?:@\\w+(?:\\([^)]*\\))?|internal|private|public|data|sealed|abstract|open|enum)\\s+)*(object|class|interface|fun)\\s+(\\w+)")
        val state = Regex("mutable(State|Int|Long|Float|Double)\\w*Of"); val found = ArrayList<String>()
        for (f in root.walkTopDown().filter { it.extension == "kt" && it.name != "SharedState.kt" }) { var kind = ""; var name = ""; var companion = false
            for (l in f.readLines()) { top.find(l)?.let { kind = it.groupValues[1]; name = it.groupValues[2]; companion = false }
                if (Regex("^    \\S.*companion object|^    companion object").containsMatchIn(l)) companion = true
                if (!state.containsMatchIn(l) || "remember" in l || l.startsWith("import")) continue
                val indent = l.length - l.trimStart().length
                if (indent == 0) found.add(Regex("(?:val|var)\\s+(\\w+)").find(l)!!.groupValues[1]) else if (kind == "object" && indent == 4 || companion && indent <= 8) found.add(name) } }
        assertTrue(found.toString(), found.size > 15)
        assertEquals("没有登记的共用状态", emptyList<String>(), found.distinct().filterNot { Regex("\\b$it\\b").containsMatchIn(listed) })
    }
}
