CREATE TABLE central.stock_position (
    business_date date NOT NULL,
    store_id      text COLLATE "C" NOT NULL REFERENCES central.store,
    sku           text COLLATE "C" NOT NULL REFERENCES central.product,
    quantity      integer NOT NULL,
    variance      integer NOT NULL,
    PRIMARY KEY (business_date, store_id, sku)
);

COMMENT ON TABLE central.stock_position IS 'Stock at the end of the business date.';
COMMENT ON COLUMN central.stock_position.variance IS 'Counted minus expected quantity; zero when the stock was not counted.';

CREATE TABLE central.daily_sales_fact (
    business_date     date NOT NULL,
    store_id          text COLLATE "C" NOT NULL REFERENCES central.store,
    sku               text COLLATE "C" NOT NULL REFERENCES central.product,
    tax_code          text COLLATE "C" NOT NULL REFERENCES central.tax_code,
    quantity_sold     integer NOT NULL,
    quantity_returned integer NOT NULL,
    gross_amount      numeric(14, 2) NOT NULL,
    tax_amount        numeric(14, 2) NOT NULL,
    PRIMARY KEY (business_date, store_id, sku, tax_code)
);

CREATE TABLE central.recon_discrepancy (
    business_date    date NOT NULL,
    recon_type       text NOT NULL CHECK (recon_type IN ('SALES', 'INVENTORY')),
    store_id         text COLLATE "C" NOT NULL,
    item_key         text COLLATE "C" NOT NULL,
    discrepancy_type text NOT NULL,
    expected         numeric(14, 2),
    actual           numeric(14, 2),
    value_at_cost    numeric(14, 2),
    PRIMARY KEY (business_date, recon_type, store_id, item_key)
);

COMMENT ON COLUMN central.recon_discrepancy.item_key IS 'Register and tender type for sales, SKU for inventory.';

CREATE TABLE central.store_day_summary (
    business_date     date NOT NULL,
    store_id          text COLLATE "C" NOT NULL REFERENCES central.store,
    gross_amount      numeric(14, 2) NOT NULL,
    tax_amount        numeric(14, 2) NOT NULL,
    transaction_count integer NOT NULL,
    average_basket    numeric(12, 2) NOT NULL,
    return_rate       numeric(7, 4) NOT NULL,
    shrinkage_value   numeric(14, 2) NOT NULL,
    discrepancy_count integer NOT NULL,
    PRIMARY KEY (business_date, store_id)
);
