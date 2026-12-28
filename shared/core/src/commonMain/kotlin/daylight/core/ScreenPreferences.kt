package daylight.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** Sleep from [start] to [end], usually past midnight. */
@Serializable data class SleepHours(val start: String, val end: String) {
    fun validate() {
        require(listOf(start, end).all { it.length == 5 } && LocalTime.parse(start) != LocalTime.parse(end)) { "Choose when you go to sleep and when you get up." }
    }
}
@Serializable data class Routine(val morning: Boolean = false, val evening: Boolean = false)

/** How the person arranged the app. Only what they chose is kept, and a value this version doesn't know counts as not
 * chosen, so nothing here can stop a library or a backup from opening. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class ScreenPreferences(
    @EncodeDefault(NEVER) val openingTab: String? = null, @EncodeDefault(NEVER) val sections: List<String> = emptyList(),
    @EncodeDefault(NEVER) val sleepHours: SleepHours? = null,
    @EncodeDefault(NEVER) val weekday: Routine = Routine(), @EncodeDefault(NEVER) val weekend: Routine = Routine(),
    @EncodeDefault(NEVER) val swipeRight: String? = null, @EncodeDefault(NEVER) val swipeLeft: String? = null
)
/** What belongs to one phone: its screen and what is folded on it. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class PhonePreferences(
    @EncodeDefault(NEVER) val density: String? = null, @EncodeDefault(NEVER) val collapsed: Map<String, Boolean> = emptyMap()
)

/** Every preference with its default filled in. [collapsed] is null while the person has not folded or opened that
 * section, so the screen decides. [today] is the routine for the day it is. */
@Serializable data class AppPreferences(
    val openingTab: String, val sections: List<TodaySection>, val workHours: WorkHours?, val sleepHours: SleepHours?,
    val weekday: Routine, val weekend: Routine, val today: Routine, val swipeRight: String, val swipeLeft: String, val density: String
) {
    companion object {
        val tabs = listOf("today", "inbox", "lists", "plan", "track")
        val sections = listOf("next", "routine", "overdue", "missed", "allDay", "timeline", "unscheduled")
        val swipes = listOf("complete", "file", "schedule", "delete", "none")
        val densities = listOf("comfortable", "compact")

        fun of(preferences: Preferences, phone: PhonePreferences, date: LocalDate): AppPreferences = with(preferences.screen) {
            AppPreferences(openingTab.takeIf { it in tabs } ?: tabs.first(), order(sections).map { TodaySection(it, phone.collapsed[it]) },
                preferences.workHours, sleepHours?.takeIf { runCatching(it::validate).isSuccess }, weekday, weekend,
                if (date.weekday() in 2..6) weekday else weekend, swipeRight.takeIf { it in swipes } ?: "file",
                swipeLeft.takeIf { it in swipes } ?: "schedule", phone.density.takeIf { it in densities } ?: densities.first())
        }

        /** A section that was not there when the order was saved comes after the one it normally follows. */
        fun order(saved: List<String>): List<String> {
            val order = saved.filter { it in sections }.distinct().toMutableList()
            if (order.isEmpty()) return sections
            sections.forEachIndexed { i, section -> if (section !in order) order.add(if (i == 0) 0 else order.indexOf(sections[i - 1]) + 1, section) }
            return order
        }
    }
}
@Serializable data class TodaySection(val id: String, val collapsed: Boolean?)

/** One side of Now & Next: work until [end], or a deadline at [start]. A locked Private one has only its time. */
@Serializable data class NextItem(val taskId: String?, val occurrenceId: String?, val title: String?, val locked: Boolean,
    val kind: String, val start: Long, val end: Long?)
/** For a widget. It stays true until [until]; read it again then, and after any change. */
@Serializable data class NowAndNext(val now: NextItem?, val next: NextItem?, val until: Long)
