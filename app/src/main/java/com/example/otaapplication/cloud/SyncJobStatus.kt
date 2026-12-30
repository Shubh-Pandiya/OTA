package com.example.otaapplication.cloud

import android.app.job.JobScheduler
import android.app.job.JobScheduler.*
import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.work.WorkManager
import java.util.concurrent.ExecutionException

internal object SyncJobStatus {
    // WorkManager stores its WorkInfo ID in the extras of its JobScheduler job.
    private const val WORK_SPEC_ID = "EXTRA_WORK_SPEC_ID"

    fun describe(context: Context): List<String> {
        val workIds = try {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(CatalogSyncWorker.UNIQUE_NAME).get()
                .filterNot { it.state.isFinished }.mapTo(hashSetOf()) { it.id.toString() }
        } catch (e: ExecutionException) {
            Log.w("SyncJobStatus", "Could not read the background sync schedule", e)
            return listOf("Android scheduling details are unavailable")
        }
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return emptyList()
        val batterySaver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        return scheduler.pendingJobsInAllNamespaces.flatMap { (namespace, jobs) ->
            val scopedScheduler = if (namespace.isNullOrBlank()) scheduler else scheduler.forNamespace(namespace)
            jobs.filter { it.extras.getString(WORK_SPEC_ID) in workIds }.flatMap { job ->
                scopedScheduler.getPendingJobReasons(job.id).asSequence().mapNotNull { label(it, batterySaver) }.toList()
            }
        }.distinct()
    }

    fun label(reason: Int, batterySaver: Boolean): String? = when (reason) {
        PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY -> "Waiting for a network connection"
        PENDING_JOB_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "Battery is low"
        PENDING_JOB_REASON_CONSTRAINT_CHARGING -> "Waiting for the phone to charge"
        PENDING_JOB_REASON_CONSTRAINT_STORAGE_NOT_LOW -> "Phone storage is low"
        PENDING_JOB_REASON_APP_STANDBY, PENDING_JOB_REASON_BACKGROUND_RESTRICTION, PENDING_JOB_REASON_QUOTA ->
            "Android is limiting this app's background work"
        PENDING_JOB_REASON_DEVICE_STATE ->
            if (batterySaver) "Android is limiting background work (Battery Saver is on)" else "Android is limiting background work"
        PENDING_JOB_REASON_CONSTRAINT_DEVICE_IDLE -> "Waiting for the phone to be idle"
        PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY, PENDING_JOB_REASON_CONSTRAINT_DEADLINE,
        PENDING_JOB_REASON_JOB_SCHEDULER_OPTIMIZATION -> "Waiting for the next scheduled run"
        PENDING_JOB_REASON_USER -> "Android paused this job after a user action"
        PENDING_JOB_REASON_EXECUTING, PENDING_JOB_REASON_INVALID_JOB_ID, PENDING_JOB_REASON_UNDEFINED -> null
        else -> "Android has not made this background job eligible yet"
    }
}
