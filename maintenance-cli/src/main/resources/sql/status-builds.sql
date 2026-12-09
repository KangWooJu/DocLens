-- One page of Builds in the window, newest first
SELECT build_id, pack_id, status, created_at, publication_sequence, published_at
FROM pipeline.builds
WHERE created_at >= :from AND created_at < :to
ORDER BY created_at DESC, build_id
LIMIT :limit OFFSET :offset
