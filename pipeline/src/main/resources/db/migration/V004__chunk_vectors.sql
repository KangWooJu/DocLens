-- pipeline schema, fourth migration. Chunk vectors of one Build for exact search and Pack export.
-- The app connects with search_path = pipeline only, so the extension must live in schema pipeline.
-- Local compose and Testcontainers migrate as superuser and create it here; on AWS bootstrap.sql
-- creates it as postgres right after the schema, and this statement is then a no-op.
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA pipeline;

DO $$
BEGIN
    IF (SELECT extnamespace::regnamespace::text
        FROM pg_extension
        WHERE extname = 'vector') IS DISTINCT FROM 'pipeline' THEN
        RAISE EXCEPTION 'vector extension must be in schema pipeline';
    END IF;
END
$$;

-- One row per chunk of a DONE document. Vectors of a document are written in one transaction, no
-- model key column (the processing config hash of the Build fixes the model), no index (exact search)
CREATE TABLE pipeline.chunk_vectors (
    build_id uuid NOT NULL,
    document_id text COLLATE "C" NOT NULL,
    chunk_id text COLLATE "C" NOT NULL CHECK (chunk_id ~ '^sha256:[0-9a-f]{64}$'),
    token_count integer NOT NULL CHECK (token_count > 0),
    embedding pipeline.vector(384) NOT NULL,
    PRIMARY KEY (build_id, chunk_id),
    FOREIGN KEY (build_id, document_id)
        REFERENCES pipeline.document_artifacts (build_id, document_id)
);

CREATE TRIGGER chunk_vectors_append_only
    BEFORE UPDATE OR DELETE ON pipeline.chunk_vectors
    FOR EACH ROW EXECUTE FUNCTION pipeline.reject_row_change();
