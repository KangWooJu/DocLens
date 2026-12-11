-- pipeline schema, sixth migration. The publication gate C1 runs on a SEALED Build before upload
-- and ends it FAILED when it finds a violation or cannot run, so SEALED -> FAILED becomes an allowed
-- transition. Everything else in the guard is unchanged from V001.

CREATE OR REPLACE FUNCTION pipeline.guard_build_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'RUNNING' THEN
            RAISE EXCEPTION 'pipeline.builds rows start as RUNNING'
                USING ERRCODE = 'restrict_violation';
        END IF;

        RETURN NEW;
    END IF;

    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'pipeline.builds rows are never deleted'
            USING ERRCODE = 'restrict_violation';
    END IF;

    IF (NEW.build_id, NEW.job_key, NEW.pack_id, NEW.source_attribution, NEW.created_by,
        NEW.project, NEW.exact_version, NEW.applicability, NEW.run_input_snapshot_hash,
        NEW.input_scope_key, NEW.input_snapshot_hash, NEW.processing_config_hash,
        NEW.processing_config_json, NEW.model_checksum, NEW.parser_policy_version,
        NEW.chunker_policy_version, NEW.source_digest, NEW.document_count, NEW.created_at)
       IS DISTINCT FROM
       (OLD.build_id, OLD.job_key, OLD.pack_id, OLD.source_attribution, OLD.created_by,
        OLD.project, OLD.exact_version, OLD.applicability, OLD.run_input_snapshot_hash,
        OLD.input_scope_key, OLD.input_snapshot_hash, OLD.processing_config_hash,
        OLD.processing_config_json, OLD.model_checksum, OLD.parser_policy_version,
        OLD.chunker_policy_version, OLD.source_digest, OLD.document_count, OLD.created_at) THEN
        RAISE EXCEPTION 'pipeline.builds identity columns are immutable'
            USING ERRCODE = 'restrict_violation';
    END IF;

    IF NOT (
        (OLD.status = 'RUNNING' AND NEW.status IN ('SEALED', 'NEEDS_REVIEW', 'FAILED'))
        OR (OLD.status = 'SEALED' AND NEW.status IN ('SUCCEEDED', 'FAILED'))
    ) THEN
        RAISE EXCEPTION 'pipeline.builds transition % -> % is not allowed', OLD.status, NEW.status
            USING ERRCODE = 'restrict_violation';
    END IF;

    RETURN NEW;
END
$$;
