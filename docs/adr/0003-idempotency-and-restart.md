# ADR-0003: Idempotency, restart and rerun

- Status: accepted
- Date: 2026-12-24

## Context

Night runs fail, stores deliver late, and corrected files arrive after a day was processed. Operators must be able to
run a job again without creating duplicates or losing rows. There are two different situations:

- **Restart:** a run failed or was stopped, and should continue where it left off.
- **Rerun:** a run completed, but its input has changed and the date must be processed again.

## Decision

1. `businessDate`, always passed as a `LocalDate`, identifies a job instance. Spring Batch refuses to run a completed
   instance again, which protects against accidental double processing.
2. A **restart** uses the same parameters. Completed steps are skipped, and a failed step continues after its last
   committed chunk. It always concerns the *latest* run of a date, which can be a rerun. An older run that has failed is
   never continued, because its checkpoints belong to data that has been replaced since.
3. A **rerun** adds the identifying parameter `rerun`, which creates a new job instance. `endOfDayCloseJob` passes the
   parameter on to its child jobs, and brings archived input files back before it starts them.
4. Each kind of table has one way of staying correct on a rerun:

   | Data | Method |
   |---|---|
   | Master data (`store`, `product`) | Upsert by natural key, but never replace a row from a later business date |
   | Staging and per-day facts | Delete the rows of that business date and store, then insert |

5. The delete runs when an import starts from the beginning, and never when it continues. The mark that it is done is
   saved with the first committed chunk. Each input file has its own mark.
6. The mark contains the sha256 of the input file. A restart is refused when the file has changed, because continuing
   in the middle of a different file would mix the two. Files of stores must also have the sha256 that the intake has
   approved, so a corrected file always needs a rerun.
7. The number of rejected records is saved with the checkpoint, and the limit applies to all attempts together. Spring
   Batch counts from zero again after a restart, so a schedule that continues a failed day every hour would let any broken
   file in, one portion after the other.
8. Jobs have no `JobParametersIncrementer`, and identifying parameters other than these two are refused.
9. `ops.file_registry` stores the sha256 of every accepted file. A sales file that arrives twice is recognised by its
   content and ignored. This works for sales only, whose transaction ids never repeat: a store that stays closed for two
   days rightly sends the same stock count and an empty tender file twice.

## Consequences

- The identity of a job instance includes the *type* of each parameter. The same date passed as text would be a second
  instance and process the day twice, so the validator accepts a `LocalDate` only.
- With an incrementer, `JobOperator.start` ignores the parameters it is given, including the business date. Callers
  therefore choose the `rerun` number themselves.
- Upserting staging rows would not be enough. If a corrected file has fewer lines than the original, the surplus old
  rows would stay and distort the totals. Deleting first avoids this.
- Between the delete and the end of the import, staging is incomplete for that store and date. Readers of staging run
  only after the imports have finished, and `central` is never in this state because its replacement happens in one
  transaction.
- Closing stock is the starting point of the next day. After an earlier day has been repeated, the days after it have to
  be repeated as well, in order.
- Every job needs tests for this: a restart after a forced failure, a restart after an interruption behind the last
  record, and a rerun that leaves no duplicates or leftovers.

## Alternatives considered

- **A run id on every launch.** Convenient, but each launch becomes a new instance: restart stops working and
  accidental double processing goes unnoticed.
- **A separate delete step before the import.** Easier to see in the job, but a store whose file arrives between a
  failure and the restart would never be cleaned, because the delete step is already complete.
- **Keeping every version of the staging rows.** Gives full history, but every later query would have to select the
  right version. The archived input files already provide that history.
