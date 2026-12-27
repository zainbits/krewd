package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The same cases as the web's projects.test.ts. */
class ProjectsTest {
    private val krewd = Project("k", "Krewd")
    private val shed = Project("s", "Garden shed")
    private val all = listOf(Project("e", "Lisbon"), krewd, shed)

    /** A chat last active at [hour] of the 27th, or on the 26th. */
    private fun chat(id: String, hour: Int?, more: String = "{}") = SessionInfo.from(
        JSONObject("""{"engine":"claude","status":"idle"}""").also { o -> JSONObject(more).let { m -> m.keys().forEach { k -> o.put(k, m.get(k)) } } }
            .put("id", id).put("title", id).put("updated_at", if (hour == null) "2026-12-26T12:00:00+00:00" else "2026-12-27T%02d:00:00+00:00".format(hour)),
    )

    private fun group(list: List<SessionInfo>, projects: List<Project>? = all, needing: Set<String> = emptySet()) = homeGroups(list, needing, projects) { it.startsWith("2026-12-27") }

    private fun ids(list: List<SessionInfo>) = list.joinToString(" ") { it.id }

    @Test
    fun aChatShowsInOnePlace() {
        val g = group(
            listOf(
                chat("work", 9, """{"status":"running","unread":true,"pinned":true,"project_id":"k"}"""),
                chat("new", 8, """{"unread":true,"pinned":true,"project_id":"k"}"""),
                chat("in", 7, """{"project_id":"k"}"""), chat("pin", 6, """{"pinned":true}"""), chat("now", 5), chat("old", null),
            ),
        )
        assertEquals(listOf("work", "new", "pin", "now", "old"), listOf(g.working, g.unread, g.pinned, g.today, g.earlier).map(::ids))
        val p = g.projects.single()
        assertEquals(listOf("Krewd", "in", "work new", 1, 1), listOf(p.project.name, ids(p.chats), ids(p.above), p.working, p.unread))
        assertEquals("1 working and 1 unread", p.aboveWords)
    }

    @Test
    fun aPinnedChatIsFirstInItsProject() {
        val g = group(listOf(chat("a", 9, """{"project_id":"k"}"""), chat("b", 8, """{"project_id":"k"}"""), chat("p", null, """{"pinned":true,"project_id":"k"}""")))
        assertEquals("p a b", ids(g.projects[0].chats))
        assertEquals(0, g.pinned.size)
    }

    @Test
    fun theLatestActivityIsFirst() {
        val g = group(listOf(chat("k1", 7, """{"project_id":"k"}"""), chat("s1", 5, """{"project_id":"s"}"""), chat("s2", 9, """{"project_id":"s","unread":true}""")))
        assertEquals(listOf("Garden shed", "Krewd"), g.projects.map { it.project.name })
    }

    @Test
    fun aProjectWithoutChatsIsNotOnHome() {
        assertEquals(0, group(listOf(chat("a", 9))).projects.size)
        assertEquals(0, group(listOf(chat("a", 9, """{"project_id":"k","archived":true}"""))).projects.size)
        val p = group(listOf(chat("a", 9, """{"project_id":"k","status":"running"}"""))).projects.single()
        assertEquals(listOf("Krewd", 0, 1), listOf(p.project.name, p.chats.size, p.above.size))
    }

    @Test
    fun aChatWaitingForAnOkCountsAsWorking() {
        val g = group(listOf(chat("a", 9, """{"status":"waiting","project_id":"k"}"""), chat("b", 8, """{"status":"running","project_id":"k"}""")), needing = setOf("a"))
        assertEquals("b", ids(g.working))
        assertEquals("a b" to 2, ids(g.projects[0].above) to g.projects[0].working)
    }

    @Test
    fun aDeletedProjectAndAnOlderServerLeaveTheNormalList() {
        val list = listOf(chat("a", 9, """{"project_id":"gone"}"""), chat("p", 8, """{"project_id":"gone","pinned":true}"""))
        for (projects in listOf(all, null)) {
            val g = group(list, projects)
            assertEquals(Triple("a", "p", 0), Triple(ids(g.today), ids(g.pinned), g.projects.size))
        }
    }

    @Test
    fun namesAreTheSameWhateverTheirCapitalsAndSpaces() {
        assertEquals(shed, namedProject(" garden  SHED ", all))
        assertEquals(shed, namedProject("gardenshed", all))
        assertNull(namedProject("Garden-shed", all))
        assertNull(namedProject("", all))
    }

    @Test
    fun theSheetListsTheOnesOnHomeFirst() {
        val list = listOf(chat("a", 9, """{"project_id":"s"}"""), chat("b", 8, """{"project_id":"s","unread":true}"""), chat("c", 7, """{"project_id":"k"}"""))
        assertEquals(listOf("Garden shed" to 2, "Krewd" to 1, "Lisbon" to 0), projectChoices(list, all).map { it.first.name to it.second })
    }

    @Test
    fun routineRunsAndTheManagerHaveNone() {
        assertEquals(true, canHaveProject(chat("a", 9), all))
        assertEquals(false, canHaveProject(chat("a", 9, """{"run_chat":true}"""), all))
        assertEquals(false, canHaveProject(chat("a", 9, """{"manager":true}"""), all))
        assertEquals(false, canHaveProject(chat("a", 9), null))
    }
}
