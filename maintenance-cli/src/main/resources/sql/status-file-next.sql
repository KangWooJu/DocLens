-- status file mode, the page after the last (build_id, stage) key
SELECT build_id, stage, r.output_digest, r.item_count, r.byte_count, r.created_at AS receipt_at,
       b.pack_id, b.status, b.publication_sequence, b.published_at
FROM pipeline.verified_stage_results r
JOIN pipeline.builds b USING (build_id)
WHERE (b.created_at >= :windowFrom AND b.created_at < :windowTo)
  AND ((build_id > :_build_id) OR (build_id = :_build_id AND stage > :_stage))
ORDER BY build_id ASC, stage ASC
LIMIT 1000
