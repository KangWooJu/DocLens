-- Highest publication and published Build count per pack, over all Builds
SELECT pack_id, max(publication_sequence) AS latest_sequence, count(publication_sequence) AS published_count
FROM pipeline.builds
GROUP BY pack_id
ORDER BY pack_id COLLATE "C"
