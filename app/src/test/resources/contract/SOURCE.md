# Shared contract files

Byte-identical copies from onelifestack/onelifestack-app at commit
`28e651b3707416523a06ace39288d35463d95c49` (head of `develop` on 2026-12-01):

| Here | There | git blob |
|---|---|---|
| `v1.json` | `contract/vectors/v1.json` | `38d9a7f1a57619bc9c283c62e563038c72d3fa3e` |
| `README.md` | `contract/README.md` | `a9d37177470d63f048c9d591e235272d4fedfb42` |
| `RECORDS.md` | `contract/RECORDS.md` | `2e8ae8207a1703e0403fd1949f3e526916ca86c9` |

`v1.json` and `RECORDS.md` are unchanged since 3f55c1d3 (the previous copy); the README's account-check paragraph
now says typed words are refused (`no_account_check`) when the account has devices but no check (ruling R-P3-6, which
this app already follows, more strictly: `WordsRule`). It lists seven change types (`settings` included).
`ContractReviewTest` checks `Change.TYPES` against the README list. Never edit these by hand: copy a new version
from the web repo (`git show <sha>:contract/...`), update this table and check `git hash-object` matches.
