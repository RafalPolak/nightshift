-- Identifiers use the "C" collation throughout: it sorts text the way Java does, which reconciliations rely on.
CREATE SCHEMA central;

CREATE TABLE central.tax_code (
    tax_code text COLLATE "C" PRIMARY KEY,
    rate     numeric(5, 4) NOT NULL CHECK (rate >= 0 AND rate < 1)
);

INSERT INTO central.tax_code (tax_code, rate) VALUES
    ('STANDARD', 0.2000),
    ('REDUCED', 0.1000),
    ('ZERO', 0.0000);

CREATE TABLE central.store (
    store_id         text COLLATE "C" PRIMARY KEY,
    name             text NOT NULL,
    region           text NOT NULL,
    timezone         text NOT NULL,
    sales_format     text NOT NULL CHECK (sales_format IN ('CSV', 'FIXED_WIDTH')),
    inventory_format text NOT NULL CHECK (inventory_format IN ('CSV', 'XML')),
    active           boolean NOT NULL,
    opened_on        date NOT NULL
);

CREATE TABLE central.product (
    sku           text COLLATE "C" PRIMARY KEY,
    name          text NOT NULL,
    category      text NOT NULL,
    supplier_id   text NOT NULL,
    unit_cost     numeric(12, 2) NOT NULL CHECK (unit_cost >= 0),
    retail_price  numeric(12, 2) NOT NULL CHECK (retail_price > 0),
    tax_code      text COLLATE "C" NOT NULL REFERENCES central.tax_code,
    reorder_point integer NOT NULL CHECK (reorder_point >= 0),
    active        boolean NOT NULL,
    listed_on     date NOT NULL
);

COMMENT ON COLUMN central.product.listed_on IS
    'Business date of the last catalogue that contained the product. Products missing from a newer one are deactivated.';
