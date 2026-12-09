-- pipeline schema, fifth migration. Copyright and license notice lines of the source files a Build
-- read: each document and each include it resolved. Written with the document's artifact in one
-- transaction, so Export builds the retainedNotices of the Pack metadata from PostgreSQL alone.
-- An include shared by several documents is one row (its bytes are pinned by raw_sha256).
CREATE TABLE pipeline.source_notices (
    build_id uuid NOT NULL REFERENCES pipeline.builds(build_id),
    url text COLLATE "C" NOT NULL,
    raw_sha256 text NOT NULL CHECK (raw_sha256 ~ '^sha256:[0-9a-f]{64}$'),
    lines text[] NOT NULL CHECK (cardinality(lines) > 0),
    PRIMARY KEY (build_id, url)
);

CREATE TRIGGER source_notices_append_only
    BEFORE UPDATE OR DELETE ON pipeline.source_notices
    FOR EACH ROW EXECUTE FUNCTION pipeline.reject_row_change();
