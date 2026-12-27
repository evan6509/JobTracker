package com.evanchubbuck.jobtracker

/** State and priority changes are kept separate so reordering never activates a job. */
internal fun changeJobState(jobs: List<Job>, id: String, state: String, now: Long = System.currentTimeMillis(), severalActive: Boolean = false): List<Job> =
    jobs.map { job ->
        when {
            job.id == id -> job.copy(state = state, updatedAt = now)
            state == Job.ACTIVE && job.state == Job.ACTIVE && !severalActive -> job.copy(state = Job.PLANNED, updatedAt = now)
            else -> job
        }
    }

internal fun reorderVisibleJobs(jobs: List<Job>, from: Int, to: Int): List<Job> {
    val visible = jobs.filter { it.state != Job.COMPLETED }.sortedBy { it.priority }.toMutableList()
    if (from !in visible.indices || to !in visible.indices) return jobs
    visible.add(to, visible.removeAt(from))
    val ranks = visible.mapIndexed { index, job -> job.id to index }.toMap()
    val now = System.currentTimeMillis()
    return jobs.map { job ->
        val rank = ranks[job.id] ?: job.priority
        if (rank == job.priority) job else job.copy(priority = rank, updatedAt = now)
    }
}
