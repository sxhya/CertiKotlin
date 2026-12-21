# kt2ard

A Kotlin → Arend compiler built on the K2 compiler. It runs kotlinc's own frontend and fir2ir, then
an Arend backend that translates the IR into Arend code over [kotlin-shared](../kotlin-shared).

Status: the core of the subset, roughly what [SnaKt](https://github.com/JetBrains/SnaKt) supports,
translates. That covers `Int`, `Boolean` and `Char`; locals and assignment; `if` and `when`; `while`
and `for` over `Int` ranges; `break`, `continue` and early `return`; `?.`, `?:`, `!!` and smart casts;
final classes with properties; recursion; and primitive arrays. **7 of the 30 samples translate**
(004, 005, 009, 016, 017, 019, 030), and all 43 of their test cases are proved in Arend. The other 23
stop with a diagnostic naming the first missing type or model.

## Pipeline

kotlinc's phases are composable `PipelinePhase`s (`org.jetbrains.kotlin.cli.pipeline`).
`ArendCliPipeline` reuses the first three unchanged and replaces the JVM backend:

```
JvmConfigurationPipelinePhase   kotlinc arguments → CompilerConfiguration
JvmFrontendPipelinePhase        parse + resolve + check (FIR), with all of kotlinc's diagnostics
JvmFir2IrPipelinePhase          FIR → IR
ArendBackendPipelinePhase       IR → one Arend module per Kotlin file   (ours)
```

| File | Role |
|---|---|
| `Main.kt`, `Kt2Ard.kt` | CLI and programmatic entry points |
| `pipeline/` | the phase chain; files are written only if translation reported no errors |
| `backend/ArendBackend.kt` | per-file modules: top-level `\func`s, a `\module` per class with its constructor `new` |
| `backend/FunctionTranslator.kt` | the translation of function bodies (below) |
| `backend/Models.kt` | the model table: what each library call means in kotlin-shared |
| `backend/Contracts.kt` | specifications: reads `preconditions`/`postconditions`, writes the obligations |
| `backend/Types.kt` | Kotlin types → Arend types and heap codecs |
| `backend/arend/Ast.kt` | the Arend syntax that is generated, and its printer |
| `samples/` | the `checkSamples` harness |
| `spec/certikotlin/spec/Spec.kt` | the Kotlin specification API, bundled into kt2ard |

## Translation

```kotlin
fun maxArea(heights: IntArray): Int { ... while (lo < hi) { ...; if (heights[lo] < heights[hi]) ++lo else --hi } ... }
```
becomes (abridged)
```arend
\func maxArea (fuel : Nat) (this : Ref) (heights : Ref) : KM Int32 \elim fuel
  | 0 => noFuel
  | suc fuel => ...
      loop {\Sigma Int32 Int32 Int32} {Int32} fuel (maxArea, lo, hi) (\lam s again =>
        \let! maxArea'1 : Int32 => s.1 \in ...
        \case ilt lo'1 hi'1 \with {
          | true => arrGet cInt heights lo'1 >>= (\lam t => ... again (maxArea'2, lo'2, hi'2))
          | false => pure {Int32} maxArea'1
        })
```

- **Continuation-passing style.** Each construct receives the code that follows it. Effects become
  `m >>= (\lam t => ...)`, and `return` is the one construct that ignores what follows. When several
  branches continue, the continuation is bound once as a join point (`\let k (x : T) : KM R => ...`).
- **Mutable locals are Arend variables, not heap cells.** Each assignment binds a new version
  (`x`, `x'1`, ...). Join points take the variables a construct assigns, and loops carry them as
  explicit state, so proofs about loop counters are about plain values.
- **Objects live in the heap.** Instances, arrays and (later) collections are references. Every
  field or array access goes through a codec for the static type, and `T?` is `Maybe T`.
- **Fuel.** Every function eliminates `fuel` at the top, which is also what Arend's termination
  checker needs. Calls and loops receive the decremented value.
- **Nothing unmodelled.** A call to a library function without an entry in `Models.kt`, or a type
  outside `Types.kt`, is a compile error at its source position, and then nothing is written.

## Specifications

Functions can carry contracts in the style of SnaKt's `preconditions { }` / `postconditions { }`,
except that the conditions are Arend propositions in strings (API: [`spec/certikotlin/spec/Spec.kt`](spec/certikotlin/spec/Spec.kt),
added to every compilation automatically):

```kotlin
@file:ArendDefinitions("""
\func area (h : Heap) (heights : Ref) (i j : Nat) : Int =>
  minZ (toZ (intAt h heights i)) (toZ (intAt h heights j)) *Z pos (natSub i j Nat.+ natSub j i)
""")
package problems.p005_container_with_most_water

import certikotlin.spec.*

fun maxArea(heights: IntArray): Int {
    preconditions("""leN 2 (arrLength heap heights)""", ...)
    postconditions("""\Pi (i j : Nat) -> ... -> area heap heights i j <=Z toZ result""", ...)
    ...
```

- **Names in scope.** Preconditions can use the parameters, by their names in the generated
  code, and `heap`, the heap at entry. Postconditions can also use `result` and `heap'`, the heap
  at exit. A `Bool` expression stands for "is `true`".
- **Vocabulary.** It comes from kotlin-shared's `Kt.Spec`: `arrLength`/`intAt`, `intField`/`refField`,
  the unbounded integers (`toZ`, `+Z`, `*Z`, `<=Z`, `sumBelow`, ...), and trees (`TreeAt`, `Reach`,
  `Child`). Problem-specific definitions go in `@file:ArendDefinitions`, which is copied into the
  generated module. Each class gets its field indices as `C.<property>-field`.
- **Obligations.** For each function with postconditions, kt2ard emits `<fun>-contract` next to it.
  It quantifies over fuel, arguments and the entry heap; assumes Kotlin's typing of the arguments
  (`isArrayOf`, `isInstanceOf`, which a heap invariant will prove later) and the preconditions; and,
  if the run returns `ok result heap'`, states the postconditions. Its body is `{?}`: an open goal,
  to be replaced by a proof. This is partial correctness; a run that throws or runs out of fuel
  promises nothing.
- **Kotlin side.** The calls do nothing on the JVM. They must be the first statements of the body,
  and their arguments must be string constants (`.trimIndent()` is allowed).

The seven translatable samples carry contracts written from their `problem.md` alone, without
looking at the code. That surfaced a gap in 004's statement: the constraints bound prefix and suffix
products, which does not bound every answer, so its postcondition promises the exact product only
when it fits in 32 bits. `checkSamples` reports the obligations as open goals; none is proved yet.

## Usage

```sh
./gradlew :kt2ard:installDist
kt2ard/build/install/kt2ard/bin/kt2ard -d out/src path/to/Foo.kt          # kotlinc's options; -d = output dir

./gradlew :kt2ard:checkSamples                    # all of samples/problems; -Pproblems=005,016 for a subset
./gradlew :kt2ard:test
```

`checkSamples` does the following for each problem:
1. generates `Harness.kt`, which builds each `tests.json` input with plain Kotlin;
2. runs it on the JVM and compares the results with `tests.json`;
3. translates `Solution.kt` and `Harness.kt`;
4. writes `Tests.ard`, one theorem per case stating that the translation computes the JVM's result;
5. if the `arend` CLI is installed, typechecks the lot.

The JVM run covers all 30 problems, and every `tests.json` expectation holds.

## Arend pitfalls the backend works around

- **Parsing.** Arend's ANTLR parser takes exponential time on unparenthesised
  `m >>= \lam x => ...` chains: over 60 s at depth 20. The printer always parenthesises the lambda.
- **Failing tests.** When `run p = v` fails, the CLI's error printer normalises `run p` completely
  (`NormalizationMode.RNF`, under every lambda) and does not terminate. Tests are therefore stated
  as `sameResult eq (run p) v = true`, which fails in about a second and shows the computed value.
- **Evaluation speed.** See [kotlin-shared](../kotlin-shared/README.md#evaluation).

## Compiler version

The pipeline and IR APIs are compiler internals and change between releases. The Kotlin Gradle
plugin and `kotlin-compiler-embeddable` are pinned together in `gradle/libs.versions.toml`
(currently 2.4.10).
