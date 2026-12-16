package com.example.guard

import com.example.model.GuardConfig
import com.example.model.GuardWindowMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

data class WindowEvaluation(
    val isActiveNow: Boolean,
    val isExpiredOneShot: Boolean,
    val statusDetail: String
)

object GuardWindowEvaluator {

    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val clamped = ((minuteOfDay % 1440) + 1440) % 1440
        val h = clamped / 60
        val m = clamped % 60
        return String.format(Locale.US, "%02d:%02d", h, m)
    }

    fun computeUntilEpochMs(untilMinuteOfDay: Int, nowMs: Long = System.currentTimeMillis()): Long {
        val zone = ZoneId.systemDefault()
        val nowDt = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDateTime()
        val targetTime = LocalTime.of((untilMinuteOfDay / 60) % 24, untilMinuteOfDay % 60)
        var targetDt = LocalDateTime.of(nowDt.toLocalDate(), targetTime)
        if (!targetDt.isAfter(nowDt)) {
            targetDt = targetDt.plusDays(1)
        }
        return targetDt.atZone(zone).toInstant().toEpochMilli()
    }

    fun evaluate(config: GuardConfig, nowMs: Long = System.currentTimeMillis()): WindowEvaluation {
        if (!config.armed) {
            return WindowEvaluation(
                isActiveNow = false,
                isExpiredOneShot = false,
                statusDetail = "Guard disarmed"
            )
        }

        return when (config.windowMode) {
            GuardWindowMode.CONTINUOUS_24_7 -> {
                WindowEvaluation(
                    isActiveNow = true,
                    isExpiredOneShot = false,
                    statusDetail = "24/7 Continuous monitoring"
                )
            }

            GuardWindowMode.DAILY_WINDOW -> {
                val zone = ZoneId.systemDefault()
                val nowTime = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalTime()
                val nowMin = nowTime.hour * 60 + nowTime.minute
                val start = ((config.startMinuteOfDay % 1440) + 1440) % 1440
                val end = ((config.endMinuteOfDay % 1440) + 1440) % 1440

                val active = when {
                    start == end -> true
                    start < end -> nowMin in start until end
                    else -> nowMin >= start || nowMin < end // Cross-midnight range (e.g. 23:00 -> 06:00)
                }

                val windowLabel = "${formatMinuteOfDay(start)} – ${formatMinuteOfDay(end)}"
                val detail = if (active) {
                    "Active inside daily window ($windowLabel)"
                } else {
                    val minsUntilStart = if (start >= nowMin) start - nowMin else (1440 - nowMin) + start
                    val h = minsUntilStart / 60
                    val m = minsUntilStart % 60
                    "Standby until $windowLabel (starts in ${h}h ${m}m)"
                }

                WindowEvaluation(
                    isActiveNow = active,
                    isExpiredOneShot = false,
                    statusDetail = detail
                )
            }

            GuardWindowMode.COUNTDOWN, GuardWindowMode.UNTIL_CLOCK_TIME -> {
                val targetMs = config.activeUntilEpochMs
                if (targetMs <= 0L) {
                    WindowEvaluation(
                        isActiveNow = false,
                        isExpiredOneShot = true,
                        statusDetail = "Timer not set"
                    )
                } else if (nowMs < targetMs) {
                    val remSec = ((targetMs - nowMs) / 1000L).coerceAtLeast(0L)
                    val h = remSec / 3600L
                    val m = (remSec % 3600L) / 60L
                    val s = remSec % 60L
                    val formatted = String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                    WindowEvaluation(
                        isActiveNow = true,
                        isExpiredOneShot = false,
                        statusDetail = "Active • $formatted remaining"
                    )
                } else {
                    WindowEvaluation(
                        isActiveNow = false,
                        isExpiredOneShot = true,
                        statusDetail = "Scheduled timer completed"
                    )
                }
            }
        }
    }
}
