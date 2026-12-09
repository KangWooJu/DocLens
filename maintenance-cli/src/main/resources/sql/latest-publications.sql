-- Build with the highest publication of each pack
SELECT b.pack_id, b.publication_sequence, b.build_id
FROM pipeline.builds b
WHERE b.publication_sequence = (
    SELECT max(p.publication_sequence)
    FROM pipeline.builds p
    WHERE p.pack_id = b.pack_id
)
ORDER BY b.pack_id COLLATE "C"
