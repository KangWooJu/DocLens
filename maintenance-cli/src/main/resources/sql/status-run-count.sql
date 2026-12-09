-- Collector runs in the window
SELECT count(*)
FROM collector.collection_runs
WHERE started_at >= :from AND started_at < :to
