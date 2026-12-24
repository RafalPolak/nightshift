# Nightshift

A retail end-of-day batch platform built with Spring Batch. Stores send their sales, inventory and tender files after
closing. Nightshift validates them, reconciles them, loads them into one central database and closes the business day.

> **Status:** phases 0 to 6 of 8 are done: all ten jobs, a REST API, a nightly schedule and a command line. Docker images,
> monitoring and the runbook follow. The [implementation plan](docs/PLAN.md) describes the remaining phases.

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

## Try it

Until there is a Docker Compose file (phase 7), start a database by hand. The usual ports 5432 and 8080 are often taken
by other projects, so this example uses 5439 and 8085:

```powershell
docker run -d --name nightshift-db -e POSTGRES_USER=nightshift -e POSTGRES_PASSWORD=nightshift -p 127.0.0.1:5439:5432 postgres:18-alpine
```

Build the application and put the sample files into its inbox:

```powershell
.\mvnw.cmd -DskipTests package
```

```powershell
New-Item -ItemType Directory -Force runtime\data | Out-Null; Copy-Item -Recurse sample-data\inbox runtime\data\inbox
```

Set these variables in every PowerShell window you use for this example:

```powershell
$env:NIGHTSHIFT_DB_URL = 'jdbc:postgresql://localhost:5439/nightshift'; $env:NIGHTSHIFT_DB_PASSWORD = 'nightshift'; $env:NIGHTSHIFT_PORT = '8085'
```

Start the server:

```powershell
java -jar nightshift-app\target\nightshift-app-0.1.0-SNAPSHOT.jar
```

Now open <http://localhost:8085/swagger-ui.html>, or close both sample days from a second PowerShell window:

```powershell
Invoke-RestMethod -Method Post http://localhost:8085/api/v1/jobs/endOfDayCloseJob/executions -ContentType application/json -Body '{"businessDate":"2026-12-16"}'
```

```powershell
Invoke-RestMethod -Method Post http://localhost:8085/api/v1/jobs/endOfDayCloseJob/executions -ContentType application/json -Body '{"businessDate":"2026-12-17"}'
```

The results are in `runtime\data\outbox`, for example the summary `2026-12-17\EOD_SUMMARY_20261217.md`.

A single job can also be run without the server, from a window with the variables above. The exit code is 0 when the job
has completed, 1 when it has failed and 2 when it could not be started:

```powershell
java -jar nightshift-app\target\nightshift-app-0.1.0-SNAPSHOT.jar run endOfDayCloseJob 2026-12-17 --rerun
```

To remove the example again, stop the server, delete the directory `runtime` and remove the database:

```powershell
docker rm -f nightshift-db
```

### Settings

| Environment variable | Default | Meaning |
|---|---|---|
| `NIGHTSHIFT_DB_URL`, `NIGHTSHIFT_DB_USER`, `NIGHTSHIFT_DB_PASSWORD` | local database `nightshift` | Database connection |
| `NIGHTSHIFT_DATA` | `./runtime/data` | Directory with inbox, outbox, archive and quarantine |
| `NIGHTSHIFT_PORT` | `8080` | Port of the API |
| `NIGHTSHIFT_ADDRESS` | `127.0.0.1` | The API has no login, so by default only this computer can reach it |
| `NIGHTSHIFT_END_OF_DAY_CRON` | `-` (off) | When to close the day before, for example `0 30 2-6 * * *` for 2:30 with hourly retries |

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
- [ADR-0004: One job at a time, guarded by the database](docs/adr/0004-one-job-at-a-time.md)

## Troubleshooting

**`PKIX path building failed` while Maven downloads dependencies.** Antivirus software or a company proxy re-signs
HTTPS traffic with a root certificate that Windows trusts but the JDK does not know. Let Java use the Windows
certificate store in the current session:

```powershell
$env:MAVEN_OPTS = '-Djavax.net.ssl.trustStoreType=Windows-ROOT'
```

**Rancher Desktop loses Docker a few minutes after its start.** If its log says `unable to verify the first certificate`,
Rancher rejects the certificate of its own Kubernetes and gives up. Nightshift does not need Kubernetes, so it can be
switched off. This restarts the containers:

```powershell
rdctl set --kubernetes.enabled=false
```

## License

[Apache License 2.0](LICENSE)
