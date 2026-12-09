-- Experiment only (#194): explicit grants on the Batch repository; doclens_ops_batch comes from ops-batch-grant.sql
GRANT SELECT, INSERT, UPDATE, DELETE ON
    batch.BATCH_JOB_INSTANCE,
    batch.BATCH_JOB_EXECUTION,
    batch.BATCH_JOB_EXECUTION_PARAMS,
    batch.BATCH_JOB_EXECUTION_CONTEXT,
    batch.BATCH_STEP_EXECUTION,
    batch.BATCH_STEP_EXECUTION_CONTEXT
    TO doclens_ops_batch;
GRANT USAGE, SELECT, UPDATE ON SEQUENCE
    batch.BATCH_JOB_INSTANCE_SEQ,
    batch.BATCH_JOB_EXECUTION_SEQ,
    batch.BATCH_STEP_EXECUTION_SEQ
    TO doclens_ops_batch;
