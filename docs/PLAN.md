# Nightshift: Retail End-of-Day Batch Platform, Implementation Plan

> Status: **all phases done** · last updated 2026-12-27
> This document is the agreed blueprint for the implementation phases in section 11. To use or change the system, start with the
> [architecture](architecture.md), the [jobs](jobs.md) and the [runbook](runbook.md).

---

## 1. Goal and scope

**Scenario.** A retail chain runs many stores. When a store closes, its back office drops files for that
business date: sales, inventory, tenders and a manifest. HQ drops master data. Overnight, *Nightshift*
takes in, validates, reconciles and consolidates everything into one central system. It then exports to
finance, publishes reports and closes the business day.

**Goals**

| # | Goal | How it is met |
|---|------|---------------|
| G1 | 10 Spring Batch jobs covering the whole end-of-day pipeline | Job catalogue in section 5; each job shows different Spring Batch features |
| G2 | Generic classes, so not every job is its own hand-written file | Typed *step blueprints* plus one job factory: **7 of 10 jobs are declared in 4 configuration classes**, and 3 complex jobs keep their own classes |
| G3 | Test coverage of at least 95% | JaCoCo gate in `mvn verify` fails the build below the threshold |
| G4 | Logging | Structured, correlated logs (MDC per job, step, store and date), one summary line per step, metrics |
| G5 | Example data and output | Committed inbox for 2 business days with planted defects, a deterministic generator, and committed example outputs |
| G6 | Docker | `scripts/create-env`, then `docker compose up`: PostgreSQL + app, with optional observability and tools profiles |

**Out of scope:** authentication on the ops API (documented as a gap), a custom web UI (Swagger UI and
Grafana are used instead), multi-node remote partitioning (the design leaves room for it), and real
POS or ERP integrations.

---

## 2. Technology stack (versions checked on Maven Central, 2026-12-18)

| Concern | Choice | Notes |
|---|---|---|
| Language | **Java 25 (LTS)**, `--release 25` | Builds on JDK 25 and 26; the runtime image is Temurin 25 JRE |
| Framework | **Spring Boot 4.2.1**, which brings **Spring Batch 6.1.1** and Spring Framework 7 | `JobOperator` API, Batch 6 package layout, JDBC job repository via `spring-boot-starter-batch-jdbc` |
| Database | **PostgreSQL 18** | One database with schemas `batch`, `ops`, `staging`, `central` |
| Migrations | Flyway 12.11 + `flyway-database-postgresql` | Flyway also owns the Spring Batch DDL (no `initialize-schema=always`) |
| Data access | `JdbcClient` / `JdbcTemplate`, Spring Batch JDBC readers and writers | No JPA: batch work is set-based and JDBC-batched |
| JSON | Jackson 3.1 (Boot 4 default) | |
| Build | Maven Wrapper (3.10.x), multi-module | No local Maven installation needed |
| Tests | JUnit 6.1, AssertJ, Mockito, Testcontainers 2.0 (PostgreSQL), ArchUnit 1.5 | Tests run under a Polish locale to expose locale-dependent output |
| Coverage | JaCoCo 0.8.16 | `check` goal bound to `verify` |
| Code quality | Spotless (palantir-java-format), Maven Enforcer | |
| API docs | springdoc-openapi 3.x (Swagger UI) | |
| Observability | SLF4J + Logback structured logging (ECS JSON in Docker), Micrometer + Prometheus, Grafana | Grafana and Prometheus run in an optional compose profile |
| Container | Multi-stage Dockerfile, non-root user, layered jar, healthcheck, Docker Compose v2 | |

---

## 3. Business domain

### 3.1 Inbox layout and file contracts

```
/data/inbox/{yyyy-MM-dd}/
├── hq/
│   ├── STORES_{yyyyMMdd}.csv
│   ├── PRODUCTS_{yyyyMMdd}.csv
│   └── OPENING_STOCK_{yyyyMMdd}.csv          (optional: first day only)
└── {storeId}/
    ├── MANIFEST_{storeId}_{yyyyMMdd}.json     file list with type, sha256, recordCount
    ├── SALES_{storeId}_{yyyyMMdd}.csv | .dat  (.dat = fixed-width, legacy POS)
    ├── INVENTORY_{storeId}_{yyyyMMdd}.csv | .xml
    └── TENDER_{storeId}_{yyyyMMdd}.json
```

| File | Fields |
|---|---|
| STORES | storeId, name, region, timezone, salesFormat (CSV, FIXED_WIDTH), inventoryFormat (CSV, XML), active, openedOn |
| PRODUCTS | sku, name, category, supplierId, unitCost, retailPrice, taxCode, reorderPoint, active |
| OPENING_STOCK | storeId, sku, quantity |
| SALES (line) | txnId, lineNo, registerId, cashierId, timestamp, txnType (SALE, RETURN, VOID), sku, quantity, unitPrice, discount, taxCode, tenderType |
| INVENTORY | sku, countedQty, receivedQty, adjustmentQty, adjustmentReason (NONE, DAMAGE, THEFT, TRANSFER_IN, TRANSFER_OUT) |
| TENDER | registerId, tenderType (CASH, CARD, VOUCHER), amount, transactionCount, terminalBatchRef |
| MANIFEST | storeId, businessDate, generatedAt, files[ {type, name, sha256, recordCount} ] |

### 3.2 Business-day state machine

```
Business day:  OPEN → INTAKE_DONE → IMPORTED → RECONCILED → POSTED → EXPORTED → CLOSED
                                                                              └→ CLOSED_WITH_EXCEPTIONS
               A failed run leaves the day in the status it has reached; Spring Batch knows what failed.

Store-day:     EXPECTED → VALIDATED      all files usable
                        → LATE           a file is missing
                        → QUARANTINED    a file cannot be used
```

### 3.3 Data stores (all managed by Flyway)

| Schema | Tables | Purpose |
|---|---|---|
| `batch` | `BATCH_JOB_INSTANCE`, `BATCH_JOB_EXECUTION`, … (prefix `batch.BATCH_`) | Spring Batch metadata |
| `ops` | `business_day`, `store_day_status`, `file_registry`, `reject_record` | Operational state, idempotency, audit |
| `staging` | `sales_line`, `inventory_count`, `tender` | Landing area per business date, purged by housekeeping |
| `central` | `tax_code`, `ledger_account`, `store`, `product`, `stock_position`, `daily_sales_fact`, `store_day_summary`, `recon_discrepancy` | System of record |

One `DataSource` and one `JdbcTransactionManager` mean that each chunk's business writes and Spring
Batch's checkpoint commit in **the same transaction**. No two-phase commit is needed, and restart is exact.

---

## 4. Architecture

### 4.1 Repository layout

```
nightshift/
├── pom.xml                    parent: Boot BOM, plugin management, JaCoCo gate, Spotless, Enforcer
├── mvnw, mvnw.cmd, .mvn/
├── nightshift-framework/      generic, domain-free batch toolkit (no Boot application, no retail types)
├── nightshift-app/            retail domain: 10 jobs, ops REST API, scheduler, Flyway, data generator
├── sample-data/               committed inbox for 2 business days, including planted defects
├── docker/                    Dockerfile, prometheus.yml, Grafana provisioning and dashboard
├── compose.yaml               postgres, seed, nightshift; profiles: observability, tools
├── scripts/                   create-env, run-eod, smoke-test (.ps1 and .sh)
└── docs/                      PLAN.md, architecture.md, jobs.md, runbook.md, adr/, example-output/
```

**Dependency rule (enforced with ArchUnit):** `nightshift-app` depends on `nightshift-framework`, never the
reverse. The framework module contains no retail concepts.

### 4.2 Data flow

```
 Stores (×N) back office                       HQ ERP
   SALES (csv | fixed-width)                    STORES, PRODUCTS, OPENING_STOCK (csv)
   INVENTORY (csv | xml)                              │
   TENDER (json) + MANIFEST (json)                    │
            │                                         │
            ▼                                         ▼
   /data/inbox/{date}/{store}/              /data/inbox/{date}/hq/
            │ intake: manifest, sha256, record counts, duplicates ──▶ /data/quarantine/
            ▼
   PostgreSQL  staging.*  ── reconciliation ──▶ central.recon_discrepancy
            │ consolidation (idempotent per business date)
            ▼
   central.*  (daily sales facts, stock positions, store-day KPIs)
            │
            ▼
   /data/outbox/{date}/  GL_JOURNAL, RECON_*, REJECTS, INTAKE, EOD_SUMMARY
   /data/archive/{date}.zip
```

### 4.3 Framework packages (`dev.nightshift.framework`)

| Package | Contents |
|---|---|
| `blueprint` | `JobBlueprint`, sealed `StepBlueprint` (`FileImportStep<I,O>`, `ReconciliationStep<K,L,R,D>`, `ExportStep<T>`, `TaskStep`), `RecordMapper<I,O>`, `BlueprintJobFactory`, `JobConventions` (for hand-written jobs: child jobs, parallel steps, repeatable steps), `BatchPlatform`, `BatchSettings` |
| `io` | `FileFormat` (CSV, fixed-width, JSON, XML), `RecordLayout<T>` (files and tables derived from a record class, `@Width` for fixed-width), `TableWrite<T>` (INSERT or UPSERT, and what a rerun replaces), `Query<T>`, `LineFormat<T>`, `AtomicFileItemWriter<T>`, `ControlTotals<T>`, `FileSource`, `Checksums`, `RejectedRecordException` |
| `recon` | `MergeJoinItemReader<K,L,R>`, `KeyedPair<K,L,R>`, `Reconciler<K,L,R,D>`, `Tolerance` (exact, absolute, percent) |
| `fault` | `RejectSkipPolicy`, `RejectCollector<O>`, `RejectSink` with a JDBC implementation, `SavepointItemWriter<T>`, `RetryLog`, `RetryingJobRepository` (jobs that start at the same moment) |
| `task` | `Task`, `SqlTask`, `ArchiveTask` and `RestoreTask` (zip) |
| `params` | `BusinessDate`, `RunParameters`, `BusinessDateParametersValidator`, `RunContext` |
| `observability` | `LogContext`, `JobOutcome` (exit status, saved together with the end), `JobOutcomeListener` (first and last line, metrics), `StepOutcomeListener`, `FailureReasons`, `RejectTally`, `ExitStatuses` |

### 4.4 Generic design: jobs are declarations

The typed **step blueprints** carry the generics. A single `BlueprintJobFactory` turns them into Spring
Batch `Step`s and `Job`s and applies the platform conventions (section 4.5) in one place.

```java
/** files → parse → validate → map → table; optionally one partition per file */
public record FileImportStep<I extends Record, O extends Record>(…) implements StepBlueprint { … }

/** two sorted queries → merge join → Reconciler → table of differences */
public record ReconciliationStep<K extends Comparable<? super K>, L, R, D extends Record>(…) implements StepBlueprint { … }

/** query → lines with header, trailer and control totals → file that appears only when complete */
public record ExportStep<T>(…) implements StepBlueprint { … }

public interface Reconciler<K, L, R, D> {
    @Nullable D reconcile(K key, @Nullable L left, @Nullable R right, RunContext run);   // null = both sides agree
}
```

A job is one bean method, so several jobs share one file:

```java
@Configuration(proxyBeanMethods = false)
class StoreFileImportJobs {

    @Bean
    Job salesImportJob(BlueprintJobFactory jobs, RegisteredFiles files, SalesLineMapper mapper) {
        return jobs.create(new JobBlueprint("salesImportJob", "POS sales lines from every store",
            FileImportStep.of(
                    "load",
                    SalesInput.class,                                   // CSV or fixed-width, per store
                    files.of(FileType.SALES),
                    mapper,
                    TableWrite.insert("staging.sales_line", SalesLine.class)
                        .replacing(Match.date("business_date"), Match.key("store_id")))
                .partitionedBy("storeId")));
    }

    @Bean Job inventoryImportJob(…) { … same shape, other type arguments … }
    @Bean Job tenderImportJob(…)    { … }
}
```

**Where each job lives**

| Style | Jobs | File |
|---|---|---|
| Generic `FileImportStep` | 1 masterDataSync | `jobs/imports/MasterDataJobs.java` |
| Generic `FileImportStep` | 3 salesImport, 4 inventoryImport, 5 tenderImport | `jobs/imports/StoreFileImportJobs.java` |
| Generic `ReconciliationStep` | 6 salesReconciliation, 7 inventoryReconciliation | `jobs/recon/ReconciliationJobs.java` |
| Generic `ExportStep` | 9 financeExport (the EOD summary step in job 10 reuses it) | `jobs/export/ExportJobs.java` |
| Bespoke | 2 storeFileIntake, 8 centralConsolidation, 10 endOfDayClose | one `*JobConfig` class each |

**Patterns used:** Builder (blueprints), Strategy (file formats, reconcilers, tolerances), Decorator (savepoint
writer, late-bound and repeatable steps, job repository), Factory (`BlueprintJobFactory`), Ports and Adapters
(`DayNotifier`, `RejectSink`), Idempotent Consumer
(sha256 file registry), State Machine (business day).

### 4.5 Platform conventions (applied by the factory to every job)

- **Job parameters:** `businessDate` (identifying, a `LocalDate`, required) and `rerun` (identifying `Long`, optional). Other identifying parameters are refused, because each would create a new instance of an already processed day. Everything else comes from configuration.
- **Restart vs rerun:** *restart* resumes the latest run of a date, if it has failed or was stopped, from the last committed chunk, provided the input file is unchanged. *Rerun* creates a new instance; writers are idempotent (upsert for master data; delete by date and store, then insert, for staging and facts). See ADR-0003.
- **Rejects:** a bad record is set aside with file, position, reason and original text. A step fails when a file exceeds the skip limit, counted over all attempts, or at once for any other kind of error.
- **Reasons:** a failed step keeps its reason in one line. Partitions and child jobs pass theirs on to the job that was started.
- **Exit statuses:** `COMPLETED`, `COMPLETED_WITH_SKIPS`, `COMPLETED_WITH_DISCREPANCIES`, `NOOP` (no input), `FAILED`.
- **Naming:** jobs `camelCaseJob`; steps `<job>.<step>`; partitions `<job>.<step>:<key>`; metrics `nightshift.*`; outputs `<TYPE>_<yyyyMMdd>[_<store>].<ext>`.
- **Files:** never modified in place. Outbox writes are atomic (`.part`, then rename on step success). Inbox files move to the archive only after the day closes. Invalid files go to quarantine with a `.reason` file.
- **Time:** an injected `Clock` (fixed in tests). The business date is store-local and is carried in file names.
- **Configuration:** a validated `@ConfigurationProperties("nightshift")` record holding paths, chunk size, grid and thread size (checked against the connection pool), skip limits, tolerances, retention, schedule and the completeness threshold.

---

## 5. The 10 jobs

| # | Job | Style | Input → output | Spring Batch features shown |
|---|---|---|---|---|
| 1 | `masterDataSyncJob` | generic import | HQ STORES, PRODUCTS, [OPENING_STOCK] → `central.store`, `central.product`, `central.stock_position` | multi-step job, CSV reader, Bean Validation, upsert writer, optional step ending in `NOOP` |
| 2 | `storeFileIntakeJob` | bespoke | manifests and files → `ops.file_registry`, `ops.store_day_status`, `quarantine/`, `INTAKE_{d}.json` | tasklets, chunk step over stores, `JobExecutionDecider`, steps that repeat on restart, idempotent consumer |
| 3 | `salesImportJob` | generic import | SALES csv or fixed-width → `staging.sales_line` | **partitioning per store** (parallel), format strategy, skip + retry, reject file, restart from checkpoint |
| 4 | `inventoryImportJob` | generic import | INVENTORY csv or xml → `staging.inventory_count` | StAX XML reader behind the same blueprint |
| 5 | `tenderImportJob` | generic import | TENDER json → `staging.tender` | JSON reader (Jackson 3) behind the same blueprint |
| 6 | `salesReconciliationJob` | generic recon | Σ sales vs tenders per (store, register, tender type) → `central.recon_discrepancy`, `RECON_SALES_{d}.csv` | merge-join reader, `Reconciler` strategy, tolerance, matches filtered out by the processor, custom exit status |
| 7 | `inventoryReconciliationJob` | generic recon | expected stock vs counted per (store, sku) → discrepancies, `RECON_INVENTORY_{d}.csv` | **the same generic class with other type arguments**, shrinkage valued at cost |
| 8 | `centralConsolidationJob` | bespoke | staging → `central.daily_sales_fact`, `stock_position`, `store_day_summary` | guard step, idempotent partition replacement, `JdbcPagingItemReader`, tasklet and chunk steps together |
| 9 | `financeExportJob` | generic export | central facts → `GL_JOURNAL_{d}.dat` (fixed-width) + `.sha256` | header and trailer lines, control totals, balance check that fails fast, atomic publish |
| 10 | `endOfDayCloseJob` | bespoke orchestrator | runs jobs 1–9, then summary, housekeeping and day close | `JobStep` (job of jobs), parallel split flows, restart that skips completed children, archive and restore |

### Job details

**1. `masterDataSyncJob`** (generic)
- Steps: `stores` → `products` → `deactivateMissingProducts` (SQL task) → `openingStock` (optional; `NOOP` when the file is absent).
- Upserts on natural keys. Processing an old date again never replaces newer master data.
- Products missing from today's catalogue are deactivated, not deleted. Stores are deactivated only when headquarters says so: a store that is silently no longer expected would go unnoticed.
- Rejects: invalid tax code, price or time zone; opening stock of unknown stores or products.

**2. `storeFileIntakeJob`** (bespoke: `StoreFileIntakeJobConfig`)
- `prepare` forgets earlier findings of the date and notes which stores are expected.
- `inspectStores` (chunk, one store per transaction) compares each manifest with the files: presence, type, sha256, record count and readable structure. Files that cannot be used are **copied** to the quarantine with a `.reason` file. The original stays, so that checking again gives the same result.
- `publishReport` writes `INTAKE_{d}.json`, also when the delivery is not sufficient.
- A decider compares the share of usable files with `nightshift.intake.minimum-completeness` (default 80%). It counts files, not stores, because each file is imported on its own. Below the threshold, the step `refuseDelivery` fails the job and says why.
- All steps run again on a restart, since the usual reason for one is that more files have arrived.

**3–5. Store file imports** (generic, one partition per store file, declared by one method)
- Steps: `load` → `markProcessed`. Only files the intake has approved are read, with exactly the approved content, whatever the status of the store's other files is.
- Each record is validated, checked against the products and mapped. Sales lines get their gross amount and the tax included in it; voided ones are left out.
- Bad records are rejected up to a limit per file, then that file's import fails while the other stores go on. Temporary database errors are retried.
- A restart continues each failed partition at its last committed chunk. A corrected file needs a rerun of intake and import.

**Missing files:** a day with enough usable files is processed without the others, and the gaps show up in the reconciliations. When a missing file arrives, the date is processed again with the `rerun` parameter.

**6. `salesReconciliationJob`** (generic)
- Compares Σ gross sales with takings per store, register and means of payment.
- Findings: `CASH_SHORT`, `CASH_OVER` (tolerance 0.50 EUR, configurable), `CARD_MISMATCH`, `VOUCHER_MISMATCH` (no tolerance), `MISSING_TENDER`, `MISSING_SALES`.
- Findings go to `central.recon_discrepancy`, and an export step publishes them as `RECON_SALES_{d}.csv`. The job ends as `COMPLETED_WITH_DISCREPANCIES` when there are any.

**7. `inventoryReconciliationJob`** (generic, same step class as job 6)
- Expected stock = latest closing stock before the day − sold + returned + received ± adjustments, compared with the count.
- Findings: `SHRINKAGE`, `SURPLUS` (tolerance 2% of the expected quantity, configurable), `NOT_COUNTED` for an article missing in the count. They carry the difference valued at cost.
- A store is compared only when both its count and its sales are known; otherwise everything it sold would look like shrinkage. A second reconciliation step reports such stores with one `STORE_NOT_RECONCILED` each instead of one finding per article.

**8. `centralConsolidationJob`** (bespoke: `CentralConsolidationJobConfig`)
- `guard` refuses to post a day unless all imports and reconciliations have completed, no import has run since the reconciliations, and the imported data still exists. Without the last check, repeating an old day after housekeeping would erase its figures.
- `postSalesFacts` replaces the day's `daily_sales_fact` rows in one transaction.
- `updateStockPositions` (chunk, paging reader) sets the closing stock: what was counted, otherwise what the books say. The variance is recorded where it means something.
- `summarizeStores` calculates revenue, transactions, average basket, return rate, shrinkage value and number of findings per store.
- Repeating an earlier day changes its closing stock, so the days after it have to be repeated as well.

**9. `financeExportJob`** (generic)
- Debits the reported takings (cash, card, voucher clearing) and credits revenue and VAT per tax code. Accounts are kept in `central.ledger_account`.
- Takings never match sales to the cent, so the difference has accounts of its own: cash differences for registers that have reported their cash, unreconciled takings for everything else.
- Takings and sales come from different tables. The journal therefore balances only if import and posting agree and every posting has an account; otherwise the step fails and nothing is published.
- Output: fixed-width lines with a header (date, currency, document number) and a trailer (line count, Σ debit, Σ credit), plus a `.sha256` file.

**10. `endOfDayCloseJob`** (bespoke: `EndOfDayCloseJobConfig`)

```
endOfDayCloseJob(businessDate = D)
  openDay                  warns about days out of order
  restoreInbox             for reruns: brings back archived files, newer ones in the inbox win
  [1] masterDataSyncJob
  [2] storeFileIntakeJob   fails when too few files are usable; restart when more have arrived
  imports                  side by side: [3] sales, [4] inventory, [5] tender (each partitioned per store)
  reconciliations          side by side: [6] sales, [7] inventory
  [8] centralConsolidationJob
  [9] financeExportJob
  publishRejects           REJECTS_{d}.csv
  publishSummary           EOD_SUMMARY_{d}.json and .md
  archiveInbox             archive/{date}.zip, never overwritten
  cleanUp                  staging after 30 business days, batch metadata after 400 days (configurable)
  closeDay                 CLOSED | CLOSED_WITH_EXCEPTIONS, then DayNotifier (log entry by default)
```

- Between the jobs, the business day moves on to its next status (`INTAKE_DONE`, `IMPORTED`, …), so an interrupted day shows how far it has come.
- On a restart, completed jobs are skipped and the pipeline continues with the one that failed. A job that was repaired by hand in the meantime counts as done; one that had already run before the day was started is refused, because its results may be outdated.
- A day is closed with exceptions when a file is missing or unusable, a record was rejected or a discrepancy was found.
- **Late files after closing:** put them into the inbox together with a new manifest and start the job with the next `rerun` number. The archived files are added automatically.

**Extensibility check:** [`docs/jobs.md`](jobs.md#add-a-job-of-your-own) adds an eleventh job, order proposals, with one bean method.

---

## 6. Example data and outputs

**Committed sample data:** `sample-data/inbox/2026-12-16` (clean baseline plus opening stock) and
`2026-12-17` (with defects). It covers 6 stores, about 120 SKUs, roughly 4–6k sales lines per day, and uses EUR.

- Store `0005` sends legacy **fixed-width** sales files; store `0003` sends **XML** inventory; the others send CSV.

**Planted defects on day 2 and how they are handled**

| Defect | Store | Expected handling |
|---|---|---|
| 12 additional sales lines that cannot be accepted (bad price, negative quantity, unknown SKU, duplicate and others) | 0001, 0002 | Skipped and written to `ops.reject_record` and `REJECTS_{d}.csv`; job ends `COMPLETED_WITH_SKIPS` |
| Checksum mismatch on inventory file | 0006 | Quarantined; the store is reported as `STORE_NOT_RECONCILED`; book stock carried on |
| Tender file missing (late store) | 0004 | Store marked `LATE`; `MISSING_TENDER` for its registers; takings booked as unreconciled; day ends `CLOSED_WITH_EXCEPTIONS`; rerun when the file arrives |
| Day-1 sales file sent again (same sha256) | 0002 | Detected as a duplicate and ignored |
| Cash short by 37.40 EUR on register 2 | 0002 | `CASH_SHORT` discrepancy |
| Shrinkage on 3 SKUs | 0003 | `SHRINKAGE` with value at cost |

**Generator:** `SampleDataGenerator` (deterministic seed; options `--stores --days --lines-per-store
--defects`), run with `docker compose run --rm nightshift generate --out=/data/inbox …` or directly with Java. The
committed sample data is the generator's own output, so it can be reproduced.

**Outputs per business date**

```
/data/outbox/{date}/
├── INTAKE_{d}.json             intake result per store
├── REJECTS_{d}.csv             every skipped record, with reason, file and line number
├── RECON_SALES_{d}.csv         sales vs tender discrepancies
├── RECON_INVENTORY_{d}.csv     stock discrepancies, valued at cost
├── GL_JOURNAL_{d}.dat (+ .sha256)  fixed-width journal for the ERP
└── EOD_SUMMARY_{d}.json / .md  day KPIs, per-store status, exceptions
/data/archive/{date}.zip
/data/quarantine/{date}/…       rejected files with a .reason file
```

Expected outputs for both sample days are committed under `docs/example-output/`. They are produced
from the end-to-end test's golden files, so they cannot drift from the code.

---

## 7. Logging and observability

- **Logging:** SLF4J + Logback on the console; whoever runs the process decides where it goes.
  - By default readable lines, marked with execution, business date and step.
  - Profile `docker`: one JSON object per line in ECS format.
- **Context fields:** `job`, `jobExecutionId`, `step`, `businessDate`, and `storeId` in partitions. Every step sets them itself, so they are right on pooled threads as well.
- **Level policy:**
  - INFO: start and end of every job and step, who has asked for a run, each status of the day, and files that were published, archived or restored.
  - WARN: per-store anomalies (late, quarantined), repetitions after temporary errors, refused requests from other websites, and days closed with exceptions.
  - DEBUG: individual rejects (they are always persisted to the reject table) and the start of partitions.
  - ERROR: failures, with their reason and a restart hint.
- Example summary line:
  `salesImportJob COMPLETED_WITH_SKIPS [exec=42 date=2026-12-17] 3.2s read=5412 written=5400 skipped=12 {INVALID_PRICE=5, UNKNOWN_SKU=4, NEGATIVE_QTY=3}`
- **Metrics** at `/actuator/prometheus`: Spring Batch's timers for jobs and steps, counters for rejects and discrepancies, and the result of the latest business day (`nightshift_day_*`: status, deliveries, rejects, discrepancies, revenue). The latter are read from the database, because counters vanish with the process and miss jobs run from the command line.
- **Dashboard:** Grafana with a provisioned dashboard, in the Compose profile `observability`.
- **Actuator:** `health` (DB and free space on `/data`), `info`, `metrics`, `prometheus`. Nothing else is exposed.

---

## 8. Operations surface

| Method and path | Purpose |
|---|---|
| `GET /api/v1/jobs` | All jobs with descriptions |
| `POST /api/v1/jobs/{name}/executions` `{businessDate, rerun?}` | Start a job in the background, or continue the last run if it has failed (202) |
| `GET /api/v1/executions` `?businessDate&job&limit` | Latest executions, including those started by the end-of-day job |
| `GET /api/v1/executions/{id}` | One execution with its steps, counts and the cause of a failure |
| `POST /api/v1/executions/{id}/restart` · `/stop` | Continue or stop a run |
| `GET /api/v1/business-days` · `/{date}` | Status of the days; one day with its stores |
| `GET /api/v1/business-days/{date}/discrepancies` · `/rejects` | Findings, page by page |

- Errors are RFC 9457 problem details. The API is documented at `/swagger-ui.html`.
- **One job at a time**, across all processes, with automatic recovery after a crash of the application or the database (ADR-0004).
- **Schedule:** `nightshift.schedule.end-of-day-cron` runs the end-of-day job for the day before; off by default. If it fires several times a night, for example `0 30 2-6 * * *`, a failed day is continued and a closed one left alone.
- **Command line:** `run <job> <date> [--rerun]` and `restart <execution id>` run one job and end with exit code 0 (completed), 1 (failed) or 2 (refused).
- **No login:** the API listens on this computer only, unless `NIGHTSHIFT_ADDRESS` says otherwise.
- **Runbook** ([`docs/runbook.md`](runbook.md)): find the reason, continue, process a day again, release a quarantined file, back up and restore.

---

## 9. Testing strategy and the 95% gate

| Layer | Tooling | What is covered |
|---|---|---|
| Unit | JUnit 6, AssertJ, Mockito, `@TempDir` | Every framework class: reader and writer factories, `RecordLayout`, SQL generation, merge-join (all key orderings, empty sides, unsorted input raises an error), reconcilers and tolerance boundaries, skip classification, tasks, validators, logging; domain mappers |
| Job integration | `@SpringBootTest` + Testcontainers PostgreSQL (`@ServiceConnection`, one shared container) | Per job: happy path; defective input (skip counts, reject rows); empty input (`NOOP`); idempotent rerun (no duplicates); **restart after an injected failure resumes at the checkpoint**; output files compared with golden files |
| End to end | Full `endOfDayCloseJob` over the committed sample data for both days | Final DB state and outbox golden files |
| Web | `MockMvcTester` on the whole application | API including errors; jobs that are really run |
| Interruption | PostgreSQL | Every job continued after an interruption behind its last record; crash, stop and shutdown in the middle of an import |
| Architecture | ArchUnit | Module dependency rule, no field injection, no retail types in the framework, no `System.out`, jobs only through the factory or a `*JobConfig` class |
| Container smoke | `scripts/smoke-test` | `compose up`, trigger EOD, wait for COMPLETED, assert outbox files |

- **Gate:** JaCoCo `check` in `verify` for each module: **line ≥ 95%, branch ≥ 90%**. Nothing is excluded.
- The gate is active from phase 0, so coverage never has to catch up later. A module with code but no tests counts as 0%; JaCoCo alone would skip the check.
- `./mvnw verify` needs Docker for Testcontainers; Docker 29.9 is available on this machine.
- **Not built:** a PIT mutation-testing profile. Instead, defects were put into the code by hand in every phase to see that tests notice them.

---

## 10. Docker

**`docker/Dockerfile`** (two stages)
1. Maven builds the application, with a cache for the libraries. Spring Boot's tools split it into layers.
2. `eclipse-temurin:25-jre-noble` runs it as an unprivileged user, with a health check that needs no extra tools.

**`compose.yaml`**

| Service | Profile | Purpose |
|---|---|---|
| `postgres` | default | Database with a named volume |
| `seed` | default | Copies the sample files into the inbox once, when the data directory is new |
| `nightshift` | default | The application (port 8085), with a read-only file system and without privileges. `./runtime/data` holds its files |
| `prometheus` (9095), `grafana` (3005) | `observability` | Metrics and dashboard |
| `adminer` (8086) | `tools` | A look into the database |

All ports are bound to `127.0.0.1` and can be changed in `.env`. There are no default passwords: without them, Compose refuses to start.

**Scripts** (each for PowerShell and bash)
- `create-env` creates `.env` with random passwords, and leaves an existing file alone.
- `run-eod` closes a day and waits for the result.
- `smoke-test` builds and starts everything from nothing in an environment of its own, closes both sample days, compares all results with `docs/example-output` and cleans up.

---

## 11. Implementation phases

Every phase ends with `./mvnw verify` passing, including the coverage gate.

| Phase | Deliverable | Done when |
|---|---|---|
| 0. Scaffold ✅ | Maven wrapper, parent POM + 2 modules, Spotless, Enforcer, JaCoCo gate, `.gitignore`, `.editorconfig`, `.gitattributes`, README skeleton, ADR-0001 (blueprints), ADR-0002 (single DB and transaction manager), ADR-0003 (idempotency and restart) | The empty build passes on JDK 25 and 26, and every gate is shown to fail when violated |
| 1. Framework ✅ | All `dev.nightshift.framework` packages + unit tests; a short check against the real Batch 6.1.1 API | Framework module coverage ≥ 95%; restart, rerun and retry are proven on PostgreSQL |
| 2. App foundation ✅ | Boot app, properties, Flyway migrations, domain records, repositories, Testcontainers base test, generator + committed sample data | The context loads against PostgreSQL; migrations are tested; an independent audit of the sample data finds exactly the planted defects |
| 3. Ingestion ✅ | Jobs 1–5 + integration tests | All scenarios pass per job |
| 4. Reconcile, consolidate, export ✅ | Jobs 6–9 + golden files | All scenarios pass per job; results match a second calculation from the raw files |
| 5. Orchestration ✅ | Job 10, housekeeping, business-day state machine, end-to-end test over 2 days | All outputs of both days match `docs/example-output`, which was checked against a second calculation |
| 6. Ops surface ✅ | REST API, OpenAPI, scheduler, CLI mode + tests | API tests pass; the real process was killed during imports and lost nothing |
| 7. Observability and Docker ✅ | Logging profiles, metrics, Dockerfile, compose, Grafana dashboard, scripts, smoke test | The smoke test passes with PowerShell and bash |
| 8. Docs and hardening ✅ | `architecture.md`, `jobs.md`, `runbook.md`, final review | Every command of the runbook was carried out, the guide for new jobs was followed in a copy, all gates pass |

---

## 12. Risks and mitigations

| Risk | Mitigation |
|---|---|
| API changes in Spring Batch 6 / Boot 4: packages moved to `org.springframework.batch.infrastructure.*`, `JobOperator` replaced `JobLauncher`, `JobOperatorTestUtils` | Resolved in phase 1: the code follows the 6.1.1 sources. Findings are recorded in ADR-0002 and ADR-0003 |
| Different JDKs on developer machines | Resolved in phase 0: compiled with `--release 25`; tests and coverage work on JDK 25 and 26; older JDKs are rejected |
| Antivirus or proxy re-signs HTTPS traffic, so Java rejects Maven Central | README troubleshooting entry (Java uses the Windows certificate store). Containers are not affected (checked in phase 7) |
| Locale-dependent output (a Polish default locale writes `37,40`) | Files and logs are written with `Locale.ROOT`; tests also run under a non-English locale |
| Testcontainers 2.x artifact renames | Resolved in phase 1 (`testcontainers-postgresql`) |
| Covering configuration and glue code | Glue stays thin because jobs are declarations; integration tests load the real context |
| Parallel partitions exhausting connections | Thread count is checked against the Hikari pool size at startup. A partition needs 1 connection, a reconciliation 3 (two open queries and the transaction) |
| springdoc compatibility with Boot 4.2 | Resolved in phase 6: works with 3.3.0. Its `swagger-core` asks for a newer Jackson than Spring Boot provides, which the build rules allow as a documented exception |

---

## 13. Decisions to confirm (defaults in bold)

1. Stack: **Java 25 + Spring Boot 4.2.1 / Spring Batch 6.1.1 + Maven + PostgreSQL 18**
2. Modules: **2 (framework + app)** vs a single module
3. Coverage gate: **line ≥ 95%, branch ≥ 90%** vs both at 95%
4. Extras: **Prometheus/Grafana profile and Swagger UI included**; GitHub Actions CI and PIT **not included** unless wanted
5. Base package: **`dev.nightshift`**
6. Git: work on a `feature/eod-batch-platform` branch; **commits per phase only if you ask**
