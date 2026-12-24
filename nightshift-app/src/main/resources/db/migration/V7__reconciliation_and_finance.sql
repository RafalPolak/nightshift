-- Stock can only be compared where both the count and the sales of a store are known. Without the sales, everything
-- that was sold would look like shrinkage.
CREATE VIEW ops.comparable_store AS
SELECT business_date, store_id
FROM ops.file_registry
WHERE file_type IN ('SALES', 'INVENTORY') AND status IN ('VALID', 'PROCESSED')
GROUP BY business_date, store_id
HAVING count(DISTINCT file_type) = 2;

COMMENT ON COLUMN central.stock_position.variance IS
    'Counted minus expected quantity; zero when the stock could not be compared.';

-- Accounts of the general ledger by kind of posting. The finance export fails when a posting has no account.
CREATE TABLE central.ledger_account (
    posting     text PRIMARY KEY,
    account     text NOT NULL,
    description text NOT NULL
);

INSERT INTO central.ledger_account (posting, account, description) VALUES
    ('TENDER_CASH', '1000', 'Cash clearing'),
    ('TENDER_CARD', '1010', 'Card clearing'),
    ('TENDER_VOUCHER', '1020', 'Voucher clearing'),
    ('UNRECONCILED', '1390', 'Unreconciled takings'),
    ('TAX_STANDARD', '2200', 'VAT payable standard rate'),
    ('TAX_REDUCED', '2210', 'VAT payable reduced rate'),
    ('REVENUE_STANDARD', '4000', 'Revenue standard rate'),
    ('REVENUE_REDUCED', '4010', 'Revenue reduced rate'),
    ('REVENUE_ZERO', '4020', 'Revenue zero rate'),
    ('CASH_DIFFERENCE', '6900', 'Cash differences');
