# ADR-0003: Idempotency, restart and rerun

- Status: accepted
- Date: 2026-12-24

## Context

Night runs fail, stores deliver late, and corrected files arrive after a day was processed. Operators must be able to
run a job again without creating duplicates or losing rows. There are two different situations:

- **Restart:** a run failed or was stopped, and should continue where it left off.
- **Rerun:** a run completed, but its input has changed and the date must be processed again.

## Decision

1. `businessDate` identifies a job instance. Spring Batch refuses to run a completed instance again, which protects
   against accidental double processing.
2. A **restart** uses the same parameters. Completed steps are skipped, and a failed step continues after its last
   committed chunk.
3. A **rerun** adds the identifying parameter `rerun`, which creates a new job instance. `endOfDayCloseJob` passes the
   parameter on to its child jobs.
4. Each kind of table has one way of staying correct on a rerun:

   | Data | Method |
   |---|---|
   | Master data (`store`, `product`) | Upsert by natural key |
   | Staging and per-day facts | Delete the rows of that business date and store, then insert |

5. For staging data, the delete runs as **its own step** before the import step. On a restart the completed delete step
   is skipped, so rows that were already committed survive.
6. `ops.file_registry` stores the sha256 of every accepted file. A file that arrives twice is recognised and ignored.

## Consequences

- Upserting staging rows would not be enough. If a corrected file has fewer lines than the original, the surplus old
  rows would stay and distort the totals. Deleting first avoids this.
- Between the delete and the end of the import, staging is incomplete for that store and date. Readers of staging run
  only after the imports have finished, and `central` is never in this state because its replacement happens in one
  transaction.
- Every job needs two tests for this: a restart after a forced failure, and a rerun that leaves no duplicates or
  leftovers.

## Alternatives considered

- **A run id on every launch.** Convenient, but each launch becomes a new instance: restart stops working and
  accidental double processing goes unnoticed.
- **Keeping every version of the staging rows.** Gives full history, but every later query would have to select the
  right version. The archived input files already provide that history.
