# Shared contract files

Byte-identical copies from onelifestack/onelifestack-app at commit
`3f55c1d30fb9ec95ae1a0483237cb5ee3ee36ec9` (head of `feature/screen-time-web` on 2026-12-01):

| Here | There | git blob |
|---|---|---|
| `v1.json` | `contract/vectors/v1.json` | `38d9a7f1a57619bc9c283c62e563038c72d3fa3e` |
| `README.md` | `contract/README.md` | `bfcaf877e6d9cd19ddaa0bda3ed9b61322122b91` |
| `RECORDS.md` | `contract/RECORDS.md` | `2e8ae8207a1703e0403fd1949f3e526916ca86c9` |

`v1.json` is unchanged since 8e48716f (the previous copy); the README now lists seven change types (`settings` added).
`ContractReviewTest` checks `Change.TYPES` against the README list. Never edit these by hand: copy a new version
from the web repo (`git show <sha>:contract/...`), update this table and check `git hash-object` matches.
