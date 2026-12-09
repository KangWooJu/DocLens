-- Builds in the window per status
SELECT status, count(*) AS builds
FROM pipeline.builds
WHERE created_at >= :from AND created_at < :to
GROUP BY status
ORDER BY status COLLATE "C"
