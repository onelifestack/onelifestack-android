# Shared contract files

Byte-identical copies from onelifestack/onelifestack-app at commit
`b9715567` (develop after the recovery-code merge #769, 2026-12-02):

| Here | There | git blob |
|---|---|---|
| `v1.json` | `contract/vectors/v1.json` | `297632271c6fcdd81ddda3f70cc578cc5aa7eed0` |
| `README.md` | `contract/README.md` | `f676e141d17d3ce4d68c442cf01835f555609240` |
| `RECORDS.md` | `contract/RECORDS.md` | `2e8ae8207a1703e0403fd1949f3e526916ca86c9` |

Since 28e651b3 (the previous copy): `v1.json` gained `recoveryCode` (valid and invalid vectors for `rootToCode` /
`codeToRoot`) and the README describes the recovery code that replaces the 24 words. `RECORDS.md` is unchanged.
`ContractReviewTest` checks `Change.TYPES` against the README list. Never edit these by hand: copy a new version
from the web repo (`git show <sha>:contract/...`), update this table and check `git hash-object --no-filters` matches.

## Pocketful vectors

| Here | Repo | There | Commit | git blob |
|---|---|---|---|---|
| `pocketful-v1.json` | onelifestack/onelifestack-app (private) | `contract/vectors/pocketful-v1.json` | `315dd078` | `64f5c122457bb77ca4488d27cdb068415b873fdd` |

`315dd078` is an unmerged feature-branch commit at the time of the copy; re-sync to the merged sha once it lands. Same rule
as above: never edit by hand, check `git hash-object --no-filters` matches.
