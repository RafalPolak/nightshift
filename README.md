# Nightshift

A retail end-of-day batch platform built with Spring Batch. Stores send their sales, inventory and tender files after
closing. Nightshift validates them, reconciles them, loads them into one central database and closes the business day.

Start with the [architecture](docs/architecture.md) to see how it works, with the [runbook](docs/runbook.md) to operate it,
or with [how to add a job](docs/jobs.md#add-a-job-of-your-own).

## Try it

All you need is Docker with Docker Compose. First, create the file `.env` with random passwords for the database and for
Grafana. On Linux and macOS, use `bash scripts/create-env.sh` instead:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\create-env.ps1
```

This builds the application and starts it with a database and the sample files:

```powershell
docker compose --profile observability up -d --build --wait
```

Close the two sample days. On Linux and macOS, use `scripts/run-eod.sh 2026-12-16` instead:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-eod.ps1 -BusinessDate 2026-12-16
```

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-eod.ps1 -BusinessDate 2026-12-17
```

| What | Where |
|---|---|
| Results, for example the summary `2026-12-17\EOD_SUMMARY_20261217.md` | `runtime\data\outbox` |
| API with Swagger UI | <http://localhost:8085/swagger-ui.html> |
| Dashboard | <http://localhost:3005> |
| Logs | `docker compose logs -f nightshift` |

The second day contains [planted defects](sample-data/README.md), so it is closed with exceptions. To run a single job
from the command line and get an exit code, use for example:

```powershell
docker compose run --rm nightshift run endOfDayCloseJob 2026-12-17 --rerun
```

Stop everything and delete the database with the first command, and the files with the second one:

```powershell
docker compose --profile observability down --volumes
```

```powershell
Remove-Item -Recurse -Force runtime
```

`--profile observability` adds Prometheus and Grafana and can be left out. `--profile tools` adds
[Adminer](http://localhost:8086) for a look into the database. All ports are reachable from this computer only.

### Settings

Ports, passwords and the schedule for Docker Compose are set in `.env`, which `scripts/create-env` makes from
[`.env.example`](.env.example). There are no default passwords, and Git ignores the file. The application itself understands
these environment variables:

| Environment variable | Default | Meaning |
|---|---|---|
| `NIGHTSHIFT_DB_URL`, `NIGHTSHIFT_DB_USER` | database and user `nightshift` on this computer | Database connection |
| `NIGHTSHIFT_DB_PASSWORD` | none | Password of the database user |
| `NIGHTSHIFT_DATA` | `./runtime/data` | Directory with inbox, outbox, archive and quarantine |
| `NIGHTSHIFT_PORT` | `8080` | Port of the API |
| `NIGHTSHIFT_ADDRESS` | `127.0.0.1` | The API has no login, so by default only this computer can reach it |
| `NIGHTSHIFT_END_OF_DAY_CRON` | `-` (off) | When to close the day before, for example `0 30 2-6 * * *` for 2:30 with hourly retries |
| `SPRING_PROFILES_ACTIVE` | none, `docker` in the image | `docker` writes logs as JSON |
| `NIGHTSHIFT_ENVIRONMENT` | `demo` | Name of the environment in the JSON logs, to tell several installations apart |

Limits, tolerances and retention are described in the [runbook](docs/runbook.md#change-settings).

## Development

Requirements:

- JDK 25 or newer, with `JAVA_HOME` pointing to it
- Docker, running: the integration tests start PostgreSQL in a container

Maven does not have to be installed. The included wrapper downloads a pinned version and verifies its checksum.

### Build

The commands are for PowerShell. On Linux and macOS use `./mvnw` instead of `.\mvnw.cmd`.

| Task | Command |
|---|---|
| Full build with all checks | `.\mvnw.cmd clean verify` |
| Unit tests only, without Docker | `.\mvnw.cmd test` |
| Format the code | `.\mvnw.cmd spotless:apply` |
| Test the whole system in containers | `scripts\smoke-test.ps1` or `scripts/smoke-test.sh` |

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

| Document | Content |
|---|---|
| [Architecture](docs/architecture.md) | How it is built, and why nothing is lost or counted twice |
| [Jobs](docs/jobs.md) | What each job reads, writes and checks, and how to add one |
| [Runbook](docs/runbook.md) | What to do when a day is not closed, a file is late or a computer crashes |
| [Example data](sample-data/README.md) | The sample files and their planted defects, and how to create larger ones |
| [Changes](CHANGELOG.md) | What has changed, and what to do when updating |
| [Plan](docs/PLAN.md) | The original plan with all details |

Decisions: [generic step blueprints](docs/adr/0001-generic-step-blueprints.md),
[one database](docs/adr/0002-single-database-and-transaction-manager.md),
[idempotency and restart](docs/adr/0003-idempotency-and-restart.md),
[one job at a time](docs/adr/0004-one-job-at-a-time.md).

## Troubleshooting

**`required variable NIGHTSHIFT_DB_PASSWORD is missing a value`** from Docker Compose. There is no file `.env` yet, or a
password is missing in it. There are no default passwords, so let the script create the file with random ones:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\create-env.ps1
```

If the file exists already, the script leaves it alone. Then add the missing password by hand.

**The application cannot log in to the database** after `.env` was created or changed. The database keeps the password it was
created with. The runbook says how to [change it](docs/runbook.md#change-a-password).

**The dashboard does not answer right after the start.** Grafana needs longer than the application, on a busy computer a
minute or more. `docker compose up --wait` does not wait until it is ready.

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
