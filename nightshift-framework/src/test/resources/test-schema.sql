CREATE TABLE order_line (
    business_date date NOT NULL,
    shop          text NOT NULL,
    order_no      text NOT NULL,
    quantity      integer NOT NULL CHECK (quantity < 1000),
    price         numeric(12, 2) NOT NULL,
    status        text,
    PRIMARY KEY (business_date, shop, order_no)
);

CREATE TABLE reject_record (
    business_date    date NOT NULL,
    job_name         text NOT NULL,
    step_name        text NOT NULL,
    file_key         text NOT NULL,
    source_file      text NOT NULL,
    source_position  bigint NOT NULL,
    reason           text NOT NULL,
    message          text NOT NULL,
    raw_text         text NOT NULL,
    job_execution_id bigint NOT NULL,
    UNIQUE (business_date, job_name, step_name, file_key, source_file, source_position)
);

CREATE TABLE difference (
    business_date date NOT NULL,
    kind          text NOT NULL,
    order_no      text NOT NULL,
    expected      numeric(12, 2),
    actual        numeric(12, 2)
);

CREATE SEQUENCE write_attempts;
