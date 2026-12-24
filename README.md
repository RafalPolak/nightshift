# Nightshift

A retail end-of-day batch platform built with Spring Batch. Stores send their sales, inventory and tender files after
closing. Nightshift validates them, reconciles them, loads them into one central database and closes the business day.

> **Status:** phase 0 of 8 is done. The build and its quality gates are in place; there are no batch jobs yet.
> The [implementation plan](docs/PLAN.md) describes the ten jobs and the order in which they arrive.

## Requirements

- JDK 25 or newer, with `JAVA_HOME` pointing to it
- Docker, from phase 2 on (integration tests start PostgreSQL in a container)

Maven does not have to be installed. The included wrapper downloads a pinned version and verifies its checksum.

## Build

The commands are for PowerShell. On Linux and macOS use `./mvnw` instead of `.\mvnw.cmd`.

| Task | Command |
|---|---|
| Full build with all checks | `.\mvnw.cmd clean verify` |
| Unit tests only | `.\mvnw.cmd test` |
| Format the code | `.\mvnw.cmd spotless:apply` |

The coverage report of each module is written to `<module>/target/site/jacoco/index.html`.

## Quality gates

`verify` fails when one of these is violated:

- **Coverage:** at least 95% of lines and 90% of branches, for each module on its own. A module that has code but no
  tests counts as 0%.
- **Format:** palantir-java-format, checked by Spotless.
- **Build rules:** JDK 25 or newer, Maven 3.9 or newer, no downgraded transitive dependencies, no JUnit 4.

Unit tests are named `*Test`, integration tests `*IT`. Both count towards coverage.

## Modules

| Module | Purpose |
|---|---|
| [`nightshift-framework`](nightshift-framework) | Generic building blocks for batch jobs, free of retail concepts |
| [`nightshift-app`](nightshift-app) | The retail domain, the ten jobs and their operations surface |

## Documentation

- [Implementation plan](docs/PLAN.md)
- [ADR-0001: Declare jobs through generic step blueprints](docs/adr/0001-generic-step-blueprints.md)
- [ADR-0002: One database and one transaction manager](docs/adr/0002-single-database-and-transaction-manager.md)
- [ADR-0003: Idempotency, restart and rerun](docs/adr/0003-idempotency-and-restart.md)

## Troubleshooting

**`PKIX path building failed` while Maven downloads dependencies.** Antivirus software or a company proxy re-signs
HTTPS traffic with a root certificate that Windows trusts but the JDK does not know. Let Java use the Windows
certificate store in the current session:

```powershell
$env:MAVEN_OPTS = '-Djavax.net.ssl.trustStoreType=Windows-ROOT'
```

## License

[Apache License 2.0](LICENSE)
