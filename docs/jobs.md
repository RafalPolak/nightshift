# Jobs

What each job does, and [how to add your own](#add-a-job-of-your-own).

Usually only `endOfDayCloseJob` is started, which runs all others. Each job can also run on its own for a date, for example
to repeat a report:

```powershell
docker compose run --rm nightshift run salesReconciliationJob 2026-12-17 --rerun
```

## What all jobs have in common

- **Parameters:** `businessDate`, and `rerun` with a number when a date is processed again. Nothing else identifies a run.
- **Result:** a job ends with one of these. The first four count as success.

  | Result | Meaning |
  |---|---|
  | `COMPLETED` | Everything went through |
  | `COMPLETED_WITH_SKIPS` | Records were rejected, or stores have not delivered completely |
  | `COMPLETED_WITH_DISCREPANCIES` | A reconciliation has found differences |
  | `NOOP` | There was nothing to do |
  | `FAILED` | The reason is in the execution's steps and in the log. A start with the same date continues |

- **Rejected records** go to the table `ops.reject_record` with file, position, reason and original text. An import fails
  when a file has more than 100 of them. Those of earlier attempts count as well, so continuing the import does not help.
- **Running twice is safe.** Each job replaces what it has written for the date before.
- **Two lines in the log** per step and job: one at the start, and a summary with duration and counts at the end.

## Reference

### 1. masterDataSyncJob

Brings stores, products and opening stock from headquarters up to date.
Defined in [`MasterDataJobs`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/imports/MasterDataJobs.java), with generic steps.

| | |
|---|---|
| Reads | `hq/STORES_*.csv`, `hq/PRODUCTS_*.csv`, `hq/OPENING_STOCK_*.csv` (only on the first day) |
| Writes | `central.store`, `central.product`, `central.stock_position` |
| Steps | `stores` → `products` → `deactivateMissingProducts` → `openingStock` |
| Rejects | invalid ids, tax codes, time zones and prices, also prices with more than two decimals |
| Good to know | An old date never replaces newer master data. Products that are no longer listed become inactive; stores do so only when headquarters says it |

### 2. storeFileIntakeJob

Checks what the stores have delivered: is every file there, announced with the right type, unchanged, readable and of the
announced length?
Defined in [`StoreFileIntakeJobConfig`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/intake/StoreFileIntakeJobConfig.java), a class of its own.

| | |
|---|---|
| Reads | `<store>/MANIFEST_*.json` and all files it announces |
| Writes | `ops.file_registry`, `ops.store_day_status`, copies in `quarantine`, `INTAKE_*.json` |
| Steps | `prepare` → `inspectStores` → `publishReport`, and `refuseDelivery` if too few files are usable |
| Fails when | fewer than 80 percent of the files are usable |
| Good to know | All steps run again on every start, because more files may have arrived |

### 3 to 5. salesImportJob, inventoryImportJob, tenderImportJob

Import what the intake has approved, all stores in parallel.
Defined in [`StoreFileImportJobs`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/imports/StoreFileImportJobs.java): one method for all three.

| | |
|---|---|
| Reads | `SALES_*` (CSV or fixed width), `INVENTORY_*` (CSV or XML), `TENDER_*` (JSON) |
| Writes | `staging.sales_line`, `staging.inventory_count`, `staging.tender` |
| Steps | `load`, with one partition per store → `markProcessed` |
| Fails when | a file has too many unusable records, or is not the one that was approved. The other stores are imported nevertheless |
| Rejects | malformed lines, unknown products, invalid values, repeated records, and takings with more than two decimals |
| Good to know | A restart continues each file after its last saved records |

### 6. salesReconciliationJob

Compares sales with takings for each store, register and means of payment.
Defined in [`ReconciliationJobs`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/recon/ReconciliationJobs.java), with generic steps.

| | |
|---|---|
| Reads | `staging.sales_line`, `staging.tender` |
| Writes | `central.recon_discrepancy`, `RECON_SALES_*.csv` |
| Steps | `reconcile` → `publishReport` |
| Finds | `CASH_SHORT`, `CASH_OVER` (from 0.50 EUR), `CARD_MISMATCH`, `VOUCHER_MISMATCH`, `MISSING_TENDER`, `MISSING_SALES` |

### 7. inventoryReconciliationJob

Compares the stock that should be there with what was counted.
Defined next to job 6, with the same generic step and other types.

| | |
|---|---|
| Reads | `central.stock_position` of the days before, `staging.sales_line`, `staging.inventory_count` |
| Writes | `central.recon_discrepancy`, `RECON_INVENTORY_*.csv` |
| Steps | `reconcile` → `findStoresWithoutComparison` → `publishReport` |
| Finds | `SHRINKAGE`, `SURPLUS` (from 2 percent), `NOT_COUNTED`, `STORE_NOT_RECONCILED` |
| Good to know | Expected stock = last closing stock − sold + returned + received ± adjustments |

### 8. centralConsolidationJob

Posts the day to the central tables.
Defined in [`CentralConsolidationJobConfig`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/consolidation/CentralConsolidationJobConfig.java), a class of its own.

| | |
|---|---|
| Reads | the staging tables, `central.recon_discrepancy` |
| Writes | `central.daily_sales_fact`, `central.stock_position`, `central.store_day_summary` |
| Steps | `guard` → `postSalesFacts` → `updateStockPositions` → `summarizeStores` |
| Fails when | an import or reconciliation is missing, or an import has run again since the reconciliation |

### 9. financeExportJob

Writes the journal for the general ledger.
Defined in [`ExportJobs`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/export/ExportJobs.java), with a generic step.

| | |
|---|---|
| Reads | `central.daily_sales_fact`, the staging tables, `central.ledger_account` |
| Writes | `GL_JOURNAL_*.dat` and its `.sha256` |
| Steps | `writeJournal` |
| Fails when | debit and credit differ. The file is not published then |

### 10. endOfDayCloseJob

Runs the whole day and closes it.
Defined in [`EndOfDayCloseJobConfig`](../nightshift-app/src/main/java/dev/nightshift/app/jobs/eod/EndOfDayCloseJobConfig.java), a class of its own.

| | |
|---|---|
| Writes | `REJECTS_*.csv`, `EOD_SUMMARY_*.json` and `.md`, `archive/<date>.zip`, `ops.business_day` |
| Steps | `openDay` → `restoreInbox` → job 1 → job 2 → jobs 3 to 5 side by side → jobs 6 and 7 side by side → job 8 → job 9 → `publishRejects` → `publishSummary` → `archiveInbox` → `cleanUp` → `closeDay` |
| Good to know | Steps named `mark…` in between record how far the day has come. A restart skips jobs that have completed |

## Add a job of your own

### Choose the steps

| You want to | Use | Example to copy from |
|---|---|---|
| read files into a table | `FileImportStep` | `MasterDataJobs` for one file, `StoreFileImportJobs` for one per store |
| compare two sets of data | `ReconciliationStep` | `ReconciliationJobs` |
| write a query to a file | `ExportStep` | `ExportJobs` |
| do one thing in one transaction | `TaskStep`, with `SqlTask` for plain SQL | `MasterDataJobs` |
| do something else | a step of your own, through `JobConventions` | `CentralConsolidationJobConfig` |

A job of the first four kinds is a list of steps, given to `BlueprintJobFactory`. Reading, writing, restart, rerun, rejects,
logging and metrics come with it. The framework never needs to be changed for that.

### Example: order proposals

Every night, suppliers are to get a list of the articles that are running low. That is a query written to a file, so an
`ExportStep` is all it takes.

**1. The job.** Create
`nightshift-app/src/main/java/dev/nightshift/app/jobs/export/ReplenishmentJobConfig.java`:

```java
package dev.nightshift.app.jobs.export;

import dev.nightshift.app.files.OutboxLayout;
import dev.nightshift.framework.blueprint.BlueprintJobFactory;
import dev.nightshift.framework.blueprint.ExportStep;
import dev.nightshift.framework.blueprint.JobBlueprint;
import dev.nightshift.framework.io.LineFormat;
import dev.nightshift.framework.io.Query;
import org.springframework.batch.core.job.Job;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Job 11: proposes what to order for stores that are running low. */
@Configuration(proxyBeanMethods = false)
class ReplenishmentJobConfig {

    private static final String LOW_STOCK = """
            SELECT p.supplier_id, s.store_id, s.sku, p.name, s.quantity AS in_stock,
                   2 * p.reorder_point - s.quantity AS order_quantity
            FROM central.stock_position s
            JOIN central.product p USING (sku)
            WHERE s.business_date = :businessDate AND p.active AND s.quantity < p.reorder_point
            ORDER BY p.supplier_id, s.store_id, s.sku""";

    /** A line of the file. The names of the components become the names of the columns. */
    record Proposal(String supplierId, String storeId, String sku, String name, int inStock, int orderQuantity) {}

    @Bean
    Job replenishmentJob(BlueprintJobFactory jobs, OutboxLayout outbox) {
        return jobs.create(new JobBlueprint(
                "replenishmentJob",
                "Order proposals for articles that are running low",
                ExportStep.of(
                        "writeProposals",
                        Query.of(LOW_STOCK, Proposal.class),
                        LineFormat.csv(Proposal.class),
                        run -> outbox.file("REPLENISHMENT", run.businessDate(), "csv"))));
    }
}
```

The job is now known to the API, the command line, the log and the metrics.

**2. The test.** Create
`nightshift-app/src/test/java/dev/nightshift/app/jobs/export/ReplenishmentIT.java`. `Scenario` prepares files and database:

```java
package dev.nightshift.app.jobs.export;

import static dev.nightshift.app.Scenario.DAY_1;
import static org.assertj.core.api.Assertions.assertThat;

import dev.nightshift.app.IntegrationTest;
import dev.nightshift.app.Scenario;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class ReplenishmentIT {

    @Autowired
    private Scenario scenario;

    @Test
    void proposesWhatIsBelowTheReorderPoint() throws Exception {
        scenario.reset().deliver(DAY_1).post(DAY_1);

        scenario.runAll(DAY_1, "replenishmentJob");

        assertThat(scenario.outbox("2026-12-16/REPLENISHMENT_20261216.csv"))
                .content()
                .startsWith("supplierId,storeId,sku,name,inStock,orderQuantity\n"
                        + "SUP-0001,0002,STA-0012,Scissors,46,54\n")
                .hasLineCount(7);
    }
}
```

**3. Run it.** With the application running and the sample days closed:

```powershell
.\mvnw.cmd spotless:apply verify
```

```powershell
docker compose up -d --build --wait
```

```powershell
docker compose run --rm nightshift run replenishmentJob 2026-12-16
```

The file is `runtime\data\outbox\2026-12-16\REPLENISHMENT_20261216.csv`.

**4. Make it part of the day.** In `EndOfDayCloseJobConfig`, add the parameter `Job replenishmentJob` to the method
`endOfDayCloseJob`, and one line where the job belongs, here after the posting:

```java
                .next(mark(BusinessDayStatus.POSTED, "markPosted"))
                .next(child(replenishmentJob))
```

`EndOfDayIT` now fails, because it compares all results with `docs/example-output`. Close both sample days again with a
rerun, look at the new files, and copy them from `runtime\data\outbox` to `docs\example-output`.

### Rules that keep restarts and reruns correct

- **An import needs to know which rows are its own.** Say so with `replacing(Match.date("business_date"), …)`, or use
  `upsert` for master data. Otherwise a rerun doubles the rows. See [ADR-0003](adr/0003-idempotency-and-restart.md).
- **A task must be safe to run twice.** After a crash, it may be repeated although it was finished.
- **Queries need an `ORDER BY`.** A reconciliation also needs both sides sorted by the same key, and refuses to run
  otherwise. Text columns used for this are declared with `COLLATE "C"`.
- **New tables come with a new file** in `nightshift-app/src/main/resources/db/migration`. Existing files there are never
  changed, because databases remember them.
- **Reject bad records with a reason:** throw `RejectedRecordException("UNKNOWN_SKU", "…")` in the mapper. Any other exception
  stops the import.
- **Hand-written flows** use `JobConventions.ANY_COMPLETED` instead of `COMPLETED`, or they fail as soon as a record is
  rejected.
