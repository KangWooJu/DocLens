-- One page of collector runs in the window with the job state and the scheduler run that sent the job
SELECT r.run_id, r.job_id, j.state AS job_state, r.discovery_state, r.started_at, r.readiness_sequence,
       s.state AS scheduler_state
FROM collector.collection_runs r
JOIN collector.jobs j ON j.job_id = r.job_id
LEFT JOIN scheduler.runs s ON s.collector_job_id = r.job_id
WHERE r.started_at >= :from AND r.started_at < :to
ORDER BY r.started_at DESC, r.run_id
LIMIT :limit OFFSET :offset
