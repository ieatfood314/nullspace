package ca.heeney.uplink

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The same chronological view as the page's Upcoming tab, without its unscheduled tasks.
 *  Kept separate from RemoteViews so ordering and date handling run in plain JVM tests. */
object Upcoming {
    data class Moment(val at: Long, val day: Int, val allDay: Boolean)

    data class Entry(
        val uid: String,
        val title: String,
        val moment: Moment?,
        val place: String?,
        val placeSet: Boolean,
        val leaving: Boolean,
        val priority: Int,
        val createdAt: Long,
    )

    data class Presentation(val day: String, val time: String)

    fun entries(
        items: List<Store.Rec>,
        places: List<Store.Rec>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<Entry> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val placeById = places.associateBy { it.uid }
        return items.asSequence()
            .filter { it.data.optString("type") != "note" && it.data.optLong("done_at") <= 0 }
            .map { task ->
                val d = task.data
                val placeId = d.optString("place")
                val place = placeById[placeId]
                Entry(
                    task.uid,
                    d.optString("title").ifBlank { "Untitled" },
                    moment(d, today, zone),
                    if (placeId.isBlank()) null else place?.data?.optString("name")?.ifBlank { null } ?: "a place",
                    place?.data?.has("lat") == true && !place.data.isNull("lat"),
                    d.optString("place_on") == "leave",
                    d.optInt("priority"),
                    d.optLong("created_at"),
                )
            }
            .filter { it.moment != null || it.place != null }
            .sortedWith(
                compareBy<Entry> { it.moment?.at ?: Long.MAX_VALUE }
                    .thenByDescending { it.priority }
                    .thenByDescending { it.createdAt }
                    .thenBy { it.uid },
            )
            .toList()
    }

    /** A late due date wins; otherwise use the earliest due/reminder from today on, then the
     *  due date or reminder in the past. Date-only dues sort after that day's timed tasks. */
    private fun moment(d: JSONObject, today: LocalDate, zone: ZoneId): Moment? {
        val dueString = d.optString("due")
        val due = dueMoment(dueString, today, zone)
        val reminderSeconds = d.optLong("remind_at")
        val reminder = if (reminderSeconds > 0) {
            val date = Instant.ofEpochSecond(reminderSeconds).atZone(zone).toLocalDate()
            Moment(reminderSeconds * 1000, dayOffset(today, date), false)
        } else null
        if (due != null && due.day < 0) return due
        return listOfNotNull(due, reminder).filter { it.day >= 0 }.minByOrNull { it.at } ?: due ?: reminder
    }

    private fun dueMoment(value: String, today: LocalDate, zone: ZoneId): Moment? {
        if (value.isBlank()) return null
        return try {
            if (value.length == 10) {
                val date = LocalDate.parse(value)
                Moment(date.atTime(LocalTime.MAX).atZone(zone).toInstant().toEpochMilli(), dayOffset(today, date), true)
            } else {
                val local = LocalDateTime.parse(value)
                Moment(local.atZone(zone).toInstant().toEpochMilli(), dayOffset(today, local.toLocalDate()), false)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun dayOffset(today: LocalDate, date: LocalDate): Int =
        (date.toEpochDay() - today.toEpochDay()).toInt()

    fun presentation(entry: Entry, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Presentation {
        val moment = entry.moment
        if (moment == null) {
            val where = if (entry.placeSet) entry.place else "${entry.place} (not set)"
            return Presentation(if (entry.leaving) "When you leave" else "When you arrive", (if (entry.leaving) "Leaving " else "At ") + where)
        }
        val date = Instant.ofEpochMilli(moment.at).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val day = when (val offset = dayOffset(today, date.toLocalDate())) {
            0 -> "Today"
            1 -> "Tomorrow"
            -1 -> "Yesterday"
            in 2..6 -> date.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()))
            else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
        }
        return Presentation(day, if (moment.allDay) "All day" else date.format(DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())))
    }
}
