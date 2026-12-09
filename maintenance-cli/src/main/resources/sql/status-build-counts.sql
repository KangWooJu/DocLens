-- Builds in the window per status
SELECT status, count(*) AS builds
FROM pipeline.builds
WHERE created_at >= ? AND created_at < ?
GROUP BY status
ORDER BY status COLLATE "C"
