// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.findapage

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

/** Reads documents without text off their pictures: while the phone is
 *  charging, or at once when asked to. One run at a time. */
class Recognition(private val app: FindAPageApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** Null when it runs already. */
    @Synchronized
    fun start(): Job? {
        if (job?.isActive == true) return null
        return scope.launch {
            val reader = PictureReader(app)
            try {
                app.archive.load()
                app.archive.recognize(reader)
            } finally {
                reader.close()
                if (BuildConfig.BUILD_TYPE == "trial" && reader.pages > 0) {
                    Log.i(FindAPageApplication.TAG, "recognized ${reader.pages} pages, ${reader.nanos / 1_000_000 / reader.pages} ms each")
                }
            }
        }.also { job = it }
    }

    /** What was read until now is kept. Says whether there was something to stop. */
    suspend fun stop(): Boolean {
        val running = synchronized(this) { job }?.takeIf { it.isActive } ?: return false
        running.cancelAndJoin()
        return true
    }

    /** Lets the system begin as soon as the phone is charging. */
    fun schedule() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        if (app.archive.contents.value.documents.none { it.waitsForRecognition }) return scheduler.cancel(JOB)
        scheduler.schedule(JobInfo.Builder(JOB, ComponentName(app, RecognitionService::class.java)).setRequiresCharging(true).build())
    }

    private companion object {
        const val JOB = 1
    }
}

/** The system ends it after some minutes or when the phone is unplugged,
 *  and begins it again later. */
class RecognitionService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val started = (application as FindAPageApplication).recognition.start()
        if (started == null) {
            // Runs already, because someone asked for it: looks again later.
            jobFinished(params, true)
            return false
        }
        job = started
        started.invokeOnCompletion { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}
