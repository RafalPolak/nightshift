CREATE SCHEMA ops;

CREATE TABLE ops.business_day (
    business_date date PRIMARY KEY,
    status        text NOT NULL CHECK (status IN ('OPEN', 'INTAKE_DONE', 'IMPORTED', 'RECONCILED', 'POSTED', 'EXPORTED',
                                                  'CLOSED', 'CLOSED_WITH_EXCEPTIONS')),
    opened_at     timestamptz NOT NULL,
    closed_at     timestamptz
);

CREATE TABLE ops.store_day_status (
    business_date date NOT NULL REFERENCES ops.business_day,
    store_id      text COLLATE "C" NOT NULL REFERENCES central.store,
    status        text NOT NULL CHECK (status IN ('EXPECTED', 'RECEIVED', 'VALIDATED', 'LATE', 'QUARANTINED', 'IMPORTED',
                                                  'RECONCILED', 'POSTED')),
    note          text,
    PRIMARY KEY (business_date, store_id)
);

CREATE TABLE ops.file_registry (
    file_id       bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    business_date date NOT NULL REFERENCES ops.business_day,
    store_id      text COLLATE "C" NOT NULL REFERENCES central.store,
    file_type     text NOT NULL CHECK (file_type IN ('SALES', 'INVENTORY', 'TENDER')),
    file_name     text NOT NULL,
    sha256        char(64) NOT NULL,
    record_count  integer NOT NULL CHECK (record_count >= 0),
    status        text NOT NULL CHECK (status IN ('VALID', 'QUARANTINED', 'DUPLICATE', 'PROCESSED')),
    reason        text,
    registered_at timestamptz NOT NULL,
    UNIQUE (business_date, store_id, file_name)
);

-- The same content can only be called a duplicate for sales, whose transaction ids never repeat. A store that stays
-- closed for two days rightly sends the same inventory and an empty tender file twice.
CREATE UNIQUE INDEX file_registry_accepted_sales ON ops.file_registry (store_id, sha256)
    WHERE file_type = 'SALES' AND record_count > 0 AND status IN ('VALID', 'PROCESSED');

CREATE TABLE ops.reject_record (
    business_date    date NOT NULL,
    job_name         text NOT NULL,
    step_name        text NOT NULL,
    file_key         text COLLATE "C" NOT NULL,
    source_file      text NOT NULL,
    source_position  bigint NOT NULL,
    reason           text NOT NULL,
    message          text NOT NULL,
    raw_text         text NOT NULL,
    job_execution_id bigint NOT NULL,
    PRIMARY KEY (business_date, job_name, step_name, file_key, source_file, source_position)
);
