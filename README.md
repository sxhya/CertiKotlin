# CertiKotlin

Machine-checked correctness proofs for Kotlin programs. kt2ard translates a subset of Kotlin into
[Arend](https://arend-lang.github.io/), where the translated code runs (tests are proved by
evaluation) and where its specifications are proved.

| Directory | What it is |
|---|---|
| [`kt2ard/`](kt2ard/README.md) | the Kotlin → Arend compiler, built on the K2 compiler: translation, specifications, proof goals |
| [`kotlin-shared/`](kotlin-shared/README.md) | the Arend library generated code runs on: Kotlin's semantics for the subset |
| [`samples/`](samples/README.md) | 30 algorithmic problems with Kotlin solutions and tests; 23 of them translate, and 21 have specifications |
| `samples/kt2ard-samples/` | kt2ard's output for the samples (generated, kept in the repository so proofs can be written against it) |
| `samples/proofs/` | hand-written Arend proofs: all 21 specifications are proved |

Plans and design notes: [`samples/SUBSET.md`](samples/SUBSET.md) (the Kotlin subset),
[`samples/AREND_PLAN.md`](samples/AREND_PLAN.md) (its semantics),
[`kt2ard/BACKEND_PLAN.md`](kt2ard/BACKEND_PLAN.md) (the compiler backend).

## Building and checking

Requirements: JDK 21, and the `arend` CLI on the `PATH` (or `-Parend=<path>`). kt2ard needs Arend
1.13, which has no release yet: build it from [arend-lang/Arend](https://github.com/arend-lang/Arend)
with `./gradlew :cli:jarDep` (CI pins the commit in [`.github/workflows/ci.yml`](.github/workflows/ci.yml)).

```sh
./gradlew check                       # all of the following
./gradlew :kt2ard:test                # unit tests of the compiler
./gradlew :kt2ard:testKotlinShared    # kotlin-shared's Arend tests
./gradlew :kt2ard:checkSamples        # samples: JVM, translation, generated library up to date, Arend, proofs
./gradlew :kt2ard:updateSamples       # rewrite samples/kt2ard-samples after a change in kt2ard's output
```

Without `arend` these tasks fail: generated code and proofs mean nothing until Arend has checked
them. `-PskipArend` runs without it and says so.
