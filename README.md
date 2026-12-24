# Nightshift

A retail end-of-day batch platform built with Spring Batch. Stores send their sales, inventory and tender files after
closing. Nightshift validates them, reconciles them, loads them into one central database and closes the business day.

> **Status:** phases 0 to 5 of 8 are done: the build with its quality gates, the generic framework, and all ten jobs. They
> run in the tests; starting them from outside comes with phase 6. The [implementation plan](docs/PLAN.md) describes the
> jobs and the remaining phases.

## Requirements

- JDK 25 or newer, with `JAVA_HOME` pointing to it
- Docker, running: the integration tests start PostgreSQL in a container

Maven does not have to be installed. The included wrapper downloads a pinned version and verifies its checksum.

## Build

The commands are for PowerShell. On Linux and macOS use `./mvnw` instead of `.\mvnw.cmd`.

| Task | Command |
|---|---|
| Full build with all checks | `.\mvnw.cmd clean verify` |
| Unit tests only, without Docker | `.\mvnw.cmd test` |
| Format the code | `.\mvnw.cmd spotless:apply` |

The coverage report of each module is written to `<module>/target/site/jacoco/index.html`.

## Quality gates

`verify` fails when one of these is violated:

- **Coverage:** at least 95% of lines and 90% of branches, for each module on its own. A module that has code but no
  tests counts as 0%.
- **Format:** palantir-java-format, checked by Spotless.
- **Build rules:** JDK 25 or newer, Maven 3.9 or newer, no downgraded transitive dependencies, no JUnit 4.

Unit tests are named `*Test`, integration tests `*IT`. Both count towards coverage. All tests run under a Polish locale,
so that output depending on the locale of the server is noticed.

## A job in one method

Jobs are described with typed blueprints; `BlueprintJobFactory` turns them into Spring Batch jobs. This import reads one
file per shop in parallel, rejects bad records one by one, continues after the last committed chunk when restarted, and
replaces its own rows when rerun:

```java
Job orderImport = factory.create(new JobBlueprint("orderImportJob", "Orders of all shops",
    FileImportStep.of(
            "load",
            OrderInput.class,                                  // record with Bean Validation annotations
            date -> List.of(new InputFile("shop1", path, FileFormat.csv())),
            (input, run) -> new OrderLine(run.businessDate().value(), run.requireKey(), input.orderNo()),
            TableWrite.insert("order_line", OrderLine.class)
                .replacing(Match.date("business_date"), Match.key("shop")))
        .partitionedBy("shop")));
```

`ReconciliationStep` compares two queries key by key, `ExportStep` writes a query to a file, and `TaskStep` runs a single
piece of work.

## Modules

| Module | Purpose |
|---|---|
| [`nightshift-framework`](nightshift-framework) | Generic building blocks for batch jobs, free of retail concepts |
| [`nightshift-app`](nightshift-app) | The retail domain, the ten jobs and their operations surface |

[`sample-data`](sample-data) holds the files of six stores for two business days, including planted defects, and explains
how to generate more.

## Jobs

| # | Job | What it does |
|---|---|---|
| 1 | `masterDataSyncJob` | Brings stores, products and opening stock up to date |
| 2 | `storeFileIntakeJob` | Checks what the stores have delivered and sets unusable files aside |
| 3 | `salesImportJob` | Imports till transactions, all stores in parallel |
| 4 | `inventoryImportJob` | Imports stock counts |
| 5 | `tenderImportJob` | Imports takings by register and means of payment |
| 6 | `salesReconciliationJob` | Compares sales with takings |
| 7 | `inventoryReconciliationJob` | Compares expected with counted stock |
| 8 | `centralConsolidationJob` | Posts the reconciled day to the central tables |
| 9 | `financeExportJob` | Writes the balanced journal for the general ledger |
| 10 | `endOfDayCloseJob` | Runs all of them in order, publishes the day summary, archives the files and closes the day |

Seven of the ten are declared with generic steps in four files:

- imports: [`MasterDataJobs`](nightshift-app/src/main/java/dev/nightshift/app/jobs/imports/MasterDataJobs.java) and
  [`StoreFileImportJobs`](nightshift-app/src/main/java/dev/nightshift/app/jobs/imports/StoreFileImportJobs.java)
- reconciliations:
  [`ReconciliationJobs`](nightshift-app/src/main/java/dev/nightshift/app/jobs/recon/ReconciliationJobs.java)
- export: [`ExportJobs`](nightshift-app/src/main/java/dev/nightshift/app/jobs/export/ExportJobs.java)

[`docs/example-output`](docs/example-output) shows what the end-of-day job produces for the two sample days, for example
the [summary of the second day](docs/example-output/2026-12-17/EOD_SUMMARY_20261217.md). The tests compare every run with
these files, so they always match the code.

## Documentation

- [Implementation plan](docs/PLAN.md)
- [ADR-0001: Declare jobs through generic step blueprints](docs/adr/0001-generic-step-blueprints.md)
- [ADR-0002: One database and one transaction manager](docs/adr/0002-single-database-and-transaction-manager.md)
- [ADR-0003: Idempotency, restart and rerun](docs/adr/0003-idempotency-and-restart.md)

## Troubleshooting

**`PKIX path building failed` while Maven downloads dependencies.** Antivirus software or a company proxy re-signs
HTTPS traffic with a root certificate that Windows trusts but the JDK does not know. Let Java use the Windows
certificate store in the current session:

```powershell
$env:MAVEN_OPTS = '-Djavax.net.ssl.trustStoreType=Windows-ROOT'
```

## License

[Apache License 2.0](LICENSE)
