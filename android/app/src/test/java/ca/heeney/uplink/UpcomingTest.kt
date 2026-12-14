package ca.heeney.uplink

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class UpcomingTest {
    private val zone = ZoneId.of("America/Edmonton")
    private val now = LocalDateTime.parse("2026-12-10T12:00:00").atZone(zone).toInstant().toEpochMilli()

    private fun task(uid: String, title: String = uid, data: JSONObject.() -> Unit = {}): Store.Rec {
        val d = JSONObject().put("type", "task").put("title", title).put("created_at", 100L)
        d.data()
        return Store.Rec("item", uid, d, 1L, false)
    }

    private fun at(value: String): Long = LocalDateTime.parse(value).atZone(zone).toEpochSecond()

    @Test fun matchesTheUpcomingOrdering() {
        val items = listOf(
            task("anytime"),
            task("done") { put("due", "2026-12-09"); put("done_at", 1L) },
            task("note") { put("type", "note"); put("due", "2026-12-10") },
            task("tomorrow") { put("due", "2026-12-11T09:00") },
            task("all-day") { put("due", "2026-12-10") },
            task("reminder") { put("remind_at", at("2026-12-10T13:00")) },
            task("late") { put("due", "2026-12-09"); put("remind_at", at("2026-12-20T09:00")) },
            task("timed") { put("due", "2026-12-10T18:00") },
        )
        val got = Upcoming.entries(items, emptyList(), now, zone)
        assertEquals(listOf("late", "reminder", "timed", "all-day", "tomorrow"), got.map { it.uid })
        assertTrue(got.first().moment!!.day < 0)
        assertTrue(got.single { it.uid == "all-day" }.moment!!.allDay)
    }

    @Test fun earliestCandidateFromTodayWins() {
        val both = task("both") {
            put("due", "2026-12-15T09:00")
            put("remind_at", at("2026-12-11T08:30"))
        }
        val later = task("later") { put("due", "2026-12-12T09:00") }
        val got = Upcoming.entries(listOf(later, both), emptyList(), now, zone)
        assertEquals(listOf("both", "later"), got.map { it.uid })
        assertEquals(at("2026-12-11T08:30") * 1000, got.first().moment!!.at)
    }

    @Test fun placeRemindersFollowDatedTasks() {
        val place = Store.Rec("place", "home", JSONObject().put("name", "Home").put("lat", 53.5), 1L, false)
        val unset = Store.Rec("place", "work", JSONObject().put("name", "Work"), 1L, false)
        val items = listOf(
            task("home") { put("place", "home"); put("priority", 2) },
            task("work") { put("place", "work"); put("place_on", "leave"); put("priority", 1) },
            task("dated") { put("due", "2026-12-20") },
        )
        val got = Upcoming.entries(items, listOf(place, unset), now, zone)
        assertEquals(listOf("dated", "home", "work"), got.map { it.uid })
        assertEquals(Upcoming.Presentation("When you arrive", "At Home"), Upcoming.presentation(got[1], now, zone))
        assertEquals(Upcoming.Presentation("When you leave", "Leaving Work (not set)"), Upcoming.presentation(got[2], now, zone))
    }

    @Test fun formatsDaysAndTimes() {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
        val today = task("today") { put("due", "2026-12-10T15:04") }
        val tomorrow = task("tomorrow") { put("due", "2026-12-11") }
        val nextWeek = task("next-week") { put("due", "2026-12-18T09:00") }
        val late = task("late") { put("due", "2026-12-09T09:00") }
        val got = Upcoming.entries(listOf(today, tomorrow, nextWeek, late), emptyList(), now, zone).associateBy { it.uid }
        assertEquals(Upcoming.Presentation("Today", "15:04"), Upcoming.presentation(got.getValue("today"), now, zone))
        assertEquals(Upcoming.Presentation("Tomorrow", "All day"), Upcoming.presentation(got.getValue("tomorrow"), now, zone))
        assertEquals(Upcoming.Presentation("Fri 18 Dec", "09:00"), Upcoming.presentation(got.getValue("next-week"), now, zone))
        assertEquals(Upcoming.Presentation("Yesterday", "09:00"), Upcoming.presentation(got.getValue("late"), now, zone))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test fun invalidDatesAndMissingPlacesAreSafe() {
        val bad = task("bad") { put("due", "not-a-date") }
        val missing = task("missing") { put("place", "deleted-place") }
        val got = Upcoming.entries(listOf(bad, missing), emptyList(), now, zone)
        assertEquals(listOf("missing"), got.map { it.uid })
        assertEquals("At a place (not set)", Upcoming.presentation(got.single(), now, zone).time)
    }
}
