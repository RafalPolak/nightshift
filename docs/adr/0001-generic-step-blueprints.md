# ADR-0001: Declare jobs through generic step blueprints

- Status: accepted
- Date: 2026-12-24

## Context

The platform has ten batch jobs. Most of them repeat one of three shapes:

- read files, validate, map, write to a table
- compare two sources by key and record the differences
- query the database and write a file

Written by hand, each job would need its own reader, processor, writer, listener and step configuration. The
copies would drift apart, most likely in the parts that matter during an incident: skip limits, reject handling,
logging context and restart behaviour.

A few jobs do not fit any of these shapes: file intake, central consolidation and the end-of-day pipeline.

## Decision

1. The framework offers typed **step blueprints**: `FileImportStep<I, O>`, `ReconciliationStep<K, L, R, D>`,
   `ExportStep<T>` and `TaskStep`. A blueprint is an immutable description of a step and contains no Spring Batch
   wiring.
2. One `BlueprintJobFactory` turns blueprints into Spring Batch steps and jobs. It is the only place that applies the
   shared conventions: parameter validation, logging context, metrics, skip and retry rules, reject handling.
3. The generics sit on the **step**, not on the job. A job can then combine steps with different type arguments, as
   `masterDataSyncJob` does for stores, products and opening stock.
4. Jobs of the same shape are declared together in one configuration class, one bean method per job.
5. A job that does not fit a blueprint gets its own `*JobConfig` class and uses Spring Batch directly. Blueprints are
   not stretched with flags to cover a special case. Such jobs start from `JobConventions`, which gives them the same
   parameter checks, logging and summary as all others.
6. A step is **put together when it runs**, not when the application starts. By then the business date and the input
   file are known, so reader and writer are created with their final values, and partitions share no state.

## Consequences

- Seven of the ten jobs live in a handful of configuration classes. A new import, reconciliation or export is one
  bean method.
- A change to a shared convention is made and tested once.
- Developers have to learn the blueprint API as well as Spring Batch. `docs/jobs.md` will carry a walkthrough.
- A defect in the factory affects every job. The factory therefore gets the most thorough tests in the project.

## Alternatives considered

- **One hand-written configuration class per job.** Simple to read in isolation, but repeats the same wiring seven
  times.
- **An abstract base class per job shape.** Allows one superclass per job, so a job cannot mix shapes, and shared
  behaviour ends up spread over overridable methods.
- **Step-scoped beans.** The usual way to pass run values to a reader. They need a bean per reader and writer, look
  values up by expression, and lose the type arguments, which is what this design relies on.
- **Jobs described in YAML.** Loses type checking between reader, processor and writer, which is the main benefit of
  the generics.
