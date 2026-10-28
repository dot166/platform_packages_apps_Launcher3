package com.android.launcher3.nexus.bottombar.provider

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.icu.text.DateFormat
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import android.text.format.DateFormat.is24HourFormat
import com.android.launcher3.R
import com.android.launcher3.nexus.bottombar.lawnchair.BlankActivity
import com.android.launcher3.nexus.bottombar.lawnchair.util.broadcastReceiverFlow
import com.android.launcher3.nexus.bottombar.model.SmartspaceIconTextView
import com.android.launcher3.nexus.bottombar.model.SmartspaceTarget
import com.android.launcher3.nexus.bottombar.model.SmartspaceTimeFormat
import com.android.launcher3.nexus.bottombar.preference.SmartspacePrefStore
import io.github.dot166.jlib.app.CalendarModel
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import android.text.format.DateFormat as AndroidDateFormat

class CalendarProvider(context: Context) :
    SmartspaceDataSource(
        context,
        context.getString(R.string.smartspace_calendar),
        prefs.smartspaceCalendar,
    ) {
    val mCalendarModel: CalendarModel = CalendarModel(context, CalendarModel.Config(
        start = CalendarModel.Config.StartPoint.START_OF_DAY,
        end = CalendarModel.Config.EndPoint.NEXT_DAY,
        maxDays = Int.MAX_VALUE
    ))
    init {
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            mCalendarModel.startPolling()
        }
    }
    override suspend fun requiresSetup() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED

    override suspend fun startSetup(activity: Activity) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
        BlankActivity.startBlankActivityForResult(activity, intent)
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            mCalendarModel.startPolling()
        }
    }
    val prefs by SmartspacePrefStore
    override val internalTargets: Flow<List<SmartspaceTarget>> =
        combine(mCalendarModel.events, prefs.timeFormat.asFlow(), prefs.smartspaceCalendarLocation.asFlow(), broadcastReceiverFlow(context, IntentFilter(Intent.ACTION_TIME_TICK))) { events, timeFormat, showLocation, _ ->
            events.filter { it.isInCurrentTime() }.getSmartspaceTargets(timeFormat, showLocation)
        }

    fun List<CalendarModel.Event>.getSmartspaceTargets(timeFormat: SmartspaceTimeFormat, showLocation: Boolean) = map {
        it.getTarget(timeFormat, showLocation)
    }

    fun CalendarModel.Event.isInCurrentTime(): Boolean {
        val currentTime = System.currentTimeMillis()
        return when {
            start.toEpochMilli() < currentTime && end.toEpochMilli() < currentTime -> false // is in past
            else -> true
        }
    }

    fun CalendarModel.Event.getTarget(timeFormat: SmartspaceTimeFormat, showLocation: Boolean): SmartspaceTarget {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
        }
        val subComplication = location?.let {
            if (!showLocation || location!!.isBlank()) return@let null
            listOf(
                SmartspaceIconTextView(
                    Icon.createWithResource(
                        context, R.drawable.ic_target_calendar_location
                    ),
                    location!!,
                    location!!,
                )
            )
        } ?: listOf()
        val title = title.ifBlank {
            context.resources.getString(R.string.target_calendar_title_default)
        }.formatTitle(start)
        return SmartspaceTarget(
            "calendar_$id",
            Icon.createWithResource(context, R.drawable.ic_target_calendar),
            title,
            getSubtitle(timeFormat),
            intent = intent,
            tiles = subComplication,
            featureType = SmartspaceTarget.FeatureType.FEATURE_CALENDAR,
        )
    }

    private fun String.formatTitle(startTime: Instant): String {
        val now = ZonedDateTime.now().atStartOfMinute().toInstant()
        val minutes = if (!startTime.isBefore(now)) {
            Duration.between(now, startTime).toMinutes()
        } else 0
        return if (minutes in 1..60) {
            context.getString(
                R.string.target_calendar_title_with_time, this, minutes
            )
        } else {
            this
        }
    }

    private fun CalendarModel.Event.getSubtitle(timeFormat: SmartspaceTimeFormat): String {
        val now = LocalDateTime.now()
        val format: String = context.getString(
            when {
                timeFormat is SmartspaceTimeFormat.TwelveHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
                timeFormat is SmartspaceTimeFormat.TwentyFourHourFormat -> R.string.smartspace_icu_date_pattern_gregorian_time
                is24HourFormat(context) -> R.string.smartspace_icu_date_pattern_gregorian_time
                else -> R.string.smartspace_icu_date_pattern_gregorian_time_12h
            },
        )
        val dateFormat = DateFormat.getInstanceForSkeleton(format, Locale.getDefault())
        val startStr = dateFormat.format(Date.from(start))
        val endStr = dateFormat.format(Date.from(end))
        val startTime = start.atZone(ZoneId.systemDefault()).toLocalDateTime()
        val endTime = end.atZone(ZoneId.systemDefault()).toLocalDateTime()
        if (allDay) {
            return context.resources.getString(R.string.target_calendar_subtitle_all_day)
        }
        return when {
            startTime.isSameDay(now) && endTime.isSameDay(now) -> "$startStr – $endStr"
            startTime.isYesterday(now) -> {
                context.resources.getString(
                    R.string.target_calendar_subtitle_with_yesterday,
                    startStr,
                    endStr
                )
            }

            endTime.isTomorrow(now) -> {
                context.resources.getString(
                    R.string.target_calendar_subtitle_with_tomorrow,
                    startStr,
                    endStr
                )
            }

            startTime.isSameDay(now) -> {
                context.resources.getString(
                    R.string.target_calendar_subtitle_with_date_for_end,
                    start,
                    end.getDate(),
                    endStr,
                )
            }

            endTime.isSameDay(now) -> {
                context.resources.getString(
                    R.string.target_calendar_subtitle_with_date_for_start,
                    start.getDate(),
                    startStr,
                    endStr
                )
            }

            else -> "$startStr – $endStr"
        }
    }

    private fun LocalDateTime.isSameDay(other: LocalDateTime): Boolean {
        return year == other.year && dayOfYear == other.dayOfYear
    }

    private fun LocalDateTime.isYesterday(other: LocalDateTime): Boolean {
        return year == other.year && dayOfYear == other.dayOfYear - 1
    }

    private fun LocalDateTime.isTomorrow(other: LocalDateTime): Boolean {
        return year == other.year && dayOfYear == other.dayOfYear + 1
    }

    private fun Instant.getDate(): String {
        val format = AndroidDateFormat.getDateFormat(context)
        return format.format(Date.from(this))
    }

    fun ZonedDateTime.atStartOfMinute(): ZonedDateTime {
        return withSecond(0).withNano(0)
    }
}