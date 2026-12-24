-- Validated records of one business date, as the stores delivered them. Housekeeping removes them after a while.
-- There are no foreign keys: the imports check references themselves and report the offending line.
CREATE SCHEMA staging;

CREATE TABLE staging.sales_line (
    business_date date NOT NULL,
    store_id      text COLLATE "C" NOT NULL,
    txn_id        text COLLATE "C" NOT NULL,
    line_no       integer NOT NULL,
    register_id   text COLLATE "C" NOT NULL,
    cashier_id    text NOT NULL,
    sold_at       timestamp NOT NULL,
    txn_type      text NOT NULL CHECK (txn_type IN ('SALE', 'RETURN')),
    sku           text COLLATE "C" NOT NULL,
    quantity      integer NOT NULL,
    gross_amount  numeric(12, 2) NOT NULL,
    tax_amount    numeric(12, 2) NOT NULL,
    tax_code      text COLLATE "C" NOT NULL,
    tender_type   text COLLATE "C" NOT NULL,
    PRIMARY KEY (business_date, store_id, txn_id, line_no)
);

COMMENT ON COLUMN staging.sales_line.quantity IS 'Negative for returns, like the amounts.';
COMMENT ON COLUMN staging.sales_line.gross_amount IS 'What the customer paid, including tax and after discount.';

CREATE TABLE staging.inventory_count (
    business_date     date NOT NULL,
    store_id          text COLLATE "C" NOT NULL,
    sku               text COLLATE "C" NOT NULL,
    counted_qty       integer NOT NULL,
    received_qty      integer NOT NULL,
    adjustment_qty    integer NOT NULL,
    adjustment_reason text NOT NULL,
    PRIMARY KEY (business_date, store_id, sku)
);

CREATE TABLE staging.tender (
    business_date      date NOT NULL,
    store_id           text COLLATE "C" NOT NULL,
    register_id        text COLLATE "C" NOT NULL,
    tender_type        text COLLATE "C" NOT NULL,
    amount             numeric(12, 2) NOT NULL,
    transaction_count  integer NOT NULL,
    terminal_batch_ref text,
    PRIMARY KEY (business_date, store_id, register_id, tender_type)
);
