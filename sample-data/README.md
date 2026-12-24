# Example data

An inbox with the files of six stores for two business days: about 4,200 sales lines per day and 120 products. All names
are invented, amounts are in EUR.

- **2026-12-16** is clean. It also contains the opening stock.
- **2026-12-17** contains the planted defects below. One product is no longer in the catalogue and another costs more.

| Store | Planted defect on the second day |
|---|---|
| 0001 | 8 sales lines that cannot be accepted, for example without a price or with an unknown product |
| 0002 | 4 more such lines, one of them a duplicate; the sales file of the day before is sent again; 37.40 EUR are missing in the cash of register R02 |
| 0003 | 10 pieces each of three products are missing in the stock count |
| 0004 | The tender file is announced in the manifest but missing |
| 0006 | The inventory file was changed after its checksum was taken |

The bad sales lines are additional ones. They are not included in takings and stock, so they do not cause differences of
their own. Apart from the defects, the books balance: stock matches to the piece, card payments to the cent, and cash
within 0.30 EUR per register.

Store 0005 sends sales as fixed-width lines and store 0003 its stock count as XML.

## Creating the files

The files are the unchanged output of the generator, and a test makes sure that it stays that way:

```powershell
.\mvnw.cmd -DskipTests package
java -jar nightshift-app/target/nightshift-app-0.1.0-SNAPSHOT.jar generate --out=sample-data/inbox
```

The same options always produce the same files. For larger data, use for example
`generate --out=runtime/data/inbox --stores=200 --days=7 --lines-per-store=5000 --defects=false`.

| Option | Default |
|---|---|
| `--out` | `sample-data/inbox` |
| `--first-day` | `2026-12-16` |
| `--days` | `2` |
| `--stores` | `6` |
| `--lines-per-store` | `700` |
| `--defects` | `true` |
| `--seed` | `20261216` |
