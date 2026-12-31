# Changes

What is different for people who operate Nightshift or work with its results. The newest changes come first; the history in
Git has the details.

Version numbers follow [Semantic Versioning](https://semver.org). From 1.0.0 on, a change that is not compatible needs a new
first number. This applies to the formats of all files, the paths and answers of the API, the settings, the parameters of the
jobs and the exit codes of the command line. The classes of `nightshift-framework` are not included, because nothing but
`nightshift-app` uses them.

## 1.1.0 (2026-12-31)

Security updates of libraries and images. Nightshift itself works as before.

### Fixed

- **JSON files** made for this purpose could keep the processor busy for a long time (CVE-2026-142547 in Jackson).
- **Adminer**, which the profile `tools` starts, let anyone who could open its login page run code in its container. Docker
  Compose now uses version 6 instead of 5.
- **The image of the application** is based on a variant of Ubuntu with fewer known vulnerabilities.
- **The commands for an update** in the [runbook](docs/runbook.md#back-up-and-restore) also get newer images. So far, security
  fixes in them did not arrive.

## 1.0.0 (2026-12-30)

The first version that is meant for regular use. The entries below compare it with the state before the final review.

### What to do when updating

1. **Make a [backup](docs/runbook.md#back-up-and-restore)** of the database and the files.
2. **Create the file `.env`** with `scripts/create-env`. Docker Compose no longer starts without passwords.
3. **Keep the old database password for now:** an existing database still has the password `nightshift`. The runbook says
   how to [change it](docs/runbook.md#change-a-password).

The database schema and the formats of all files are the same as before.

### Different behaviour

- **Rejected records:** the limit of 100 per file applies to all attempts to import the file together. So far, each restart
  started the count again. A file with too many bad records now stays refused until it is replaced or the limit is
  [raised for one run](docs/runbook.md#allow-more-than-usual-once).
- **Amounts:** takings and product prices with more than two decimals are rejected. So far, the database rounded them.
- **Whole numbers** such as quantities are rejected when they have a plus sign or digits of other scripts.
- **Manifests:** a file that is announced with the wrong type goes to the quarantine. So far, it counted as delivered but
  was never imported.
- **Archives:** a rerun fails when an archive is damaged, and names the file that cannot be read.
- **API:** changes requested by other websites are refused over plain HTTP as well. Refusals of this kind and unexpected
  errors are now problem details like all other errors.
- **`run-eod.sh`** refuses unknown options and wrong dates, and ends with exit code 2 when the application cannot be
  reached.

### Fixed

- The API and `run-eod` could show the result `COMPLETED` for a day with discrepancies, if they asked at the moment the job
  ended.
- A restore that was interrupted could leave half a file in the inbox, which then counted as newer than the archive.
- Archives that were packed with other tools can be restored, even if they contain entries for directories.

### New

- The log shows the start of each job and step and who has asked for it, each status of the day, repetitions after temporary
  errors, and what happened to files. The runbook [explains the lines](docs/runbook.md#follow-a-run-in-the-log).
- The architecture has a section about [security](docs/architecture.md#security).
