# Architecture

How Nightshift is built, and why. For using it, see the [runbook](runbook.md); for the individual jobs, see
[jobs](jobs.md).

## The task

Stores close in the evening and deliver files: what they have sold, counted and taken in. Overnight, all of this has to
become one consistent picture of the day in the central database, plus a journal for finance. Files arrive late, twice or
damaged. Computers crash. In the morning, every sale must have been counted exactly once, and everything unusual must be on
a list for people to look at.

## Overview

```mermaid
flowchart LR
    stores["Stores<br>sales, stock counts, takings"] --> inbox
    hq["Headquarters<br>stores, products"] --> inbox
    inbox[/"inbox"/] --> intake["Intake<br>complete and unchanged?"]
    intake -->|unusable| quarantine[/"quarantine"/]
    intake -->|approved| staging[("staging")]
    staging --> recon["Reconciliations"]
    recon -->|differences| central[("central")]
    staging --> posting["Posting"]
    recon --> posting
    posting --> central
    central --> outbox[/"outbox<br>journal, reports, summary"/]
    inbox -->|when the day is closed| archive[/"archive"/]
```

One application runs all jobs. It has a REST API, a schedule and a command line, which all start jobs in the same way. It
needs a PostgreSQL database and a directory for files, and nothing else. Prometheus and Grafana can be added to watch it.

## Two modules

```mermaid
flowchart TB
    subgraph app["nightshift-app: the retail business"]
        api["api"] --> ops["ops<br>start, stop, observe"]
        jobs["jobs<br>the ten jobs"] --> files["files<br>names and contents"]
        jobs --> domain["domain"]
        ops --> domain
        files --> domain
    end
    subgraph framework["nightshift-framework: batch jobs in general"]
        blueprint["blueprint"] --> io["io"]
        blueprint --> recon["recon"]
        blueprint --> fault["fault"]
        blueprint --> observability["observability"]
    end
    app --> framework
```

The framework knows nothing about stores or sales. Tests check this, and also that jobs do not know who starts them, and
that packages do not depend on each other in circles.

## Jobs are descriptions

Most batch jobs do one of a few things: read files into a table, compare two sets of data, or write a query to a file. In
Nightshift, each of these exists once, as a generic step:

| Step | Its type parameters |
|---|---|
| `FileImportStep<I, O>` | the record in the file and the record in the table |
| `ReconciliationStep<K, L, R, D>` | the common key, the two sides and the difference |
| `ExportStep<T>` | the line of the file |
| `TaskStep` | none: one piece of work in one transaction |

A job lists its steps, and `BlueprintJobFactory` turns the list into a Spring Batch job. This way, seven of the ten jobs fit
into four files. The compiler checks that reader, mapping and table belong together, and there are no bean names in strings.
The other three jobs have a flow of their own. They are written by hand, but use the same conventions and, where it fits,
the same steps. See [ADR-0001](adr/0001-generic-step-blueprints.md) and
[how to add a job](jobs.md#add-a-job-of-your-own).

Record classes describe the data only once: the columns of a CSV file, the positions in a fixed-width file and the columns
of a table are all derived from their components.

## Exactly once

This is the heart of the design. It rests on four decisions:

1. **Data and checkpoint are committed together.** Business tables and the metadata of Spring Batch are in the same
   database, so each block of 500 records is saved in one transaction with the note that it is done. After a crash, either both
   are there or neither is ([ADR-0002](adr/0002-single-database-and-transaction-manager.md)).
2. **A date can be processed only once by accident.** The date identifies a run, so a second start is refused. Processing it
   again must be asked for, and then replaces what was there ([ADR-0003](adr/0003-idempotency-and-restart.md)).
3. **Only checked content is imported.** The intake compares each file with its manifest and remembers its checksum. A file
   that changes afterwards is refused.
4. **One job at a time.** A lock in the database prevents two processes from working on the same tables. It disappears with
   its connection, so a crash cannot leave it behind ([ADR-0004](adr/0004-one-job-at-a-time.md)).

What happens when something goes wrong:

| Event | Effect |
|---|---|
| A record is unusable | It is set aside with its reason, and the import goes on. After 100 of them, the import of this file fails |
| A temporary database error | The transaction is repeated up to three times |
| A file is missing or damaged | The day is processed without it if at least 80 percent of the files are usable. The gap is reported |
| The application is stopped | The job ends at its next checkpoint and continues at the next start |
| The application or the database crashes | The next start marks the run as failed and continues at the last checkpoint |
| A result file is being written | It gets its final name only when it is complete and has passed its check |

All of these are tested, in part by killing the application and the database during large imports and comparing every sales
line afterwards.

## A business day

```mermaid
stateDiagram-v2
    direction LR
    [*] --> OPEN
    OPEN --> INTAKE_DONE
    INTAKE_DONE --> IMPORTED
    IMPORTED --> RECONCILED
    RECONCILED --> POSTED
    POSTED --> EXPORTED
    EXPORTED --> CLOSED: nothing unusual
    EXPORTED --> CLOSED_WITH_EXCEPTIONS: something to look at
    CLOSED --> OPEN: rerun
    CLOSED_WITH_EXCEPTIONS --> OPEN: rerun
```

There is no status for a failure. The day stays where it is, and the run knows what has failed.

## Data

| Schema | Content | How long |
|---|---|---|
| `staging` | Imported records, day by day | 30 business days |
| `central` | Stores, products, daily sales, stock, differences, summaries | For good |
| `ops` | Status of days and stores, checksums of files, rejected records | For good |
| `batch` | What Spring Batch remembers about runs | 400 days |

Flyway creates all tables. Each import can be repeated, because the archive keeps the original files.

## Observing it

- **Log:** one line per step and job with duration and counts. In containers it is JSON, with job, run, date, step and store
  as fields.
- **Reasons:** when something fails, its reason is passed up to the job that was started, in one line that a person can
  understand.
- **Metrics:** durations from Spring Batch, and the result of the latest day read from the database, so that they are right
  after a restart as well.

## Limits

Deliberately left out, and what it would take:

- **Login for the API.** It listens on the local computer only, and refuses requests from other websites. To open it to
  others, put a gateway with a login in front of it or add Spring Security.
- **More than one computer.** Files are imported in parallel by the threads of one process. That is plenty here: a day with 60
  stores and 300,000 sales lines takes well under a minute. To spread the work, Spring Batch's remote partitioning could be
  added in the framework, without a change to the jobs. All computers would need to see the same files.
- **A restart of the database during a run** frees the lock while the application may still be finishing its job. The
  application itself does not start another one then, but a second process could.
- **Notifications** go to the log. To send mails or messages, replace the bean `DayNotifier`.
