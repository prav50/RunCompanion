package app.runcompanion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import app.runcompanion.R
import app.runcompanion.core.EngineStatus
import app.runcompanion.core.Planner
import app.runcompanion.ui.MainActivity

/**
 * The ongoing workout notification (spec section 9, decision 8). Shows on the lock screen with a
 * live countdown to the next change and Pause / Skip / End buttons. Phase 3 upgrades it to a Live Update.
 */
class WorkoutNotification(private val context: Context) {

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Workout in progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows the current segment while a workout runs"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, "Workout alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Asks you to reopen the app if a workout was interrupted"
            }
        )
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(title: String, action: String, code: Int): Notification.Action {
        val pi = PendingIntent.getService(
            context, code, Intent(context, WorkoutService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_run), title, pi).build()
    }

    fun build(workoutName: String, status: EngineStatus?, speed: Int, starting: Int? = null): Notification {
        val b = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_run)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_WORKOUT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openApp())
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)

        val testTag = if (speed > 1) " · TEST ${speed}×" else ""
        val cur = status?.current
        if (starting != null || cur == null) {
            b.setContentTitle("Starting $workoutName$testTag")
            b.setContentText(if (starting != null) "Starting in $starting…" else "Getting ready…")
            return b.build()
        }

        val repeat = if (cur.repeatCount != null && cur.repeatCount > 1) " · ${cur.repeatNumber}/${cur.repeatCount}" else ""
        b.setContentTitle("${cur.segment.name}$repeat$testTag")
        val next = status.next?.let { "Next: ${it.segment.name} ${Planner.shortDuration(it.durationMs)}" } ?: "Last segment"
        if (status.paused) {
            b.setContentText("Paused · ${Planner.clock(status.segmentRemainingMs)} left · $next")
            b.addAction(action("Resume", WorkoutService.ACTION_RESUME, 1))
        } else {
            b.setContentText("$next · ${Planner.elapsedClock(status.activeMs)} elapsed")
            // Live countdown to the end of the segment, drawn by the system: no per-second updates needed.
            b.setUsesChronometer(true)
            b.setChronometerCountDown(true)
            b.setWhen(System.currentTimeMillis() + status.segmentRemainingMs / speed)
            b.setShowWhen(true)
            b.addAction(action("Pause", WorkoutService.ACTION_PAUSE, 2))
        }
        b.addAction(action("Skip", WorkoutService.ACTION_SKIP, 3))
        b.addAction(action("End", WorkoutService.ACTION_END, 4))
        return b.build()
    }

    fun update(n: Notification) = manager.notify(ID, n)

    /** Shown if Android won't let the service restart itself in the foreground after being killed. */
    fun showResumePrompt() {
        manager.notify(
            ALERT_ID,
            Notification.Builder(context, ALERT_CHANNEL)
                .setSmallIcon(R.drawable.ic_run)
                .setContentTitle("Workout interrupted")
                .setContentText("Tap to carry on where you left off")
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build()
        )
    }

    fun cancelResumePrompt() = manager.cancel(ALERT_ID)

    companion object {
        const val CHANNEL = "workout"
        const val ALERT_CHANNEL = "alerts"
        const val ID = 1
        const val ALERT_ID = 2
    }
}
