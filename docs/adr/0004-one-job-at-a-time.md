# ADR-0004: One job at a time, guarded by the database

- Status: accepted
- Date: 2026-12-24

## Context

Jobs can be started through the API, by the schedule and from the command line, possibly in different processes. They
share staging tables and files: an import started while the end-of-day job is reconciling would change the data under its
feet. Spring Batch only prevents the same job from running twice for the same date.

A process can also die while a job is running. Spring Batch then still records the job as running and refuses to
continue it.

## Decision

1. Only one job started from outside runs at a time. The end-of-day job starts others side by side, but knows which ones
   get along.
2. The guard is an **advisory lock of PostgreSQL**, held by a connection that stays open while the job runs. When the
   process dies, the connection closes and the lock is free.
3. Whoever holds the lock knows that nothing else is running. Executions that are still recorded as running have
   therefore been interrupted. They are marked as failed before the next job starts, and can be continued. The same
   happens to runs in the status `UNKNOWN`. Spring Batch gives it to a run that loses its database, and then refuses to
   continue it because data and checkpoint might not match. Here they are committed together (ADR-0002), so they do.
4. Stopping a job marks all running executions as `STOPPING` in one statement. They end at their next checkpoint.
   `JobOperator.stop` is not used: it writes back a copy it has read earlier, which turns a job that completes at the same
   moment into a stopped one, and it records jobs as stopped while they are still running.
5. The API has no login. It listens on `127.0.0.1` unless configured otherwise, and refuses changes requested by other
   websites. Browsers name the origin of a request in `Sec-Fetch-Site`, or in `Origin` where the connection is not secure.
6. The outcome of a job is saved together with its end. Spring Batch saves the end first and calls the listeners afterwards.
   Whoever waits for the end through the API would sometimes read `COMPLETED` for a day with discrepancies.

## Consequences

- No cleanup is needed after a crash. This was tried by killing the process three times during the imports: the day was
  closed with every sales line exactly once.
- A second request is refused immediately and has to be repeated later. The schedule does that by itself when it fires
  several times a night.
- The lock needs one connection of the pool for as long as a job runs.
- Jobs started without `JobRunner`, for example directly with a `JobOperator`, are not covered.
- A restart of the database frees the lock while a job may still be running. The process that runs the job does not start
  another one until it has ended. A second process could.
- An outage of the database during the imports was tried as well, for 3 and for 40 seconds. The next start completed the
  day, with every sales line exactly once.

## Alternatives considered

- **A row in a table as lock.** Stays behind after a crash and needs a timeout or somebody to remove it.
- **A queue for waiting jobs.** Convenient, but a job that starts hours after it was requested is a surprise. The end-of-day
  job already takes care of the usual order.
