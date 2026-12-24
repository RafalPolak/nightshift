-- Stores remember the business date they were delivered for, as products already do. When an old date is processed
-- again, its master data must not replace newer data.
ALTER TABLE central.store ADD COLUMN listed_on date;
UPDATE central.store SET listed_on = opened_on;
ALTER TABLE central.store ALTER COLUMN listed_on SET NOT NULL;

-- A store's status tells what became of its delivery. How far the processing has come is a matter of the whole day.
UPDATE ops.store_day_status SET status = 'VALIDATED' WHERE status IN ('RECEIVED', 'IMPORTED', 'RECONCILED', 'POSTED');
ALTER TABLE ops.store_day_status DROP CONSTRAINT store_day_status_status_check;
ALTER TABLE ops.store_day_status ADD CONSTRAINT store_day_status_status_check
    CHECK (status IN ('EXPECTED', 'VALIDATED', 'LATE', 'QUARANTINED'));
