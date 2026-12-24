# ADR-0002: One database and one transaction manager

- Status: accepted
- Date: 2026-12-24

## Context

Spring Batch records progress in its own metadata tables. Business data goes to staging and central tables. If the two
are committed separately, a crash between the commits leaves them disagreeing: a restart then either repeats a chunk
that was already written or skips one that was not.

## Decision

1. Use one PostgreSQL database with four schemas: `batch` (Spring Batch metadata), `ops` (operational state),
   `staging` (landing area) and `central` (system of record).
2. Use one `DataSource` and one transaction manager for both business data and batch metadata. A chunk's rows and its
   checkpoint are committed in the same transaction.
3. Flyway creates every table, including the Spring Batch ones. Spring Boot's automatic schema initialisation is
   switched off.
4. Access data with JDBC, not JPA.

## Consequences

- A restart continues exactly after the last committed chunk, without two-phase commit.
- Files are not transactional, so this guarantee covers the database only. Output files are written under a temporary
  name and renamed when the step succeeds.
- A Spring Batch upgrade that changes the metadata tables needs a Flyway migration.
- Partitions share one connection pool with the metadata writes. The number of worker threads is checked against the
  pool size at startup.
- Splitting batch metadata into its own database later would mean giving up the first guarantee.

## Alternatives considered

- **Separate databases with two-phase commit.** Same guarantee, with much more operational complexity.
- **Separate databases without it.** Every writer would have to tolerate repeated chunks.
- **JPA.** The persistence context adds overhead for large sequential writes, and the jobs work on sets of rows rather
  than on object graphs.
