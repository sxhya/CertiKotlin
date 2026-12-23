# Plan: the Arend backend and the `kotlin-shared` Arend library

Status (2026-12-21): partly implemented. kt2ard translates the SnaKt-like core (see
`kt2ard/README.md`), and 7 samples pass their tests in Arend. The implementation differs from this
plan in two places: there is no separate intermediate form, because the translation goes from IR
straight to continuation-passing Arend, with join points and variables carried as explicit state;
and tests compare with `sameResult` instead of `=` (kt2ard README, "Arend pitfalls"). Not done
at that date: strings, `Array<T>`, collections and the JVM `HashMap` order of SUBSET.md 13.6, lambdas and
local functions (all done since, for 23 samples: `kt2ard/README.md` has the current state), exceptions, `Double`, and the proofs of §6.

Original status: plan only, nothing here is implemented. It builds on `samples/SUBSET.md` (what the subset
is) and `samples/AREND_PLAN.md` (the choice-free semantics: `KM`, `Outcome`, `Heap`, fuel). Where
this plan changes something in those documents, it says so.

Goal: `kt2ard` translates all 30 samples into Arend modules that typecheck against a library
`kotlin-shared`, each with a generated `Tests.ard` whose cases are proved by `idp`; and the library
carries the facts needed to start proving properties of the translated programs.

## 1. What the backend actually receives

Checked by dumping the IR that fir2ir produces (before any JVM lowering) for 013, 014 and 027.
These observations drive the design:

| Kotlin source | IR the backend sees | Consequence |
|---|---|---|
| `inline` stdlib calls (`let`, `apply`, `IntArray(n) { }`, `component1`) | ordinary `CALL`s with `FUN_EXPR` lambda arguments; nothing is inlined | AREND_PLAN §3.6 assumed the compiler inlines these. It does not at this stage, so the backend expands them itself (§3.5). |
| `for (x in e)` | `BLOCK origin=FOR_LOOP` holding `e.iterator()` and a `WHILE` over `hasNext()`/`next()` | Recognise the block by origin and by the callee of `iterator()`; do not model iterator objects (§3.4). |
| `a?.f()`, `a ?: b`, `&&`, `\|\|`, `if`, `when` | all are `WHEN`, with origins `SAFE_CALL`, `ELVIS`, `ANDAND`, `OROR`, `IF`; safe calls introduce `IR_TEMPORARY_VARIABLE`s | One `WHEN` translation covers all of them. |
| smart casts | explicit `TYPE_OP IMPLICIT_CAST` | No flow analysis needed; the cast is a node. |
| platform types (`queue.poll()`) | explicit `TYPE_OP IMPLICIT_NOTNULL` at each use | Rule 13.3 becomes a check for this node (and for `FlexibleNullability` types). |
| `==`, `<`, `!` | calls to `kotlin.internal.ir.EQEQ`, `less`, `Boolean.not` | Intrinsics, selected by the static argument types. |
| `i++`, `a[i] += x` | `BLOCK origin=POSTFIX_INCR` etc. with temporaries, `SET_VAR`, `inc()` | Already sequenced left to right; translate the block as is. |
| `val (a, b) = e` | a temporary plus `componentN()` calls | No special destructuring support needed. |
| property access | calls to `<get-x>`/`<set-x>` (`origin=GET_PROPERTY`) | Default accessors become direct field reads and writes. |
| `HashMap`, `ArrayList`, `HashSet`, `StringBuilder` | `java.util.*`/`java.lang.*` classes, members with `EnhancedNullability` | Even "pure Kotlin" samples call Java members. The model table (§3.6) is keyed by Java symbols too, and 13.3 must be an allow-list, not "no `java.*`". |
| lambda passed to `PriorityQueue` | `TYPE_OP SAM_CONVERSION` over a `FUN_EXPR` | See decision D1. |
| local functions, non-local `return` | nested `FUN`; `RETURN` whose target is the outer function's symbol | Lambda lifting (§3.3); expansion of the lambda makes the `return` local. |

## 2. Architecture

```
IrModuleFragment
  │  1. SubsetChecker      rejects what is outside the subset, with source locations
  │  2. Lowering           IR → KIR (a small typed, sequenced intermediate form)
  │  3. Arend generation   KIR → Arend AST → text
  ▼
problems/pNNN_slug/Solution.ard
problems/pNNN_slug/Tests.ard      4. from tests.json (separate generator, §5)
```

Why an intermediate form: the three hard problems (evaluation order, mutable locals, abrupt
exits) are analyses over a tree, and doing them while printing Arend text is how such translators
become unmaintainable. KIR is where they are solved; Arend generation is then a mechanical print.

"Landing gracefully" means three guarantees, each enforced by a test:

1. **Total.** The IR visitor has a case for every IR node kind. A node the backend cannot
   translate produces an error diagnostic at its source position that names the construct and
   the SUBSET.md rule, never an exception and never silently wrong output.
2. **All or nothing.** As today, no file is written if any error was reported.
3. **No unmodelled calls.** A call to a function with no entry in the model table is an error
   naming the symbol. The backend never guesses a semantics.

## 3. Translation design

### 3.1 Types

Typed, as AREND_PLAN §3.4 decided. IR types map as:

| Kotlin | Arend |
|---|---|
| `Int`, `Char`, `Boolean`, `Double`, `Unit` | `Int32`, `Char16`, `Bool`, `Float64`, `\Sigma` |
| `String`, `Pair<A,B>` | `KString`, `\Sigma A B` (values, not heap objects) |
| `T?` | `Maybe T` |
| arrays, collections, user classes | `Ref` (an address; the static Kotlin type picks the heap operations) |
| `Nothing` | no values: an expression of this type never returns normally |

The cost of a typed embedding is that Kotlin's implicit subtyping must become explicit. IR has no
node where a `T` is used as a `T?`, so lowering tracks an expected type at every use site
(argument, assignment, `return`, branch join) and inserts `just`. `IMPLICIT_CAST` from `T?` to `T`
becomes an `unwrap` that yields `unsupported` on `nothing`; the heap-invariant proof shows that
branch unreachable. `Any?` appears only as the parameter type of `EQEQ`, which is resolved by the
argument types, so no universal type is needed in generated code.

### 3.2 Expressions and evaluation order

Lowering puts every expression in sequenced form: each sub-expression that can have an effect
(heap access, a call, `/`, `%`, `!!`, anything that can throw) is bound to a name, left to right,
before its consumer. Pure operations (`+`, comparisons, `shl`, constants, reads of immutable
locals) stay nested. This is what fixes choice point #8 of AREND_PLAN.

### 3.3 Variables, functions, classes

- **`val` locals:** Arend `\let`/lambda binders.
- **`var` locals not captured by a local function:** state passing. For each `if`, `when` and loop,
  lowering computes the set of outer variables its body assigns; the construct returns their new
  values as a tuple and the continuation rebinds them. Loops take that tuple as their state.
  This keeps locals out of the heap, so proofs about `i` and `sum` are about Arend values.
- **`var` locals captured and assigned by a local function** (021, 023, 027): a heap `box`, as in
  AREND_PLAN §3.4. Simple and uniform; threading them as extra results is a later optimisation.
- **Functions:** one top-level `\func` per Kotlin function, with `fuel` first and `this : Ref` for
  members. Local functions are lifted, taking captured `val`s and boxes as extra parameters.
- **Abrupt exits:** `Comp` (`normal`/`ret`/`brk`/`cont`) is used only in bodies where lowering
  finds an early `return`, `break` or `continue`. Straight-line code stays plain `KM`.
- **Classes:** a constructor of the per-program `ClassId` type plus a field layout (name → index).
  A constructor call allocates and then runs initialisers in declaration order.
- **Names:** `Class.member`; overloads (016, 018) get a suffix from their parameter types; lifted
  local functions are `outer.inner`; names that clash with Arend keywords or are not Arend
  identifiers (`` `val` ``) are escaped by one fixed, injective scheme.

### 3.4 Loops

A `FOR_LOOP` block is matched on the callee of `iterator()`:

| Iterated expression | Combinator |
|---|---|
| `a..b`, `a until b`, `a downTo b`, `x.indices`, char ranges | `forRange` (pure bounds, no heap) |
| arrays, `String` | `forEachArray` / `forEachString` by index |
| lists, deques | `forEachList`, with the modification-counter check |
| maps (`keys`, `values`, entries), sets | `forEachMap` / `forEachSet`, insertion order |

Anything else is an error. `while` and `do-while` use `whileM`. There are no first-class iterator
objects in v1.

### 3.5 Inline stdlib functions with lambdas

Each has a hand-written expansion in the backend, applied at the call site:

- `let`, `also`, `apply`, `run`, `with`: substitute the receiver/argument into the lambda body.
  The non-local `return` in 013 then is an ordinary `ret`.
- `IntArray(n) { }`, `Array(n) { }`, `MutableList(n) { }`: allocation plus a `forRange` fill.
- `forEach`, `all`, `any`, `filter`, `map`: the matching loop of §3.4.
- `sortBy { }`, `compareBy { }`: the lambda becomes an Arend function passed to the library sort.
  It is never stored in the heap.

### 3.6 The model table

One registry maps an external symbol (fully qualified name plus parameter types) to:
the `kotlin-shared` function, whether it is pure or in `KM`, and its expansion if it is an
inline function. Kotlin stdlib and allowed Java members share the table. The table is also the
definition of rule 13.3: a call is allowed if and only if it has an entry.

## 4. Decisions needed before implementation

**D1. The 7 files that use `java.util` — decided.** Model the documented, deterministic members
(`LinkedList`, `java.util.ArrayDeque`, `Queue`, `StringBuilder`, `Math.max`) and port only 014 and
029, which use `PriorityQueue`. Recorded as the revised SUBSET.md 13.3.

**D2. Hash iteration order — decided.** JVM order, computed from hash codes and table capacity
(SUBSET.md 13.6). `tests.json` expectations that depend on it come from the JVM reference run (§5).

**D3. Does `kotlin-shared` depend on arend-lib?** Arend's proof tactics (`rewrite`, `cases`,
`linarith`, `equation`) are implemented in arend-lib's Java extension and cannot be copied as
source. Recommended: depend on arend-lib for tactics and for the facts listed in §6.1; keep every
definition on the execution path (anything `run` evaluates) free of arend-lib, so tests normalise
fast and the trusted semantics is small. Note the local arend-lib is 1.12 and Arend is 1.13.

**D4. The remaining AREND_PLAN decisions** 2, 3 and 4 (catching `Error`, rule 13.7, the smaller
restrictions). The checker in M1 needs them fixed.

## 5. Tests and the JVM reference run

- **JVM runner (new, do first).** The samples have never been executed. A small harness compiles
  them with kotlinc and runs every `tests.json` case on the JVM. It validates the corpus,
  regenerates order-dependent expectations after D1/D2, and is the reference for differential
  testing of the backend from then on.
- **`Tests.ard` generator.** Type-directed encoders turn JSON into heap-building `KM` code from
  the Kotlin parameter types (`IntArray`, `Array<IntArray>`, `String`, `List<String>`). Six
  problems need a per-problem adapter: trees from level-order arrays (016–020; 017 also resolves
  `p`/`q` by value), the graph of 013, the `Codec` round trip of 018, and 025, whose result is
  the mutated input board. Adapters are declared in `meta.json`, not hard-coded in the backend.
- **Backend tests.** Golden `.ard` output per construct; one negative test per rejected construct
  asserting the diagnostic; the 30 samples end to end through `arend`.

## 6. `kotlin-shared`: what to prove

Layout follows AREND_PLAN §3 (`Kt/Int32.ard`, `Kt/Heap.ard`, …) with a `Kt/Spec/` tree for
proof-only modules. Facts are grouped by what they are for. Tier 0 makes the semantics
trustworthy, tier 1 is needed by any program proof, tier 2 serves particular problem families.

### 6.1 Reused from arend-lib (import, do not reprove)

| Need | arend-lib module |
|---|---|
| `Nat`/`Int` order and ring laws, `divModProp`, `mod<right`, `mod-unique` | `Arith.Nat`, `Arith.Int` |
| linear orders, lexicographic orders (termination measures, sorted output) | `Order.LinearOrder`, `Order.Lexicographical`, `Order.LexicographicalArray` |
| well-founded induction (`Acc`, `nat-acc`, `map-acc`) | `Logic.Accessible` |
| decidable equality (`DecSet`), Hedberg | `Set`, `Set.Hedberg` |
| `Bool`, `Maybe`, `Or`, `Fin` basics | `Data.Bool`, `Data.Maybe`, `Data.Or`, `Data.Fin`, `Arith.Fin` |
| arrays: permutations and sorting | `Data.Array`, `Data.Array.Perm`, `Data.Array.EPerm`, `Data.Array.Sort` |
| lists: `All`, `count`, `count_perm`, `InList`, `contains_InList`, `Sort`, sublists | `Data.List`, `Data.SubList` |
| tactics | `Paths.Meta`, `Meta`, `Algebra.Meta`, `Logic.Meta`, `Arith` `linarith` |

`Kt/Spec/Prelude.ard` re-exports exactly this subset under stable names, so program proofs import
one module and an arend-lib upgrade is absorbed in one place.

### 6.2 Tier 0: the semantics is well defined

1. **Fuel monotonicity** for every combinator (`bind`, `whileM`, `forRange`, `forEach*`,
   `tryCatch`) and, generated, for every translated function: a result other than `outOfFuel`
   is unchanged by more fuel.
2. **Determinism of results:** from 1, `Returns m h v h'` (∃ fuel, `m fuel h = ok v h'`) has at
   most one `(v, h')`. This is the relation all specifications are stated in.
3. **Heap well-formedness** `WF h`: every stored `Ref` is allocated and holds an object of the
   kind its static type promises; every heap operation and library function preserves it.
4. **No `unsupported` from tag checks:** under `WF`, `unwrap`, `fromVal` and object-kind checks
   never fail. Together with 3 this is type soundness for generated code.
5. **`Marshal` round trip** (`fromVal (toVal a) = just a`) for every instance.
6. **`KEq` lawfulness:** `eqb` reflects `=` for `Int32`, `Char16`, `Bool`, `KString`, `Maybe`,
   pairs and `Ref`.
7. **Monad laws** for `KM` and the computation rules of `bind`/`tryCatch` on each `Outcome`.

### 6.3 Tier 1: reasoning about any program

**Machine integers** (the facts every proof about a loop counter or a sum needs):

- `toInt` is injective with range [−2³¹, 2³¹); `toInt (lit k) = k` for `k` in range.
- No-overflow transfer: if `toInt a ⊕ toInt b` is in range then `toInt (a ⊕ b) = toInt a ⊕ toInt b`,
  for `+`, `-`, `*`, unary `-`, `inc`, `dec`. In general the two sides are congruent mod 2³².
- `Int32` is a commutative ring, so ring identities hold without range conditions.
- Comparison reflection: `a < b` computes `true` iff `toInt a < toInt b`; likewise `<=`, `==`.
- Division: for `b ≠ 0`, `a = (a / b) * b + a % b`, `|a % b| < |b|`, the remainder has the
  dividend's sign, and `/` is truncation of the integer quotient except for `MIN_VALUE / -1`.
- Bits: `x shl k` is `x * 2^k` when that is in range; `x shr k` is floor division by `2^k`;
  bit extensionality and `testBit` lemmas for `and`, `or`, `xor`, `inv`, including the idioms of
  025 (`(x shr k) and 1 == 1` iff bit `k` is set; `x or (1 shl k)` sets exactly bit `k`).
- `Char16`: `c - 'a'` lies in [0, 26) for lowercase `c`; `'0' + d` round trips for a digit `d`.
- `Float64`, exact subset: `toDouble` is exact, and `(a + b) / 2.0` is exact for `Int32` sums.

**Heap:**

- Trie laws: get after set (same key, other key), get on empty, set after set.
- Allocation: the new `Ref` is fresh and differs from every allocated one; allocation changes no
  existing object; `h ⊑ h'` (allocated objects stay allocated) is a preorder that every
  operation respects.
- Frame: an operation on `r` leaves every `r' ≠ r` unchanged. Packaged as a `Modifies S h h'`
  relation (reflexive, transitive, monotone in `S`), in the style of Dafny's `modifies`, with
  each library operation's footprint stated. No separation logic in v1.
- Arrays: `get`/`set` succeed exactly when the index is in bounds; `set` preserves length;
  `contents h r : Array A` as the abstract value; `IntArray(n) { f }` has contents `f` tabulated;
  the rows of `Array(n) { IntArray(m) }` are pairwise distinct.

**Control (a Hoare/weakest-precondition layer over `Returns`):**

- Rules for `pure`, `bind`, consequence, `if`, `&&`/`||`, calls, `throw`/`tryCatch`.
- `whileM` with an invariant and a well-founded variant: partial correctness, and termination
  as existence of sufficient fuel. This lemma is what turns "invariant + variant" into a
  statement about `run`.
- `forRange` with an invariant indexed by the counter, for `until`, `..` and `downTo`.
- `forEach*` with an invariant over the prefix already visited; if the body makes no structural
  change, the modification check never yields `unsupported`.
- `Comp` rules: what the loop establishes on `brk`, `cont` and `ret`.
- Recursion: a rule for proving a fuelled recursive function by induction on a measure.

**Collections, each against an abstract model** (`list`/`deque` ↦ `Array A`, `map` ↦ association
array with distinct keys in insertion order, `set` ↦ duplicate-free array):

- every operation's effect on the model (`add` appends, `removeAt` deletes at an index, `get`
  reads it, `size` is its length; deque operations at both ends);
- map laws: get after put (same/other key), `containsKey` iff the key is in the model, size after
  put/remove, `getOrDefault`; iteration visits the model in order;
- preservation of the distinct-keys invariant;
- exactly which operations throw, and when (`NoSuchElement` on empty, `IndexOutOfBounds`).

**Strings:** `length`/`get`/`substring` against array operations; `substring` and concatenation;
`toCharArray`/`String(chars)` round trip; `split sep (join sep xs) = xs` when no element contains
`sep`; `toInt (toString n) = n` (both needed for 018's deserialize ∘ serialize).

**Order and sorting:** `sort()` returns a sorted permutation of its input; `sortBy` is in
addition stable; `maxOf`/`minOf`/`coerceAtLeast` characterisations; `IntArray.max()` is a member
and an upper bound. Permutation facts come from `Data.Array.Perm` (§6.1).

### 6.4 Tier 2: specification vocabulary per problem family

These are definitions with their basic lemmas, added when a family is first verified:

| Family | Samples | Vocabulary |
|---|---|---|
| sums and products over index ranges (split, extensionality, monotonicity) | 004, 005, 007, 009, 030 | `Kt/Spec/BigOp.ard` |
| subsequences, increasing sequences, multiset counts, anagram classes | 001, 002, 003, 006, 021, 028, 029 | `Kt/Spec/Seq.ard` over `Data.SubList`, `count` |
| intervals | 026, 027 | `Kt/Spec/Interval.ard` |
| trees: an inductive tree, the predicate "`r` represents tree `t` in heap `h`" (which also rules out cycles and sharing), in-order traversal, the BST property | 016–020 | `Kt/Spec/Tree.ard` |
| graphs: paths, reachability, acyclicity, path weight, isomorphism of heap graphs | 011–015 | `Kt/Spec/Graph.ard` |
| grids and backtracking search (soundness and completeness of enumeration) | 012, 021–025 | `Kt/Spec/Grid.ard`, `Kt/Spec/Search.ard` |

## 7. Milestones

Each ends with a named set of samples passing their `Tests.ard`, and with the JVM runner agreeing.

| | Backend | Library | Samples passing |
|---|---|---|---|
| M0 | JVM runner; inventory tool listing every external symbol and IR node kind the corpus uses (this fixes the exact size of the model table); settle D1–D4, port/edit samples | — | all 30 on the JVM |
| M1 | SubsetChecker; KIR; expressions, `WHEN`, non-captured locals, `while`, `forRange`, arrays, direct calls, recursion; `Tests.ard` for array and scalar inputs | `Base`, `Int32`, `Char16`, `Outcome`, `Heap` (arrays), `Monad`, `Control`, `Run` | 004, 005, 006, 007, 009, 012, 030 |
| M2 | classes and fields, nullable types and coercions, strings, `Comp`, inline expansions, list loops, tree adapters | `Str`, `ArrayList`, instances, `sort` | 001, 008, 010, 016, 017, 019, 022, 024, 025 |
| M3 | lambda lifting and boxes, map/set loops, `sortBy`, deque, graph and `Codec` adapters | `LinkedMap`, `LinkedSet`, `ArrayDeque`, `box` | 002, 003, 011, 013, 014, 015, 018, 020, 021, 023, 026, 028, 029 |
| M4 | `Double` | `Float64` exact subset | 027 |
| M5 | — | tier 0 proofs (§6.2), generated fuel-monotonicity lemmas | all 30, plus the library's own proofs |
| M6 | — | tier 1 (§6.3); one end-to-end verified sample as a pilot (suggested: 004, then 016) | — |

The grouping of samples into M1–M4 is AREND_PLAN §5's, unchanged. Tier 0 comes after the samples
run because its statements depend on the final shape of the combinators.

## 8. Risks

- **Normalisation speed.** Tests are proved by evaluation. `Fin 2³²` arithmetic and trie-backed
  heaps should be measured in M1 on the largest test inputs before more is built on them.
- **Typed embedding friction.** Coercion insertion (§3.1) is the most error-prone part of
  lowering. If it proves too costly, the fallback is an untyped embedding over `Val`, which
  needs no coercions but makes specifications and proofs noticeably worse.
- **Compiler internals.** IR origins and node shapes in §1 are those of Kotlin 2.4.10 and can
  change. The golden tests of §5 are the tripwire.
- **Trust.** The translator and the model table are unverified. Differential testing against
  the JVM runner is the only check on them.

## 9. Next steps

Proposals for the translator and the proofs, after goal generation for loops and for tier 1 arrays
(kt2ard README, "Specifications").

1. **Match a smart cast once.** After a null check such as `if (node == null) return 0`, the
   translator casts `node` again at every use, and each cast is a step in the generated proofs.
   Have it match once on `node` after the null check and use the payload from then on.
2. **State passing, as Aeneas does.** Done for primitive arrays with one owner (kt2ard README,
   "State passing"), and for arrays of them, with an assumption about the input where one comes from
   outside: 008, 012 and 019 have no heap code, and are proved. Done also for lists, sets, maps and
   `StringBuilder` (kt2ard README, "Collections"). 003, 010, 018, 020, 021 and 022, which use them, are
   proved, with the lemmas of `Kt.CollectionLemmas`. Next: specifications for the other six (002 and 028 also need tree buckets in the model of hash tables), goals for loops over collections, and objects with `var` fields (024, 025). Tier 1 functions
   that fill their own arrays (004, 006, 007) could move to it too, which would replace the array
   models of `Kt.Models`, but their proofs are against today's goals.
3. **A Hoare/WP layer over `KM`.** Triples with exceptional postconditions, like seL4's `validE`
   or Lean's `Std.Do`, with specification lemmas for `arrGet`, `arrSet` and `alloc`, to extend the
   goal generator to tiers 1 and 2 in general (tier 1 arrays have goals today, through the array
   models of `Kt.Models`). Combined with a typed heap, or with the heap invariant of AREND_PLAN.md
   §3.8 proved once, it also discharges the `unsupported` branches of heap operations, which heap
   proofs handle one by one today.
4. **A decision procedure for `+Z` and `<=Z`.** A small one, for linear arithmetic over the
   specifications' integers. It would remove more proof lines than any change to the monad.
