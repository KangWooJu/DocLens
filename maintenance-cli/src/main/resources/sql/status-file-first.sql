-- status file mode, first page of stage receipts of the window's Builds in (build_id, stage) order
SELECT build_id, stage, r.output_digest, r.item_count, r.byte_count, r.created_at AS receipt_at,
       b.pack_id, b.status, b.publication_sequence, b.published_at
FROM pipeline.verified_stage_results r
JOIN pipeline.builds b USING (build_id)
WHERE b.created_at >= :windowFrom AND b.created_at < :windowTo
ORDER BY build_id ASC, stage ASC
LIMIT 1000
