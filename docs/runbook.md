# Runbook

For whoever looks after the nightly run. All commands are for PowerShell in the project directory and for the system
started with Docker Compose. On Linux and macOS, use the `.sh` scripts of the same name. Every request to the API can also
be sent from [Swagger UI](http://localhost:8085/swagger-ui.html).

| Situation | What to do |
|---|---|
| Is everything all right? | [Check the last days](#check-the-last-days) |
| A day is not closed | [Find the reason](#find-the-reason), then [continue](#continue-a-failed-day) |
| A file arrives late or in a new version | [Process a day again](#process-a-day-again) |
| A file in the quarantine is right after all | [Release a file from the quarantine](#release-a-file-from-the-quarantine) |
| What is it doing right now? | [Follow a run in the log](#follow-a-run-in-the-log) |
| Something is running that should not | [Stop a run](#stop-a-run) |
| The computer or the database has crashed | [After a crash](#after-a-crash) |

**Two rules** cover nearly everything:

1. **Nothing has changed in the files that are already there?** Start the day again. It continues where it has stopped.
2. **A file has been replaced or added after the day was closed or imported?** Request a *rerun*. It processes the whole
   day again and replaces its results.

Neither creates duplicates. If you choose the wrong one, Nightshift refuses and says what to do instead.

## Check the last days

```powershell
(Invoke-RestMethod "http://localhost:8085/api/v1/business-days?limit=7") | Format-Table
```

| Status | Meaning |
|---|---|
| `CLOSED` | Done, nothing to do |
| `CLOSED_WITH_EXCEPTIONS` | Done, but somebody should read the summary: files were missing, records rejected or differences found |
| anything else | Not finished. The status shows how far the day has come |

What needs attention is at the end of the summary, `runtime\data\outbox\<date>\EOD_SUMMARY_<date>.md`. The files next to
it have the details:

| File | Content |
|---|---|
| `INTAKE_*.json` | What each store has delivered and what was wrong with it |
| `REJECTS_*.csv` | Every rejected record with file, line, reason and original text |
| `RECON_SALES_*.csv` | Differences between sales and takings |
| `RECON_INVENTORY_*.csv` | Differences between expected and counted stock |

The [dashboard](http://localhost:3005) shows the latest day, if it was started with `--profile observability`.

## Find the reason

`run-eod` prints it when a day fails. For a run in the past:

```powershell
$run = (Invoke-RestMethod "http://localhost:8085/api/v1/executions?job=endOfDayCloseJob&limit=1")[0]
(Invoke-RestMethod "http://localhost:8085/api/v1/executions/$($run.id)").steps | Where-Object problem | Format-List name, problem
```

The reason starts with the way to the problem, for example `load: 0003:` for the import of store 0003.

| Reason | Meaning | What to do |
|---|---|---|
| `No input file found for step stores …` | Headquarters has not delivered | Put the file into the inbox, [continue](#continue-a-failed-day) |
| `The delivery is not sufficient, 12 of 18 files are usable …` | Too many files are missing or unusable. `INTAKE_*.json` lists them | Wait for the files, [continue](#continue-a-failed-day). Or [accept fewer](#allow-more-than-usual-once) |
| `More than 100 records are unusable …` | The file is probably broken. An example follows. Continuing does not help, because the limit applies to the file | Get a new file, [rerun](#process-a-day-again). Or [accept more](#allow-more-than-usual-once) |
| `… is damaged and cannot give back …` | An archive of the day cannot be read any more | Put the named file into the inbox, for example from a backup. Files in the inbox are not taken from the archive. Then [continue](#continue-a-failed-day) |
| `… has changed since it was approved` | A file was replaced after its check | [Rerun](#process-a-day-again) |
| `… had already completed for … before …` | Somebody has run one of the jobs of this day on its own before | [Rerun](#process-a-day-again) |
| `The journal does not balance …` | Usually an account is missing in the table `central.ledger_account` | Add it, [continue](#continue-a-failed-day) |
| `PSQLException …`, `SQLTransientConnectionException …` | The database was not available | [Continue](#continue-a-failed-day) when it is back |

If that is not enough, the log has the complete errors. This prints the warnings and errors of the last day:

```powershell
docker compose logs --since 24h --no-log-prefix nightshift | Select-String '^{' | ForEach-Object { $_.Line | ConvertFrom-Json } |
    Where-Object { $_.log.level -ne 'INFO' } | ForEach-Object { "$($_.'@timestamp') $($_.log.level) $($_.message)" }
```

## Follow a run in the log

```powershell
docker compose logs -f --no-log-prefix nightshift | Select-String '^{' | ForEach-Object { $_.Line | ConvertFrom-Json } |
    ForEach-Object { "$($_.'@timestamp') $($_.log.level) $($_.message)" }
```

| Line | Meaning |
|---|---|
| `endOfDayCloseJob started [exec=57 date=2026-12-17] {rerun=1, startedBy=api}` | A job begins. `startedBy` is `api`, `schedule` or `command line` |
| `Continuing endOfDayCloseJob after execution 57, which has ended as FAILED` | The start continues an earlier run |
| `Continuing SALES_0003_20261217.csv after the last checkpoint` | An import goes on where it was interrupted |
| `salesImportJob.load COMPLETED_WITH_SKIPS 0.5s read=4243 written=4180 filtered=51 skipped=12` | A step has ended. *Filtered* records were left out on purpose, *skipped* ones were rejected |
| `Business day 2026-12-17 is now IMPORTED` | The day has reached its next status |
| `Store 0004 is LATE: …`, `Copied … to the quarantine: …` | Something is wrong with a delivery |
| `Repetition 1 after a temporary error: …` | The database has refused a write for a moment. A few are harmless, many are not |
| `Removed 703 rows of an earlier run from staging.sales_line` | A rerun replaces its results |
| `Published …`, `Moved 27 files of … to …`, `Restored 27 files from …` | What has happened to files |
| `Refused a request: …` | Somebody has asked the API for something that is not possible at the moment |

Every line of a job has its execution, date and step as fields, and those of an import also the store. To see each rejected
record as well, set `LOGGING_LEVEL_DEV_NIGHTSHIFT: DEBUG` in [`compose.override.yaml`](#change-settings).

## Continue a failed day

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-eod.ps1 -BusinessDate 2026-12-17
```

Completed jobs are skipped, and an import goes on after its last saved records. The nightly schedule does the same by
itself. The exit code is 0 when the day is closed, 1 when it has failed again, and 2 when it was not started. In the last
case, the message says why:

| Message | What to do |
|---|---|
| `… has already completed …` | Nothing. If files have changed, [rerun](#process-a-day-again) |
| `Another job is running …` | Wait, or [stop it](#stop-a-run) |

## Process a day again

For a late file, a corrected file or a second look at a closed day:

1. Put the file into `runtime\data\inbox\<date>\<store>`, together with a manifest that contains its checksum and number of
   records. Stores send both.
2. Request a rerun:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-eod.ps1 -BusinessDate 2026-12-17 -Rerun
```

The other files of the day come back from the archive by themselves. Where both have a file, the inbox wins.

**Later days have to follow in order,** because the stock of each day builds on the day before:

```powershell
foreach ($day in '2026-12-16', '2026-12-17') {
    powershell -ExecutionPolicy Bypass -File scripts\run-eod.ps1 -BusinessDate $day -Rerun
    if ($LASTEXITCODE -ne 0) { break }
}
```

The journal for the general ledger is written again as well. Its document number stays the same, for example
`NS-20261217`, so finance has to *replace* the first one and not add to it.

**After an outage of several days,** process the missed days in the same way, oldest first and without `-Rerun`. The
schedule takes care of the previous day only.

## Release a file from the quarantine

A file lands in the quarantine when it cannot be read or does not match its manifest in type, checksum or number of
records. The reason is next to it, in a file that ends with `.reason`. Ask the store to send file and manifest again. If the
file is right and only the manifest is wrong, you can correct the manifest yourself. Do this only if you know why they
differ: the checksum is there to notice damaged files.

This works for CSV files of a closed day. It takes the file from the quarantine and the manifest from the archive:

```powershell
$date = '2026-12-17'; $store = '0006'; $file = 'INVENTORY_0006_20261217.csv'
$manifestName = "MANIFEST_${store}_$($date.Replace('-', '')).json"
$inbox = "runtime\data\inbox\$date\$store"
$archive = "$env:TEMP\nightshift-$date"
Expand-Archive "runtime\data\archive\$date.zip" $archive -Force
New-Item -ItemType Directory -Force $inbox | Out-Null
Copy-Item "runtime\data\quarantine\$date\$store\$file" $inbox
$manifest = Get-Content "$archive\$store\$manifestName" -Raw | ConvertFrom-Json
$entry = $manifest.files | Where-Object name -eq $file
$entry.type = $file.Split('_')[0]
$entry.sha256 = (Get-FileHash "$inbox\$file").Hash.ToLower()
$entry.recordCount = @(Import-Csv "$inbox\$file").Count
$manifest | ConvertTo-Json -Depth 5 | Set-Content "$inbox\$manifestName" -Encoding utf8
Remove-Item -Recurse $archive
```

Then [process the day again](#process-a-day-again).

## Allow more than usual once

To accept a day with many missing files, or a file with many unusable records, run the day from the command line with
other limits. This closes a day for which only half of the files are usable, and accepts 500 unusable records per file:

```powershell
docker compose run --rm nightshift run endOfDayCloseJob 2026-12-17 --nightshift.intake.minimum-completeness=0.5 --nightshift.batch.skip-limit=500
```

Add `--rerun` if a file has been replaced. The exit codes are the same as above.

## Stop a run

```powershell
$run = (Invoke-RestMethod "http://localhost:8085/api/v1/executions?job=endOfDayCloseJob&limit=1")[0]
Invoke-RestMethod -Method Post "http://localhost:8085/api/v1/executions/$($run.id)/stop"
```

The run ends at its next checkpoint, usually within a second, and can be [continued](#continue-a-failed-day). Stopping the
application does the same: `docker compose stop nightshift` waits for the checkpoint.

## After a crash

Start the system and [continue the day](#continue-a-failed-day):

```powershell
docker compose up -d --wait
```

Nothing has to be repaired by hand. The next start notices runs that have died, marks them as failed and continues them.
This is also true when only the database was gone.

## Change settings

Ports, passwords and the schedule are set in `.env`, see [`.env.example`](../.env.example). For example, this line closes
the previous day at 2:30 and tries again every hour until 6:30:

```
NIGHTSHIFT_END_OF_DAY_CRON=0 30 2-6 * * *
```

All other settings can be given as environment variables in a file named `compose.override.yaml`:

```yaml
services:
  nightshift:
    environment:
      NIGHTSHIFT_RECONCILIATION_CASHTOLERANCE: "1.00"
```

| Environment variable | Default | Meaning |
|---|---|---|
| `NIGHTSHIFT_INTAKE_MINIMUMCOMPLETENESS` | `0.8` | Share of store files that must be usable for a day to be processed |
| `NIGHTSHIFT_BATCH_SKIPLIMIT` | `100` | Unusable records per file before its import fails |
| `NIGHTSHIFT_BATCH_CHUNKSIZE` | `500` | Records per transaction |
| `NIGHTSHIFT_BATCH_PARTITIONTHREADS` | `8` | Files imported at the same time. More need more database connections, which is checked at startup |
| `NIGHTSHIFT_RECONCILIATION_CASHTOLERANCE` | `0.50` | How far the cash of a register may be off, in EUR |
| `NIGHTSHIFT_RECONCILIATION_STOCKTOLERANCEPERCENT` | `2` | How far a stock count may be off, in percent |
| `NIGHTSHIFT_HOUSEKEEPING_STAGINGRETENTIONDAYS` | `30` | Business days for which imported records are kept |
| `NIGHTSHIFT_HOUSEKEEPING_METADATARETENTIONDAYS` | `400` | Days for which the history of runs is kept |
| `NIGHTSHIFT_ZONE` | `Europe/Berlin` | Time zone of the schedule |

Changes take effect with `docker compose up -d`.

### Change a password

A database keeps the password it was created with, so changing `.env` alone locks the application out. Set the new one in
the database first. This asks for it:

```powershell
docker compose exec postgres psql -U nightshift -c '\password'
```

Then write the same password into `.env` as `NIGHTSHIFT_DB_PASSWORD`, and run `docker compose up -d`. The password for Grafana
is changed in Grafana itself, in the profile of the user `admin`.

**After an update from a version with default passwords,** the database still has the password `nightshift`. Create `.env`
with `scripts/create-env`, set `NIGHTSHIFT_DB_PASSWORD=nightshift` in it, start the system, and then change the password as
described above.

## Back up and restore

The database and the directory `runtime\data` belong together, so back up both while no job is running:

```powershell
docker compose exec -T postgres pg_dump -U nightshift -Fc -f /tmp/nightshift.dump nightshift
docker compose cp postgres:/tmp/nightshift.dump nightshift.dump
Compress-Archive runtime\data nightshift-files.zip -Force
```

This puts both back. It replaces everything that is in the database now:

```powershell
docker compose stop nightshift
docker compose cp nightshift.dump postgres:/tmp/nightshift.dump
docker compose exec -T postgres pg_restore -U nightshift -d nightshift --clean --if-exists /tmp/nightshift.dump
Expand-Archive nightshift-files.zip runtime -Force
docker compose up -d --wait
```

**Before an update,** read what [has changed](../CHANGELOG.md) and make a backup. Then get the new version and start it with
the newest images:

```powershell
docker compose pull --ignore-buildable
docker compose build --pull
docker compose up -d --wait
```

If you use Grafana or Adminer, name their profiles in the first and the last command, for example
`docker compose --profile observability pull --ignore-buildable`. Changes to the database are made at startup.

The first two commands also bring security fixes for Java, the database and the systems they run on. Docker does not look
for them by itself, so run all three from time to time, even without a new version of Nightshift.

## Watch it automatically

These expressions for Prometheus are worth an alert:

| Expression | Fires when |
|---|---|
| `absent(nightshift_day_timestamp_seconds{status=~"CLOSED.*"} > time() - 60 * 3600)` | Yesterday is not closed at noon (UTC) |
| `up{job="nightshift"} == 0` | The application is down |

**What grows:** Nightshift removes imported records and the history of runs by itself, but never the files in `archive`,
`outbox` and `quarantine`. The health check at `/actuator/health` reports when the disk is nearly full.

**Who can use it:** the API has no login. Do not make it reachable from other computers without putting something in
front of it that has one. [Security](architecture.md#security) lists what Nightshift is protected against and what not.
