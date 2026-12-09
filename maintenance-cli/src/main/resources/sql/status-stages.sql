-- Stage receipts of one page of Builds
SELECT build_id, stage, item_count
FROM pipeline.verified_stage_results
WHERE build_id = ANY (?)
ORDER BY build_id, stage COLLATE "C"
