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
| `backend/Contracts.kt` | specifications: reads `preconditions`/`postconditions`, writes `-pre`, `-post` and `-contract` |
| `backend/Goals.kt` | proof goals for contracts, and the generated proofs of the contracts from them |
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
- **Contracts.** For each function `f` with postconditions, kt2ard emits `f-pre` (the
  preconditions, over the parameters and `heap`), `f-post` (the postconditions, also over `result`
  and `heap'`), and the statement `f-contract : \Type`: for all fuel, arguments and entry heaps
  satisfying `f-pre`, if the run returns `ok result heap'`, then `f-post` holds. This is partial
  correctness: a run that throws, leaves the subset or runs out of fuel promises nothing. The
  contract does not assume Kotlin's typing of the arguments (which object a reference points to).
  A caller could not discharge it without a heap invariant, and partial correctness does not need
  it, because code and specifications read the heap through the same functions.
- **Goals.** For each such function whose code goal generation supports, kt2ard also emits the
  record `f-goals` and the function `f-sound : f-goals -> (contracts of the callees) -> f-contract`.
  This is Rattle's approach, verification conditions: the walk through the generated code is
  generated and checked by Arend, and the user proves only plain propositions. There is one goal per
  path to a return, `retL` (L = the Kotlin line of the return), and one per call to a function with
  preconditions, `preL`. A goal quantifies over what is known on its path:
  - the arguments and `heap` (implicit), and the preconditions, `pre`;
  - the outcome of each condition, `cL : <condition> = true` (or `false`);
  - the value of each smart cast or `!!` of `x`, `x!`, with `x!-is : x = just x!`;
  - the result `rL` of each call, with `rL-post`, the callee's postconditions about it.

  Fields read on the way appear as `intField heap p i` and `refField heap p i`. A return goal
  states `f-post` of the returned value. `f-sound` goes by induction on fuel with the lemmas of
  `Kt.Lemmas`. It uses `f`'s own contract for recursive calls, and parameters `g-c : g-contract` for
  other callees, so callees need contracts too (helpers included). Functions that only read the heap
  also get `f-frame : f ... heap = ok r h' -> h' = heap`. Goals after calling them still talk about
  the same `heap`, and the user never proves frame conditions. Supported so far: conditions, locals,
  join points, reads of `Int` and nullable reference fields, smart casts, `!!`, and calls to
  functions with contracts, mutual recursion excepted. A function with loops, writes or other
  library calls gets a warning and keeps only its contract.
- **Proofs.** They live outside the generated code, in the Arend library
  [`samples/proofs`](../samples/proofs), one module `<package>.Proof` per problem. It depends on
  kotlin-shared and on [`samples/kt2ard-samples`](../samples/kt2ard-samples), the generated code,
  which is kept in the repository so that the goals can be read and proofs written against them.
  A proof implements the goal records and applies the generated `-sound` functions:
  ```arend
  \func helper-goals : Solution.isValidBST'2-goals \cowith
    | ret58 c => ...                                  -- node == null
    | ret59 _ _ q lq c => ...                         -- the left bound check fails
    ...
  \func isValidBST'2-proof : Solution.isValidBST'2-contract => Solution.isValidBST'2-sound helper-goals
  \func isValidBST-proof : Solution.isValidBST-contract => Solution.isValidBST-sound main-goals isValidBST'2-proof
  ```
  `checkSamples` writes every contract that no proof module gives a term of into `Obligations.ard`
  as an open goal, `<fun>-open : … => {?}`, and fails if a proof module has an error or a goal.
- **Kotlin side.** The calls do nothing on the JVM. They must be the first statements of the body,
  and their arguments must be string constants (`.trimIndent()` is allowed).

The seven translatable samples carry contracts written from their `problem.md` alone, without
looking at the code. That surfaced a gap in 004's statement: the constraints bound prefix and suffix
products, which does not bound every answer, so its postcondition promises the exact product only
when it fits in 32 bits.

**016's contracts are proved** (`samples/proofs/src/problems/p016_validate_binary_search_tree/Proof.ard`).
`isValidBST` returns `validBST t`, the problem's definition of a BST, for every tree in the heap.
Its helper has its own contract: it returns `bstIn left' right' t`, the tree is a BST within the
bounds. The helper's 12 goals are each one case of `bstIn` (a bound check fails, or the result is
that of the subtrees), and the main function's single goal is the pure lemma that `bstIn` without
bounds is `validBST`, which uses transitivity of `<`. 017's goals are generated, and its proof
from them checks; the goals themselves are open. The others lack goals: 009 and 019 call helpers
without contracts, and 004, 005 and 030 use arrays and loops.

## Usage

```sh
./gradlew :kt2ard:installDist
kt2ard/build/install/kt2ard/bin/kt2ard -d out/src path/to/Foo.kt          # kotlinc's options; -d = output dir

./gradlew :kt2ard:checkSamples                    # all of samples/problems; -Pproblems=005,016 for a subset
./gradlew :kt2ard:test

# after checkSamples, by hand (-L: where kotlin-shared and kt2ard-samples are)
arend -L . samples/kt2ard-samples                 # tests, goals, generated proofs, open obligations
arend -L . -L samples samples/proofs              # the proofs
```

`checkSamples` does the following for each problem:
1. generates `Harness.kt`, which builds each `tests.json` input with plain Kotlin;
2. runs it on the JVM and compares the results with `tests.json`;
3. translates `Solution.kt` and `Harness.kt`;
4. writes `Tests.ard`, one theorem per case stating that the translation computes the JVM's result,
   and `Obligations.ard`, the contracts without a proof in `samples/proofs`;
5. if the `arend` CLI is installed, typechecks the generated library `samples/kt2ard-samples`, and
   then the proof modules of the translated problems.

The generated library is written into the repository and the run lists the modules that changed,
so a change in kt2ard's output, and in the goals proofs depend on, shows up in `git diff`. The
Kotlin harnesses and JVM classes go to `kt2ard/build/samples`.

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
