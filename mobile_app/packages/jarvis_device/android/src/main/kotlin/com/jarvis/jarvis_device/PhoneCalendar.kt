package com.jarvis.jarvis_device

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import com.jarvis.jarvis_device.policy.CalendarAccess
import com.jarvis.jarvis_device.policy.CalendarEvent
import com.jarvis.jarvis_device.policy.ToolError
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Reads, adds and changes events. It never deletes any and never invites anyone. */
internal class PhoneCalendar(private val context: Context) : CalendarAccess {
    private val zone get() = ZoneId.systemDefault()

    override fun events(from: LocalDate, to: LocalDate): List<CalendarEvent> {
        context.require(Manifest.permission.READ_CALENDAR, "the calendar")
        val uri = Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uri, from.atStartOfDay(zone).toInstant().toEpochMilli())
        ContentUris.appendId(uri, to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
        val columns = arrayOf(
            Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END,
            Instances.EVENT_LOCATION, Instances.ALL_DAY, Instances.RRULE, Instances.ORGANIZER,
            Instances.OWNER_ACCOUNT,
        )
        val shown = "${Instances.VISIBLE} = 1"
        val owners = mutableMapOf<Long, String?>()
        val events = query(uri.build(), columns, shown, "${Instances.BEGIN} ASC") { row ->
            val allDay = row.getInt(5) != 0
            // All-day events are stored as whole days in UTC.
            val at = if (allDay) ZoneOffset.UTC else zone
            fun time(column: Int) =
                LocalDateTime.ofInstant(Instant.ofEpochMilli(row.getLong(column)), at)
            owners[row.getLong(0)] = row.getString(8)
            CalendarEvent(
                id = row.getLong(0), title = row.getString(1).orEmpty(),
                start = time(2), end = time(3), location = row.getString(4)?.ifBlank { null },
                isAllDay = allDay, repeats = !row.getString(6).isNullOrEmpty(),
                hasGuests = row.getString(7) != row.getString(8),
            )
        }
        val withGuests = eventsWithGuests(owners)
        return events.map { if (it.id in withGuests) it.copy(hasGuests = true) else it }
    }

    /** Events that include anyone besides the owner of the calendar. */
    private fun eventsWithGuests(owners: Map<Long, String?>): Set<Long> =
        owners.keys.chunked(500).flatMap { ids ->
            query(
                Attendees.CONTENT_URI, arrayOf(Attendees.EVENT_ID, Attendees.ATTENDEE_EMAIL),
                "${Attendees.EVENT_ID} IN (${ids.joinToString()})", null,
            ) { row -> row.getLong(0).takeIf { row.getString(1) != owners[it] } }
        }.filterNotNull().toSet()

    override fun addEvent(
        title: String, start: LocalDateTime, end: LocalDateTime, location: String?,
    ) {
        val values = values(title, start, end, location).apply {
            put(Events.CALENDAR_ID, ownCalendar())
            put(Events.EVENT_TIMEZONE, zone.id)
        }
        context.contentResolver.insert(Events.CONTENT_URI, values) ?: throw notSaved()
    }

    override fun changeEvent(
        event: CalendarEvent, title: String, start: LocalDateTime, end: LocalDateTime,
        location: String?,
    ) {
        context.require(Manifest.permission.WRITE_CALENDAR, "the calendar")
        val changed = context.contentResolver.update(
            ContentUris.withAppendedId(Events.CONTENT_URI, event.id),
            values(title, start, end, location), null, null,
        )
        if (changed != 1) throw notSaved()
    }

    private fun values(
        title: String, start: LocalDateTime, end: LocalDateTime, location: String?,
    ) = ContentValues().apply {
        put(Events.TITLE, title)
        put(Events.DTSTART, start.atZone(zone).toInstant().toEpochMilli())
        put(Events.DTEND, end.atZone(zone).toInstant().toEpochMilli())
        put(Events.EVENT_LOCATION, location)
    }

    /** The user's own main calendar, never one that is only shared with them. */
    private fun ownCalendar(): Long {
        context.require(Manifest.permission.WRITE_CALENDAR, "the calendar")
        context.require(Manifest.permission.READ_CALENDAR, "the calendar")
        val writable = "${Calendars.CALENDAR_ACCESS_LEVEL} = ${Calendars.CAL_ACCESS_OWNER}" +
            " AND ${Calendars.VISIBLE} = 1"
        val calendars = query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.IS_PRIMARY, Calendars.OWNER_ACCOUNT, Calendars.ACCOUNT_NAME),
            writable, "${Calendars._ID} ASC",
        ) { row -> row.getLong(0) to (row.getInt(1) == 1 || row.getString(2) == row.getString(3)) }
        return (calendars.firstOrNull { it.second } ?: calendars.firstOrNull())?.first
            ?: throw ToolError("no_calendar", "There is no calendar on this phone I can add to.")
    }

    private fun <T> query(
        uri: Uri, columns: Array<String>, where: String, order: String?, read: (Cursor) -> T,
    ): List<T> {
        val rows = context.contentResolver.query(uri, columns, where, null, order)
            ?: throw ToolError("no_calendar", "I could not read your calendar.")
        return rows.use { generateSequence { if (it.moveToNext()) read(it) else null }.toList() }
    }

    private fun notSaved() = ToolError("not_saved", "The calendar did not save that.")
}
