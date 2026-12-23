# kt2ard

A Kotlin → Arend compiler built on the K2 compiler. It runs kotlinc's own frontend and fir2ir, then
an Arend backend that translates the IR into Arend code over [kotlin-shared](../kotlin-shared).

Status: the core of the subset, roughly what [SnaKt](https://github.com/JetBrains/SnaKt) supports,
translates. That covers `Int`, `Boolean` and `Char`; locals and assignment; `if` and `when`; `while`
and `for` over `Int` ranges and over primitive arrays; `break`, `continue` and early `return`; `?.`,
`?:`, `!!` and smart casts; final classes with properties, and value classes as Arend data types;
recursion; primitive arrays, including `IntArray(n) { v }` with an initializer that does not use
the index and cannot throw, and `max()`; arrays of primitive arrays, in code that needs no heap; and
`String` and `StringBuilder`; and lists, sets and maps ([below](#collections)), with the lambdas of
`map`, `forEach`, `let` and the like, and local functions. Each function is translated by its
[effect tier](#effect-tiers). **23 of the 30 samples translate** (all but 013, 014, 024, 025, 026, 027
and 029), and 143 of their 145 test cases are proved in Arend; the other two, 007's
`large-coin-values` and 023's `n8-solution-count`, are checked on the JVM only (see [Usage](#usage)). All 23 have
specifications, and all of these are proved. The other 7 samples stop
with a diagnostic naming the first thing that is missing:

| Sample | Missing |
|---|---|
| 013 | objects with identity and mutable fields (`Node`) in collections |
| 014, 029 | `PriorityQueue`, which SUBSET.md 13.3 leaves out |
| 024, 025 | mutable fields of `Solution`, next to an `Array<CharArray>` that changes |
| 026 | a list that shares its rows with the argument, and `sortBy` |
| 027 | `Double` |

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
| `backend/ArendBackend.kt` | per-file modules: top-level `\func`s, a data type per value class, a `\module` per other class with its constructor `new` |
| `backend/Effects.kt` | value classes, and the effect tier of each function |
| `backend/Lowering.kt` | runs first: inlines the lambdas of stdlib functions into loops and blocks, and turns local functions into private ones |
| `backend/Collections.kt` | what each operation on strings, lists, sets and maps means in kotlin-shared |
| `backend/Sharing.kt` | checks that a collection that changes has one owner ([Collections](#collections)) |
| `backend/Ownership.kt` | which functions change only arrays that nothing else refers to, and so are translated by [state passing](#state-passing) |
| `backend/FunctionTranslator.kt` | the translation of function bodies (below), in heap or pure mode |
| `backend/Models.kt` | the model table: what each library call means in kotlin-shared |
| `backend/Contracts.kt` | specification files: which contracts they define; the views `-returns` and the statements `-contract` |
| `backend/Goals.kt` | proof goals for contracts, inlining callees without contracts, and the generated proofs of the contracts from the goals |
| `backend/Types.kt` | Kotlin types → Arend types and heap codecs, per mode |
| `backend/arend/Ast.kt` | the Arend syntax that is generated, and its printer; calls, jumps to join points and the combinators goal generation steps through are nodes of their own (`Call`, `Jump`, `Prim`), so `Goals.kt` reads the structure of the code, not its text |
| `backend/ArendSource.kt` | a lexer for Arend sources: the imports, definitions and global names of specifications, proofs and kotlin-shared |
| `samples/` | the `checkSamples` harness |

## Translation

```kotlin
fun maxArea(heights: IntArray): Int { ... while (lo < hi) { ...; if (heights[lo] < heights[hi]) ++lo else --hi } ... }
```
becomes (abridged)
```arend
-- Solution.maxArea: tier 0 (changes nothing)
\func maxArea (fuel : Nat) (this : Solution) (heights : Arr Int32) : Result Int32 \elim fuel
  | 0 => noFuelR
  | suc fuel => ...
      loopR {\Sigma Int32 Int32 Int32} {Int32} fuel (maxArea, lo, hi) (\lam s again =>
        \let! maxArea'1 : Int32 => s.1 \in ...
        if (ilt lo'1 hi'1) (
          aGet heights lo'1 >>=R (\lam t => ... again (maxArea'2, lo'2, hi'2))
        ) (pureR {Int32} maxArea'1))
```

- **Continuation-passing style.** Each construct receives the code that follows it. Effects become
  `m >>= (\lam t => ...)` (`>>=R` in code without a heap), and `return` is the one construct that
  ignores what follows. When several branches continue, the continuation is bound once as a join
  point (`\let k (x : T) : M R => ...`).
- **Mutable locals are Arend variables, not heap cells.** Each assignment binds a new version
  (`x`, `x'1`, ...). Join points take the variables a construct assigns, and loops carry them as
  explicit state, so proofs about loop counters are about plain values.
- **Values and heap objects.** `T?` is `Maybe T`. An instance of a value class is a value of its
  data type, built with its constructor (`mkTreeNode v l r`) and read with its accessors
  (`TreeNode.left t`). Arrays are values (`Arr Int32`) in code of tiers 0 and 1, and heap references
  in heap code, as are instances of other classes. Every heap access goes through a codec for the
  static type.
- **Fuel.** Every function eliminates `fuel` at the top, which is also what Arend's termination
  checker needs. Calls and loops receive the decremented value. The `Int`, `Char` and `Boolean`
  parameters of a recursive function are `\strict`: evaluating a test would otherwise compute the
  argument of `f(i + 1)` again at every use, over all the calls before it.
- **Nothing unmodelled.** A call to a library function without an entry in `Models.kt`, or a type
  outside `Types.kt`, is a compile error at its source position, and then nothing is written.
- **Arrays.** `IntArray(n)` is `newArray kInt n` in heap code and `aNew {Int32} 0 n` in code without
  a heap; `intArrayOf(...)` is `arrayOf`/`aOf`. `IntArray(n) { v }` (and `CharArray`, `BooleanArray`)
  is translated only when `v` does not use the index and is total and pure (SUBSET.md 13.9): built
  from constants, variables, comparisons and the operations of the model table that cannot throw
  (`Models.isTotalAndPure`). Then `v` is evaluated once, after `n`, and the array filled with it:
  `newArrayOf kInt n (vInt v)`, or `aNewOf {Int32} v n`. Any other initializer is a diagnostic
  saying why. `for (x in arr)` over a primitive array goes over the indices `0 until arr.size` with
  `forProgression` and reads `arr[i]` at the start of each iteration (the array is evaluated once),
  and `arr.max()` is `arrMax`, or `aMax` (kotlin-shared's `Kt.Stdlib`).
- **No shadowing.** Locals get a `'` suffix when they would shadow a name of the Prelude, of
  kotlin-shared (read from its sources, which the build bundles) or of the program's own top-level
  functions and data types.

## Effect tiers

What a function does to data its caller can see decides how it is translated (`Effects.kt`,
SUBSET.md 13.7):

| Tier | What the function may change | Translation |
|---|---|---|
| 0 | nothing, or only arrays that nothing else refers to ([state passing](#state-passing)) | `f : ... -> Result R`, a function of values: arrays are `Arr` values, and the code is in the `Result` monad of kotlin-shared's `Kt.Pure` |
| 1 | only arrays and objects it allocates | the same signature, with a body that runs on a private heap: `runLocal (thaw ... >>= ... freeze ...)` |
| 2 | its caller's arrays or objects | `f : ... -> KM R`, a function of the heap, as before |

- **Value classes.** A final class whose fields are all `val`s set from primary constructor
  parameters, with no `init` blocks and with fields of value types (`Int`, `Char`, `Boolean`, value
  classes, and nullable versions), becomes `\data C | mkC (f1 : T1) ...` with accessors `C.f1` and
  its member functions in its `\where` block. `==` and `===` on value classes are rejected, since
  Kotlin compares them by reference and a value has none. The samples' `TreeNode` is one, and so is
  any `class Solution` without fields.
- **Inference.** The tiers come from a flow-insensitive analysis of each body, iterated over the
  whole program: which arrays and heap objects each local may hold (a parameter, a fresh allocation,
  or unknown), which of them the function changes (writes, stores, or passing them to a parameter
  that a callee changes), and whether it needs a heap at all. A function is of tier 2 if it may
  change a parameter's data, may return one of its arguments, or takes or returns an instance of a
  class that is not a value class. Otherwise it is of tier 1 if it changes what it allocates, works
  on heap objects or calls a tier 2 function, and of tier 0 if not. An allocated array that nothing
  changes is a value. Then the functions that can go by state passing (below) are made tier 0. The tier
  is in each function's comment, e.g. `-- Solution.maxGain: tier 0, by state passing (may change best,
  and returns the new value)`.
- **Calls between tiers.** Heap code (tiers 1 and 2) calls a function of tier 0 or 1 through
  `liftR`, freezing each array argument into a value first and thawing an array result into a new
  heap array. This is exact: such a callee neither changes its arguments nor keeps them, and its array
  result is fresh. Code without a heap never calls tier 2, since then it would be of tier 1.
- **In the samples.** 005, 009, 016, 017 and 030 change nothing, and 008, 012, 019 and the twelve that use
  collections go by state passing: all are of tier 0. 004, 006 and 007 (they fill a new array) are of tier 1. None is of tier 2.

### State passing

As Aeneas does for Rust's `&mut`, a function that changes an array which nothing else can refer to is
translated without a heap: it takes the array's value and returns the new one with its result.
019's `maxGain(node, best): Int` becomes
```arend
\func maxGain (fuel : Nat) (this : Solution) (node : Maybe TreeNode) (best : Arr Int32) : Result (\Sigma Int32 (Arr Int32))
```
A write `a[i] = v` is `aSet a i v >>=R (\lam a' => ...)`, and the variable `a` is `a'` in the code that
follows; join points and loops carry a changed array like any assigned variable. A `Unit` function
returns only the arrays (`fill(xs, v)` gives `Result (Arr Int32)`).

This is exact only if a changed array has one name. Rust's borrow checker guarantees that; for Kotlin
`Ownership.kt` checks it, over the whole program:

- each array a function changes is held by a parameter or by a `val` initialized with a new array. A `val`
  that only renames such a variable (`val b = a`, or the compiler's own temporaries for `a[i] += 1`)
  stands for the same variable;
- such a variable is only read, written, asked about, passed on or returned (if local), never assigned to
  a `var`, chosen by an `if` or compared;
- a call that changes an array does not also pass it for another parameter;
- a function that changes an array and has several array parameters is `private`, so that all its calls
  are checked; anyone could call a public one with the same array twice;
- the function needs no heap for anything else, is not called by a constructor, and has no nullable arrays;
- its callers satisfy the same rules.

An array of primitive arrays (`Array<IntArray>`, `Array<CharArray>`, `Array<BooleanArray>`) is a value of
values, `Arr (Arr Int32)`, and only in code without a heap; where the rules fail, it is an error.
`g[i][j] = v` reads the row, writes it, and puts it back into `g` (`aPut`). Rows are arrays too, so they
must have one name as well:

- `Array(n) { IntArray(m) { v } }` (`gNewOf`) and `arrayOf(intArrayOf(...), ...)` make a new array for
  each row; `arrayOf(r, r)` and `g[i] = r` are rejected in code that changes the rows;
- a row of an array that changes is only read, written or asked about in place: `val row = g[i]` is
  rejected, and so is `g[i][j] += v`, whose temporary names the row (write `g[i][j] = g[i][j] + v`);
- in `g[i][j] = v`, evaluating `j` and `v` does not change `g`.

**An assumption.** When `g` comes from outside the program, as 012's `grid` does, nothing checks that its
rows are different arrays. The translation assumes it: a caller that passes `arrayOf(r, r)` to
`numIslands` runs code that the translation, and so a proof about it, does not describe.

Where one fails, the function stays on the heap (tier 2, or 1), and so do the functions it calls that change
arrays. A function of tier 1 that calls no such function also stays as it is. This check is part of
the translator, so it is trusted, like the rest of it. A function that throws loses the state it had
reached; nothing can see that, since `try` is not translated, and translating it will need `rThrown` to
carry the state. Objects with `var`s are not passed as state yet.

### Collections

Lists, sets, maps and `StringBuilder`s are values too (kotlin-shared's `Kt.Collections`), and there is no
heap version of them. A function that uses one is always of tier 0, by state passing: `list.add(x)` binds
`list` to the longer list in the code that follows, and a function that changes a collection parameter
returns the new collection with its result. Where `Ownership.kt` falls back to the heap, `Sharing.kt`
reports an error, since nothing else would be exact.

**What is translated.** `List`/`MutableList` and the classes used as lists (`ArrayList`, `LinkedList`,
`ArrayDeque`, `Queue`), `Set` and `Map` with their hash and linked classes, and `Map.Entry`. The
operations are a table by name in `Collections.kt`; one that is not there is an error. Lambdas are
supported as arguments of the stdlib functions that `Lowering.kt` inlines: `let`, `run`, `with`, `also`,
`apply`, `repeat`, `forEach`, `map`, `filter`, `all`, `any`, `none`, `find`, `count`, `sumOf`, `fold`,
`getOrPut`, `List(n) { }`, `Array(n) { }` and a few variants. A local function becomes a private function that takes the
variables it captures as further parameters, last, and returns the ones it assigns.

**What is checked.** The translation is exact if no change to a collection can be seen under another name:

- *Owners.* Each collection that changes is held by one variable, or by one place in another collection.
  Giving it to something else (`res.add(list)`, `m[k] = list`, `val b = a`) is a move: the variable
  cannot be used afterwards, unless it gets a new value first. To go on changing it, add a copy
  (`res.add(ArrayList(list))`, `list.toList()`). Copying a list of lists copies only the outer one.
- *Borrows.* `val r = g[i]` and `m[k]!!` name a part of `g` or `m`. A change through `r` is written back to its
  place, and while `r` is used later, nothing else may change `g`.
- *Parts taken out.* `val l = m.getOrDefault(k, new)` or `m[k] ?: new`, changed and then put back by
  `m[k] = l` on every path.
- *Loops.* `for (x in xs)` needs `xs` to stay as it is, as does an operation whose later argument changes it.
  A loop over a map or a set whose keys change throws `ConcurrentModificationException`, as on the JVM.
- *Parameters.* A returned collection is a new one, not an argument or a part of one. If a function changes a
  parameter that could be part of another one, it must be private, so that all its calls are checked.

`src/test/resources/collections/` has programs for each rule: `Accepted.kt`, whose results are those of
the JVM and are proved in Arend, and `Rejected.kt`, with the message for each. Like `Ownership.kt`, the
check is trusted.

**Assumptions.** As with rows of arrays, nothing checks that the collections inside an argument from
outside the program are different objects. Hash maps and sets iterate in the JVM's order (SUBSET.md 13.6); with
the red-black trees that full buckets become. A run that iterates one with a tree that the JVM orders by the addresses
of its keys, which takes different lists with the same hash code, ends in `rUnsupported tiedKeys`. An index out of
bounds in a list from `listOf(a, b, ...)` throws `IndexOutOfBoundsException`, where the JVM throws its
subclass for arrays.

**Not yet.** Goals (below) are not generated for functions whose code uses `for` over a collection or
operations that have no step lemma; such a function keeps its views and contract, and statements about
it are proved from the code.

## Specifications

A specification is an Arend file, written by hand, that kt2ard takes among its inputs next to the
Kotlin file it specifies. It names that file by importing its generated module, and the Kotlin code
carries no annotations. kt2ard copies the specification, unchanged, next to the generated module,
and reads only which contracts it defines. In the samples it is `samples/problems/NNN/Spec.ard`:

```arend
\import Kt.Base
...
\import problems.p017_lowest_common_ancestor_of_a_binary_tree.Solution

\func IsLCA (root p q : Maybe TreeNode) (a : TreeNode) : \Type => ...

-- problem.md's claim: on its inputs, lowestCommonAncestor returns the lowest common ancestor.
\func statement : \Type =>
  \Pi (root p q : Maybe TreeNode) -> Input root p q -> \Pi {result : Maybe TreeNode}
    -> Solution.lowestCommonAncestor-returns root p q result -> Answer root p q result

-- The contract proofs go through; it holds at every recursive call, too.
\func lowestCommonAncestor-pre (root p q : Maybe TreeNode) : \Type => ...
\func lowestCommonAncestor-post (root p q : Maybe TreeNode) (result : Maybe TreeNode) : \Type => ...
```

It holds two kinds of definitions, for two purposes.

- **Statements** are what is claimed about the code: any closed type, `\func name : \Type => ...`.
  They see the code through *views*. For each function `f` of a file with a specification, the
  generated module has `f-returns-in n x result`, "`f(x)` returns `result` with at most `n` nested
  calls and loop iterations", and `f-returns x result`, the same for some `n`. For tier 2 they also
  take the heaps: `f-returns x heap result heap'`. A view hides fuel, the receiver of a class without
  fields (`Solution()`) and how outcomes are represented, so a statement reads close to Kotlin:
  `Solution.lowestCommonAncestor-returns-in (nodeCount root Nat.+ 1) root p q result`. A statement
  can say anything Arend can: problem.md's claim (`statement` in each sample), a fact about several
  functions, or that a call returns, and how deep it recurses. Each sample's `statement` says that on
  every allowed input the solution returns an answer, so a solution that loops or throws does not
  satisfy it; 016's and 017's also bound the depth (SUBSET.md 13.8).
- **Contracts** are the interface that proofs go through: `f-post`, and `f-pre` if there is a
  precondition, for the function whose Arend name is `f` (the second overload of `f` is `f'2`).
  They are optional; a function with one gets proof goals (below). A contract describes every call,
  so a recursive function needs one that holds at its recursive calls, which can be more general
  than what the statement needs. 017's contract covers subtrees that hold both of `p` and `q`, one
  of them or neither; its statement is only about trees that hold both, and follows from it. For a
  function that is not recursive the contract can be the statement itself (016's `isValidBST-pre`
  is `Input`). A contract is partial correctness; with a *measure* `f-measure`, a natural number of
  the parameters that every call makes smaller, kt2ard also generates the statement that `f` returns
  and goals that prove it (below).

The rest of what goes in a specification:

- **Signatures.** `f-pre` takes the parameters, by any names, and `f-post` also the result. For a
  function of tier 2 both also take the heap at entry and `f-post` the heap at exit:
  `f-post x heap result heap'`. Functions of tiers 0 and 1 have no heap. The receiver is not a
  parameter of either. A `Bool` expression stands for "is `true`".
- **State passing.** The `result` of a function that returns arrays it changes is the tuple the
  translation returns: `maxGain-post node best result`, with the returned `Int` in `result.1` and the
  new `best` in `result.2`; only the array, if the function returns `Unit`. The arguments are the arrays'
  values before the call.
- **Vocabulary.** Arrays of tiers 0 and 1 are read with `alen` and `nth` (`Kt.Pure`), and value
  classes are their data types, matched on their constructors (`just (mkTreeNode v l r)`).
  kotlin-shared's `Kt.Spec` has the unbounded integers (`toZ`, `+Z`, `*Z`, `<=Z`, `sumBelow`, ...)
  and, for heap data in tier 2, `arrLength`/`intAt`, `intField`/`refField` and trees (`TreeAt`,
  `Reach`, `Child`). Each class whose instances live in the heap gets its field indices as
  `C.<property>-field`.
- **Contracts in the output.** A file with contracts gets a third module, `SolutionGoals` for
  `Solution.kt`, which imports the code and the specification. For each function `f` with a
  contract it holds `f-contract : \Type`: for all arguments satisfying `f-pre`, if
  `f-returns x result`, then `f-post x result`. This is partial correctness: a run that throws,
  leaves the subset or does not finish promises nothing. A tier 2 contract does not assume Kotlin's
  typing of the arguments (which object a reference points to); code and specifications read the
  heap through the same functions.
- **Goals.** Where goal generation supports `f`'s code, `SolutionGoals` also has the record
  `f-goals` and the function `f-sound : f-goals -> (contracts of the callees) -> f-contract`. This
  is Rattle's approach, verification conditions: the walk through the generated code is generated
  and checked by Arend, and the user proves only plain propositions. There is one goal per path to a
  return, `retL` (L = the Kotlin line of the return), and one per call to a function with a
  precondition, `preL`. A goal quantifies over what is known on its path:
  - the arguments, and `heap` for tier 2 (implicit), and the precondition, `pre`;
  - the outcome of each condition, `cL : <condition> = true` (or `false`);
  - the value of each smart cast or `!!` of `x`, `x!`, with `x!-is : x = just x!`;
  - the result `rL` of each call to a function with a contract, with `rL-post`, its postcondition.

  A call to a function without a contract is inlined: the walk goes on through the callee's code,
  its conditions join the path, and each of its returns continues the caller's path with the
  returned value. A callee without a contract must not be recursive. Fields of value classes read
  on the way appear as accessor applications (`TreeNode.val node!`), and fields of heap objects as
  `intField heap p i` and `refField heap p i`. A return goal states `f-post` of the returned value.
  `f-sound` calls `f-sound-fuel`, which goes by induction on fuel with the lemmas of `Kt.Lemmas`
  (those for `Result` end in `R`: `bindR-inv`, `ifR-true`, `smartCastR-step`, `bindR-inline`, ...).
  It uses `f`'s own contract for recursive calls, and parameters `g-c : g-contract` for the callees
  with contracts. Functions of tier 2 that only read the heap get `f-frame : f ... heap = ok r h' ->
  h' = heap` in the code module, so that goals after calling them still talk about the same `heap`,
  and the user never proves frame conditions; functions of tier 0 have no heap to frame. Supported
  so far: conditions, locals, join points, field reads, smart casts, `!!`, array reads, loops (in
  tiers 0 and 1, below), the arrays of tier 1 bodies (below), and calls to functions of the same
  kind (with or without a heap), mutual recursion excepted. A function with other writes or library
  calls gets a warning and keeps only its contract.
- **Loops.** As in Rattle, a loop is proved with an invariant, and the walk through it is generated.
  A function of tier 0 with loops gets a record `f-invariants`, which the proof implements, with a
  field per loop: `loopL` (L = the loop's line), a predicate on the parameters, the locals the loop
  reads (by their names in the code, such as `size'`), for a `for` loop its value and whether there
  is one (`i`, `more`), and the loop's variables by their Kotlin names; with a measure, also
  `loopL-measure`, a natural number of the same. `f-goals` and `f-termination-goals` take that
  implementation, `invs`, as a parameter. A loop's goals are `enterL`, its invariant at the start,
  and `nextL`, the invariant of each state an iteration goes on with. An iteration starts from the
  invariant (`invL`) and the facts on the path to the loop, and so does the code after a `for` loop,
  with no value left; a return inside the loop or after it is a `retL` goal as before. Once a loop
  is left, the goals of a later loop do without its variables and invariant, and without the facts
  that mention them: the later loop's invariant carries what it needs. An array read (`aGet`) adds
  the fact that its index is in bounds, `bL : ltN i (alen xs) = true`. `f-sound` applies
  `loopR-sound` or `forR-sound` (`Kt.Lemmas`) to the generated walk through an iteration.
  `Kt.Loops` has helpers in the terms of these goals for the loops over `Int` ranges: `UntilAt`
  with `until-start`, `until-next`, `until-value` and the measure `until-left` for
  `for (i in lo until hi)`, `UpToAt` and `upto-*` for `lo..hi`, and the measure `downTo-left`
  with `downTo-start` (a loop `t - 1 downTo 0` starts with `t` values left) and `downTo-down` for
  `downTo 0`.
  Loops of tier 2 are not supported yet. A loop that changes an array by state passing has the array
  among its variables. A write makes it `aset a i v` in the goals, as in tier 1, and adds the fact that the
  index was in bounds.
- **Tier 1: arrays as models.** A tier 1 function runs on a private heap, but its goals never
  mention it: each array the body allocates is a *model*, an `Arr` value (`Kt.Models`). `thaw xs`
  of an argument holds `xs`, `IntArray(n)` holds `aFill 0 n` and `IntArray(n) { v }` `aFill v n`; a
  write `a[i] = v` makes the model `aset a i v`; a read is `nth a i`, `size` `aSize a`, `max()`
  `amax a`; and the frozen result `b` comes with `same : SameArr b a`, the same length and
  elements. Reads and writes add the fact that the index was in bounds (`bL`), an allocation that
  the size was not negative (`nL`), and `max()` that the array was not empty. `thaw` asks that the
  argument have fewer than 2^31 elements, as a JVM array does (`sizeL`), and adds that its size is
  then its length and not negative (`szL : alen xs = aSize xs`, `nL`), which settles
  `IntArray(xs.size)`. A loop's invariant also takes the models of the arrays it writes, by their
  Kotlin names, and its measure does not; the goals inside the loop know each such array's length
  (`res-len : alen res = aSize nums`). The generated proof carries, for each array, a proof
  `Holds cInt kInt h r a` that the current heap holds the model at its reference, and steps with
  the lemmas of `Kt.Models` (`thaw-holds`, `arrSet-holds`, `forK-sound`, ...). Only `Int` arrays,
  allocations outside loops, and a first allocation whose size depends on the arguments are
  supported: one Arend can compute from literals alone (`IntArray(2)` before any `thaw`) runs on
  the literal empty heap, and no step lemma matches the computed code.
- **Termination.** For a function `f` of tier 0 with a contract and `f-measure`, `SolutionGoals`
  also holds `f-terminates`: from arguments satisfying `f-pre`, `f` returns with more fuel than its
  measure, so the measure bounds the depth of its stack. Its goals are the record
  `f-termination-goals`, and `f-termination` proves `f-terminates` from them and the termination of
  the functions `f` calls (which need measures too). There is a goal per call on each path: `decL`,
  the callee's measure is below the caller's, and `tpreL`, the callee's precondition. A smart cast or
  `!!` that a condition on the path does not show to succeed gets a goal `castL` or `nullL`, and a
  path that throws a goal `throwL` (it is impossible). The proof steps through every run of the code,
  `returns : <code> = o`, down to `isOkR o = true`, with the same lemmas as the contract's and
  `okR-leaf`, `okR-of`, `bindR-ok` and `ltN-below`. A loop needs its invariant at the start
  (`tenterL`) and, given it, its measure below `f-measure` there (`fitL`), so that the fuel suffices;
  each state an iteration goes on with must satisfy the invariant and have a smaller measure, one
  goal for both (`tnextL`, a `\Sigma`). The proof applies `loopR-total` or `forR-total`. An array
  read needs its index in bounds (`boundsL`); in tier 1 an allocation needs a size that is not
  negative (`nonnegL`), `thaw` an argument with fewer than 2^31 elements (`tsizeL`), and `max()`
  an array that is not empty (`nonemptyL`). Each of these is then a fact on the path, under the
  name the contract's walk gives it. Calls to functions without contracts are not inlined here yet, and functions
  of tier 2 are not supported yet. After a call that returns arrays it changed, the goals also have
  the callee's postcondition (`rL-post`), since the code goes on with those arrays; `f-termination` then
  takes the contracts of these callees, and of `f` itself if it is recursive, before their termination:
  `maxGain-termination tgoals (maxGain-sound goals tgoals)`.
- **Both.** For a function with both kinds of goals, a contract goal that the termination goals
  state too, with the same hypotheses (an invariant at the start, `thaw`'s size, a callee's
  precondition) or as the first half of a `tnextL`, is not repeated: the contract's proof takes it
  from the termination goals, and `f-sound` then also takes them, `f-sound invs goals tgoals`. The
  contract's own goals are mostly its returns. Such a function of tier 0 or 1 also gets `f-total invs goals tgoals ...`
  (`invs` only with loops; then the contracts and the termination of its callees): on arguments
  satisfying `f-pre` it returns a result satisfying `f-post`, `\Sigma (result : R) (f-returns x
  result) (f-post x result)`. That is the shape of every sample's `statement`, so with `f-pre` its
  `Input` and `f-post` its `Answer`, the statement is that application.
- **Proofs.** They live outside the generated code, in the Arend library
  [`samples/proofs`](../samples/proofs), one module `<package>.Proof` per problem. It depends on
  kotlin-shared and on [`samples/kt2ard-samples`](../samples/kt2ard-samples), the generated code,
  which is kept in the repository so that the goals can be read and proofs written against them.
  A proof implements the goal records, applies the generated `-sound` functions, and proves the
  statements from the contracts:
  ```arend
  \func helper-goals : isValidBST'2-goals \cowith
    | ret20 c => ...                                  -- node == null
    | ret21 _ _ q lq c => ...                         -- the left bound check fails
    ...
  \func isValidBST'2-proof : isValidBST'2-contract => isValidBST'2-sound helper-goals
  \func isValidBST-proof : isValidBST-contract => isValidBST-sound main-goals isValidBST'2-proof
  \func isValidBST'2-t : isValidBST'2-terminates => isValidBST'2-termination helper-termination-goals
  \func isValidBST-t : isValidBST-terminates => isValidBST-termination main-termination-goals isValidBST'2-t
  \func statement-proof : statement => \lam root i =>
    \let t => isValidBST-t root i (nodeCount root Nat.+ 2) (ltN-suc (nodeCount root))
    \in (t.1, t.2, isValidBST-proof root i (nodeCount root Nat.+ 2, t.2))
  ```
  `checkSamples` writes every statement, contract and termination statement that no proof module
  gives a term of into `Obligations.ard` as an open goal, `<name>-open : … => {?}`. It fails if a
  proof module has an error or a goal; if a claimed proof does not prove the obligation itself, which
  it checks in a generated module that imports the obligation from where it is stated and the proof
  under another name, so that a proof module cannot define its own `statement`; and if kotlin-shared,
  a specification or a proof declares an `\axiom`.
- **Errors.** A specification must import the generated module of exactly one of the Kotlin files,
  and a Kotlin file can have one specification. A `-post` that names no function, or a `-pre`
  without a `-post`, is a warning. Contracts and measures are top-level definitions of any kind
  (`\func`, `\data`, ...); kt2ard finds them with a lexer that knows Arend's comments and blocks
  (`ArendSource`), and warns about a `-pre`, `-post` or `-measure` inside a `\where` block, which
  generated code does not see.

Each translatable sample's `statement` was written from its `problem.md` alone, without looking at
the code. That surfaced a gap in 004's statement: the constraints bound prefix and suffix products,
which does not bound every answer, so its answer is the exact product only when it fits in 32 bits.
Proving 017 surfaced an error in its statement: "all node values are unique" was first stated over
the nodes of the tree as values, which lets the same subtree occur twice. Then the statement was
false: in the tree 1 with the subtree [2, 3] on both sides, for `p` = 3 and `q` = 2 the code returns
the root rather than 2. Uniqueness now counts positions (`UniqueValues`).

**016 and 017 are proved**: their contracts and termination from the generated goals, and their
statements from those (`samples/proofs/src/problems/p016_validate_binary_search_tree/Proof.ard` and
`p017_lowest_common_ancestor_of_a_binary_tree/Proof.ard`). All their functions are of tier 0 and
`TreeNode` is a value class, so no goal mentions a heap.

- **016.** `isValidBST` returns `validBST root`, the problem's definition of a BST; its helper
  returns `bstIn left' right' node`, the tree is a BST within the bounds. The helper's 12 goals are
  each one case of `bstIn` (a bound check fails, or the result is that of the subtrees), and the
  main function's single goal is the pure lemma that `bstIn` without bounds is `validBST`, which
  uses transitivity of `<`.
- **Termination.** Both measures are the number of nodes, so the statements bound the depth by it
  (`nodeCount root + 2` for 016, whose entry function calls the helper, and `nodeCount root + 1`
  for 017). The goals are that each recursive call is on a smaller tree, `ltN-plus-l`/`ltN-plus-r`,
  and for 017 the preconditions of the recursive calls again; the smart casts are justified by the
  conditions before them.
- **017.** The contract requires `p` and `q` to be the only nodes with their values. It gives the
  lowest common ancestor when both are in the tree, the one that is when only one is, and null when
  neither is. Of its 32 goals, 22 are paths on which `p` or `q` is null, which the precondition
  excludes. The rest follow from lemmas about nodes and values: which subtree a node is in is
  decidable by looking for its value, and with unique values no value is in both subtrees.

**009 and 030 are proved** without contracts or generated goals, written before goal generation
supported loops (above): each `statement` is proved directly, as total correctness, with kotlin-shared's
`Kt.Loops` and `Kt.Arith`. A proof walks forward through the generated code (`returns-if`,
`returns-aGet`, ...) and proves each loop by induction with an invariant and a measure
(`loopR-returns`, `forR-returns`). The code a lemma is about is read off the goal; where Arend checks
an argument before it knows the goal, a helper states only the shape of the call (`loop-unfold`:
`trap (suc f) ... = loopR f (neg32 1, 0, 0, neg32 1, aLastIndex height) _`) and `idp` fills in the
rest. Arithmetic is on natural numbers: `Kt.Arith` says what `iadd`, `isub`, `imul`, `imax` and
`imin` compute on values below 2^31, and what `maxZ`, `minZ`, `-Z` and `sumBelow` of the
specifications are on non-negative values.

- **009.** `robRange` is the dynamic programme `dp` for houses in a row: after `j` houses it holds
  the best loot and the best loot without the last house. No choice without adjacent houses beats
  it (`dp-upper`), and `wp` builds one that achieves it. On the circle a choice leaves out the
  first or the last house, so it is a choice in one of the two rows `rob` runs the programme on.
- **030.** With `L i` and `R i` the tallest bar up to and from `i`, the invariant is that both
  pointers' maxima are at most the taller of the two current bars, and that `volume` is the water
  of the bars outside `(l, r)`. The pointer at the lower bar moves, and the water the code adds for
  the bar it reaches is that bar's water (`counted-left`, `counted-right`).

**005 is proved** from generated goals: its specification has `maxArea-pre` (`Input`), `maxArea-post`
(`Answer`) and the measure `alen heights`, so the walk through the code, the bounds of the array reads
and the termination are generated, and the proof (`Proof.ard`) implements `maxArea-invariants` and the
goals. The invariant: every pair of lines not both inside `[lo, hi]` holds at most `maxArea`, and
`maxArea` is 0 or the area of a pair; the measure is `hi - lo`. A pair with the lower of the two current
lines and a line inside is no wider and no higher than the pair just measured (`next`).

Values stay small: the bounds of the specification (at most 100 houses of 1000, 100000 lines of
10000, 20000 bars of 100000) keep every sum and product below 2^31, so no operation wraps.

**001, 002, 003, 010, 011, 015, 018, 020, 021, 022, 023 and 028 are proved** directly from their code, with the facts of kotlin-shared's
`Kt.CollectionLemmas` and `Kt.StringLemmas`, since goals do not cover collections yet.

- **001**: `threeSum` returns every triplet of values with the sum 0 once. Sorting permutes the elements
  (`aSort-permutes`), so it is enough to find the triplets of the sorted array. The list has those that start
  before `i`, and those from `i` on whose other two indices are not both between `j` and `k`. A triplet that is added
  is new, since the code skips an `i` or a `k` with the same element as the last one.
- **002**: `groupAnagrams` returns the strings in groups: two are in the same group exactly if they are anagrams.
  The key under which a string is stored is the text of its letter counts, which tells different counts apart
  (`ints-join-inj`). The map has the strings read so far, each under its key, and its values are the groups.
- **003**: `longestConsecutive` returns the length of the longest run of consecutive integers. The first loop
  makes the set of the numbers; from a number without a predecessor the inner loop finds the longest run;
  and every run is part of one that starts at such a number. The values' range bounds the length of a run,
  so no `Int` wraps.
- **010**: `wordBreak` says whether the string has a segmentation. After the step at `i`, `cache[j]` is right for all
  `j >= i`; in the loop over the words each one was tried, is still to come, or the cell is set.
- **011**: `canFinish` says whether every course can be finished. `preReq` has the required courses that were not
  taken yet, and the queue the courses that wait for none. If every course is taken, the order is a schedule;
  otherwise each course that is left requires another one that is left, and following them leads to a cycle.
- **015**: `ladderLength` returns the number of words of a shortest ladder. The search goes level by level, and no word
  left in the set is one letter away from one that was polled. So when `endWord` is polled first, there is no shorter
  ladder, and if the queue runs empty there is none. `neighbors` finds each word once (`Tried`), which
  bounds the queue and the number of levels.
- **018**: `deserialize(serialize(root))` is `root`, for every tree. `serialize` appends the tree in preorder,
  a token and a comma for each node; `split(",")` finds these tokens, since none has a comma; and
  `deserialize` takes the tokens of one tree off the queue, whatever follows them.
- **020**: `kthSmallest` returns a value of the tree with `k - 1` smaller ones. `current` and the stack stand for
  the values still to come, in order (`pending`): going left does not change them, and a pop takes the
  first one off. In a search tree that order is ascending.
- **021**: `permuteUnique` returns every permutation once. `backtrack` appends all lists that use up `count`,
  each after `permut` and each once, and leaves `permut` and `count` as they were; its loop has found those that
  start with a key it has passed. The loop goes through each key once, in whatever order (`keys-listed`).
- **022**: `combinationSum` returns every combination once. `dfs` finds the ascending lists of indices whose
  candidates have the sum `target`, each once; and a combination is the numbers of exactly one such list, since the
  candidates are distinct.

- **023**: `solveNQueens` returns every placement once. A placement has one queen in each row, so it is given by
  the column in each row. `backtrack` appends all placements that go on from the queens of the first rows, and leaves the
  board and the sets with what they had, though not in the same order of iteration, which it does not use.
- **028**: `topKFrequent` returns `k` different values such that no other one occurs more often. `freq[c]` has the values
  that occur `c` times, each once, and the last loop takes them from the most frequent ones on. It does not
  run out of them, since `k` is at most the number of different values (`distinct-len`).

In 002 and 028 a bucket of the hash table can become a tree (in 028, with eleven multiples of 64). Their keys
are strings and numbers, which are comparable, so the order is modelled for every input (`untied-put`), and
the proofs hold for any order (`entries-listed`).

**019 is proved** with contracts and generated goals. By state passing its code has no heap:
`maxGain` returns the value of `best` with its result.

- **The contract** of `maxGain` says what it computes in Kotlin's `Int`, by two functions of the tree:
  it returns `gain node`, and `best[0]` becomes `peak node best[0]`. So its goals are a few equations,
  and everything about paths is a fact about `gain` and `peak`, without code.
- **No sum wraps**: the sum of a path that starts at a node and goes down is at most 1000 for each node
  below it, which is at most 30,000,000. In integers, `gain` and `peak` then satisfy the equations one
  expects (`G-node`, `P-node`), by kotlin-shared's `Kt.Integers`.
- **No path is better** (`no-better`). A path goes up and then down, since it cannot turn back without
  repeating a node. The part below its highest node is worth at most the `gain` of the children there.
- **Some path is as good** (`best-path`): from the node where `peak` is attained, down the better
  children on both sides. Its nodes are distinct because positions below different children differ.

## Usage

```sh
./gradlew :kt2ard:installDist
kt2ard/build/install/kt2ard/bin/kt2ard -d out/src path/to/Foo.kt [FooSpec.ard]   # kotlinc's options; -d = output dir

./gradlew check                                   # everything below
./gradlew :kt2ard:test                            # unit tests; those that typecheck generated code need arend
./gradlew :kt2ard:checkSamples                    # all of samples/problems; -Pproblems=005,016 for a subset
./gradlew :kt2ard:updateSamples                   # the same, after bringing samples/kt2ard-samples up to date
./gradlew :kt2ard:testKotlinShared                # all of kotlin-shared, and its own Arend tests

# by hand (-L: where kotlin-shared and kt2ard-samples are)
arend -L . samples/kt2ard-samples                 # tests, specifications, goals, generated proofs, open obligations
arend -L . -L samples samples/proofs              # the proofs
```

`checkSamples` does the following for each problem:
1. generates `Harness.kt`, which builds each `tests.json` input with plain Kotlin;
2. runs it on the JVM and compares the results with `tests.json`;
3. translates `Solution.kt` and `Harness.kt`, with the problem's `Spec.ard`;
4. writes `Tests.ard`, one theorem per case stating that the translation computes the JVM's result,
   and `Obligations.ard`, the statements and contracts without a proof in `samples/proofs`. A case
   marked `"arend": false` in `tests.json` is JVM-only: steps 1-3 include it, but it gets no theorem,
   and the problem's line in the table says so (`ok: 6 cases translated, 1 JVM-only`). It is for
   inputs too large to evaluate in Arend: 007's `large-coin-values` (25,000 loop iterations over a
   6250-element array) needs more than the 1000 iterations of fuel per loop that the tests give, and
   overflows the Arend CLI's default Java stack; with `JDK_JAVA_OPTIONS=-Xss1g` and enough fuel it
   takes about 40 s;
5. checks that the repository's copy of the generated library, `samples/kt2ard-samples`, is what
   kt2ard generates now (into `kt2ard/build/samples/kt2ard-samples`), and fails with the list of
   files that differ if not;
6. typechecks all of kotlin-shared with the `arend` CLI (which reports errors only for the modules it is
   asked for, not for the libraries they import), then `samples/kt2ard-samples`, then the proof modules of the
   translated problems, and then a generated library (`kt2ard/build/samples/check`) that checks each
   claimed proof against its obligation; and it fails on any `\axiom` in kotlin-shared, the
   specifications or the proofs.

`checkSamples` writes nothing into the repository. When kt2ard's output changes, `updateSamples`
copies the new output into `samples/kt2ard-samples` and then runs the same checks, so the change,
and any change in the goals proofs depend on, shows up in `git diff`. The Kotlin harnesses and JVM
classes go to `kt2ard/build/samples`.

**The `arend` CLI.** The tests, `checkSamples` and `testKotlinShared` use `arend` from the `PATH`,
or the one `-Parend=<path>` names, and fail if there is none: generated code and proofs mean nothing
until Arend has checked them. `-PskipArend` runs without it, skipping those checks explicitly. Each
run of the CLI is stopped after `-ParendTimeout` seconds (300 by default) and then fails: Arend does
not finish when a proof makes it expand a large literal (kotlin-shared README, "Evaluation"). kt2ard
needs Arend 1.13 (`langVersion` in the `arend.yaml` files), which is not released yet; CI builds the
CLI from [arend-lang/Arend](https://github.com/arend-lang/Arend) at the commit pinned in
`.github/workflows/ci.yml`.

The JVM run covers all 30 problems and every case, JVM-only ones included, and every `tests.json`
expectation holds.

## Arend pitfalls the backend works around

- **Parsing.** Arend's ANTLR parser takes exponential time on unparenthesised
  `m >>= \lam x => ...` chains: over 60 s at depth 20. The printer always parenthesises the lambda.
- **Failing tests.** When `p = v` fails, the CLI's error printer normalises `p` completely
  (`NormalizationMode.RNF`, under every lambda) and does not terminate. Tests are therefore stated
  as `sameResult eq p v = true` (`run p` for code that needs a heap), which fails in about a second
  and shows the computed value.
- **Evaluation speed.** See [kotlin-shared](../kotlin-shared/README.md#evaluation).

## Compiler version

The pipeline and IR APIs are compiler internals and change between releases. The Kotlin Gradle
plugin and `kotlin-compiler-embeddable` are pinned together in `gradle/libs.versions.toml`
(currently 2.4.10).
