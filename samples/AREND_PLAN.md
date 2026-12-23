# Arend boilerplate plan: a choice-free semantics for the Kotlin subset

Scope: the *target* subset of `SUBSET.md` (sections 1–13). This is a plan, not code. It lists the
Arend definitions that must exist before any program in `problems/` can be given a meaning and
have its `tests.json` checked inside Arend. Dependencies are the Arend Prelude plus two tiny
arend-lib modules, `Data.Bool` and `Data.Maybe` (§3.1).

## 1. What "choice-free" means here

1. **Total and computable.** Every Kotlin construct denotes an ordinary Arend `\func`, so
   `run p input` normalizes and a test case is proved by `idp`. Nothing on the execution path is
   a `\lemma`, `\sfunc`, `\Prop` field, truncation, or quotient type.
2. **No postulates.** No `\axiom`, no choice, no excluded middle: values are computed, never only
   shown to exist. This also rules out modelling maps or sets as quotient types. Iterating a
   quotient means picking a representative, which is exactly the choice we want to avoid.
3. **Every behaviour Kotlin/JVM leaves open gets an explicit treatment:**
   - **Fix:** the semantics pins the one behaviour Kotlin documents (e.g. left-to-right
     evaluation, 32-bit wraparound).
   - **Restrict:** a subset rule makes the behaviour unreachable. The translator checks it
     statically, or the semantics returns an explicit `unsupported` outcome that a verified
     program must be shown never to reach.
   - **Parameterize:** the behaviour becomes a field of an implementation record, and theorems
     quantify over all implementations. With the restrictions recommended below, nothing needs
     this yet (§2.3).

   No definition makes an arbitrary internal pick.

Resource exhaustion (stack overflow, out of memory) is outside the model: the semantics assumes
unbounded stack and heap. §2.1 explains why this loses no determinism.

## 2. Choice points and their treatment

### 2.1 Already removed by the SUBSET.md section 13 rules

| Rule | What it removes on the Arend side |
|---|---|
| 13.1 final classes | No dynamic dispatch, so every call is a direct call to one Arend function, with no vtables. No user `equals`/`hashCode` overrides either, so equality is always data-class structural or identity. |
| 13.2 sealed + data with `val`s | These map 1:1 onto Arend `\data`. They are values, not heap objects: there is no identity (no `===` in the subset), equality is decidable equality on the `\data`, and `when` with `is` branches is pattern matching. |
| 13.3 modelled Java members, checked platform types | Only Java members with a model can be called, and every platform-typed value passes a null check, so nullability is known wherever a value is used. `NullPointerException` comes only from `!!` and those checks. `PriorityQueue`, whose behaviour is implementation-defined, is excluded. |
| 13.3 no `lateinit` | There is no "uninitialized" heap state: objects are complete when allocated. One init-order case remains, §2.2 #7. |
| 13.4 no catching `Throwable` | The program can never catch, and so never observe, `StackOverflowError` or `OutOfMemoryError`. The semantics can assume unbounded resources and needs no outcome for those aborts. **This only holds if catching `Error` and its subclasses is banned too** (13.4's open point). Otherwise stack depth becomes observable and needs a parameter. |
| 13.5 single-threaded | No scheduler, so the monad is a plain state-and-exception monad. When threads arrive, the scheduler will be the first "Parameterize" field. |

### 2.2 Remaining choice points

| # | Behaviour Kotlin/JVM leaves open | Corpus | Treatment |
|---|---|---|---|
| 1 | Iteration order of `hashMapOf`, `HashMap()`, `HashSet()` | 002, 021, 028, 029 | **Fix** (rule 13.6, decided): the order of OpenJDK's `java.util.HashMap`, computed from JVM hash codes, table capacity, per-bucket insertion order and the red-black trees of full buckets. **Restrict** the two cases that order cannot be computed for: trees with equal hash codes of keys that are not `Comparable`, and identity-hashed keys (iteration only; lookups are fine). This supersedes the earlier proposal to require `mutableMapOf` in the four files, and the oracle of §2.3. |
| 2 | Structural modification of a collection while iterating it (the JDK documents its fail-fast check as "best effort") | none. 021 updates values of existing keys while iterating `keys`, which is not structural. | **Restrict**, dynamically: collections carry a modification counter, and an iterator step after a structural change returns `unsupported`. |
| 3 | Identity hash codes; the default `toString()` of arrays and non-data objects (`[I@1b6d3586`); data-class `toString` over such fields | none | **Restrict**: `hashCode()`/`toString()` on identity objects is outside the subset. |
| 4 | Exception message text and stack traces (both vary by JDK version) | none | **Fix by abstraction**: an exception is only its class. `message`, `stackTrace`, and `toString()` on exceptions are outside the subset. |
| 5 | Which selector/comparator calls `sortBy` makes (TimSort internals) | 026 | **Fix** the result as the stable sort Kotlin documents. **Restrict** selectors to be read-only (static check), and return `unsupported` if any key evaluation throws. `IntArray.sort()` has a unique result, so it is a plain Fix. |
| 6 | Floating point: non-strict FP before JDK 17, NaN payloads, `Double.toString` (its output changed in JDK 19) | 027 | **Fix** strict IEEE 754 binary64 as on JDK ≥ 17, with a canonical NaN. **Restrict** `Double.toString`. |
| 7 | Reading a property before its initializer has run: the JVM shows `0`/`null`, even for non-null types | none. There are no `init` blocks, and field initializers are constants. | **Restrict** (proposed rule 13.7): initializers and `init` blocks may not read later-declared properties or call member functions. |
| 8 | Evaluation order | 027 (`nums1[i1++]`, `Array(n) { getNext() }`), 004 (`res[i] *= …`) | **Fix**: left to right, as the Kotlin spec says. `Array(n) { init }` calls `init` for indices 0..n-1 in order, as documented. The library offers only sequencing combinators, so the translator cannot reorder anything. |
| 9 | Integer overflow, division, shifts, `Char` arithmetic | 002 (`c - 'a'`), 025 (`shl`, `'0' + value`) | **Fix** per the Kotlin docs: two's-complement wraparound; `/` truncates toward zero; `%` takes the dividend's sign; `Int.MIN_VALUE / -1 == Int.MIN_VALUE`; shift counts use only their low 5 bits; `Char ± Int` wraps modulo 2^16; division by zero throws `ArithmeticException`. |
| 10 | Allocation addresses | 013 (identity-keyed `HashMap<Node, Node>`) | **Fix**: addresses come from a counter. Only their distinctness is observable. |
| 11 | `split` | 018 | **Fix** Kotlin's semantics (literal delimiter, trailing empty strings kept), not Java's regex-based `String.split`. |

### 2.3 Not chosen: an order oracle

Kept for the record; rule 13.6 fixes the JVM order instead. If unordered iteration had to stay unspecified, add a `\class KImpl` with an `order` field, and
state every theorem as `∀ (impl : KImpl)`. Tests then run with one concrete instance.

There is an Arend-specific trap here. The oracle must **not** be typed
`\Pi {K : \Type} -> Log K -> Array K`. Under univalence, such a function commutes with every
bijection of `K`, so it can depend only on positions in the log, never on key values. The JDK's
hash-based order is therefore not an instance, and theorems proved `∀ impl` would be unsound for
the JVM. For example, it would be provable that maps built by inserting `1, 2` and `2, 1` iterate
in mirrored orders, while the JDK iterates both as `1, 2`.

The oracle must instead receive key equality and hash codes as arguments:
`order {K} (eq : K -> K -> Bool) (hash : K -> Int32) (log : Log K) : Array K`. `KImpl` also needs
an `identityHash : Ref -> Int32` field, and a data-class hash, because Kotlin doesn't specify the
generated `hashCode`. Every theorem then carries a `∀ impl`. That cost is why §2.2 recommends the
restriction instead.

## 3. Library layout and contents

**Embedding: shallow and monadic.** The translator emits one Arend `\func` per Kotlin function. A
deep embedding (a Kotlin AST plus an interpreter written in Arend) would allow theorems about all
programs, such as determinism or type soundness, but costs roughly 2–3× the boilerplate and
evaluates more slowly. Everything below would be reused unchanged by a later deep embedding,
because its interpreter would target the same monad.

```
arend/                          Arend library; arend.yaml pins the Arend version
  src/Kt/
    Base.ard                    Bool/Maybe imports, Nat-keyed trie, KEq class
    Int32.ard  Char16.ard  Str.ard  Float64.ard
    Exn.ard  Outcome.ard  Heap.ard  Monad.ard  Control.ard
    Arrays.ard  Coll/ArrayList.ard  Coll/ArrayDeque.ard  Coll/LinkedMap.ard  Coll/LinkedSet.ard
    Stdlib.ard  Marshal.ard  Run.ard
  samples/pNNN_slug/Solution.ard  Tests.ard        generated, see §4
```

### 3.1 Base

- **Sequences:** use Prelude `Array`. It has `nil`/`::` and `!!`, so it works both as a list and
  as an indexable function.
  - Not arend-lib `Data.List`: it imports `Algebra`, `Order`, `Set` and more, far beyond "basic
    data structures".
  - Not `Data.String` either: it is a UTF-8 byte string, while Kotlin strings are UTF-16.
- **From arend-lib:** `Data.Bool`, and `Data.Maybe` (whose `Maybe` models `T?`). Both are a few
  lines and could be copied in to make the library dependency-free.
- **`\class KEq (A) | eqb : A -> A -> Bool`**, plus a `\property` that `eqb` reflects `=`.
  Kotlin's `==` must compute, and a path type does not.
- **`Trie A`:** a persistent map from `Nat` keys, branching on the key's bits. It backs the heap
  and all array/collection contents, so a read or update costs O(log n) normalization steps.
  Repeatedly rebuilding an `Array`'s `at` function would instead cost O(number of updates).

### 3.2 Primitive values

- **`Int32 = Fin 4294967296`.** The Prelude types `x Nat.mod (suc n)` as `Fin (suc n)` and
  computes it natively, so the bound lives in the type at no cost.
  - Signed view `toInt : Int32 -> Int`; literal embedding `lit : Int -> Int32` for the
    translator.
  - `+ - *` wrap. `/` and `%` are signed and throw `ArithmeticException` on zero.
  - Unary `-`; comparisons via the signed view; `shl shr ushr and or xor inv`;
    `MIN_VALUE`/`MAX_VALUE`.
- **`Char16 = Fin 65536`.** `Char - Char : Int32`, `Char ± Int32 : Char16`, comparisons, `code`,
  char ranges.
- **`Boolean` = `Bool`.** `&&` and `||` short-circuit and their right operand may have effects,
  so they are monadic combinators in `Control`.
- **`KString` = `Array Char16`, as a value:** immutable, with structural `==`. Identity is not
  observable without `===`. Operations:
  - `length`, `get`, and `substring` (all throw `StringIndexOutOfBoundsException` out of bounds);
  - `split` (§2.2 #11);
  - `toCharArray` and `String(CharArray)` (copying to and from the heap);
  - `joinToString` (default separator `", "`) and `Int.toString`;
  - `String.toInt()`: optional sign, decimal digits, range check, `NumberFormatException`;
  - a literal helper for the translator.
- **`Float64` (phase P4).**
  - First version: dyadic rationals within the binary64 range. `Int32.toDouble` is exact, and
    `+ - * /` return `unsupported` whenever the result is not exactly representable. That is
    enough for 027, because `(a + b) / 2.0` for a 32-bit `a + b` is always exact.
  - Full binary64 later: round-half-even, ±0, ±∞, a canonical NaN, and the difference between
    IEEE `==` and data-class `equals` (which uses `Double.compare`).

### 3.3 Exceptions and outcomes

- **`\data ExnClass`:** a closed enumeration of the stdlib exceptions the subset can raise.
  - Members: `Arithmetic`; `IndexOutOfBounds`, with `ArrayIndexOutOfBounds` and
    `StringIndexOutOfBounds` below it; `NullPointer`; `NoSuchElement`; `NumberFormat`;
    `IllegalArgument`; `IllegalState`; `NegativeArraySize`.
  - `isSubclass : ExnClass -> ExnClass -> Bool` matches `catch` clauses. `RuntimeException` and
    `Exception` are valid catch targets but are never thrown directly.
  - The enumeration can stay closed because under 13.1 a user class cannot extend the open
    `Exception`, so user code can only throw stdlib exceptions. `Error` classes are not in the
    enumeration at all (§2.1).
- **`\data Outcome (A) | ok A Heap | thrown ExnClass Heap | unsupported Reason | outOfFuel`.**
  - `thrown` keeps the heap because `catch` resumes execution with it.
  - `Reason` says which restriction was hit, for test diagnostics.
  - `outOfFuel` is an artifact of the encoding, not a Kotlin behaviour (§3.5).

### 3.4 Heap and values

- **`Ref = Nat`,** allocated from a counter (§2.2 #10).
- **Values:** `\data Val | vInt Int32 | vChar Char16 | vBool Bool | vStr KString | vDouble Float64 | vNull | vRef Ref | vPair Val Val | vData D`.
  - `D` holds the program's own sealed/data types and is a parameter of the library (§4).
  - Strings, pairs, and data values are stored as values, not objects. That is sound because
    `===` and identity hashes are outside the subset.
  - A data value with an array field holds a `vRef`, so its generated `equals` compares that
    array by identity, which is exactly what the JVM does.
- **Objects:** `\data Obj | arr ArrKind Nat (Trie Val) | inst ClassId (Trie Val) | list … | deque … | map … | set … | box Val`.
  `box` holds a local `var` captured by a local function (021, 023, 027), which mirrors the
  compiler's own `Ref.IntRef`.
- **`Heap = \Sigma (next : Nat) (Trie Obj)`.** Operations:
  - `alloc`; field get/set;
  - array get/set with bounds checks;
  - `IntArray(n)`, `CharArray(n)`, `BooleanArray(n)` with default contents;
  - `Array(n) { init }`, calling `init` in index order.
- **`\class Marshal (A) | toVal : A -> Val | fromVal : Val -> Maybe A`,** with a round-trip
  property. Translated code works with typed Arend values, while the heap stores `Val`. A failing
  `fromVal` yields `unsupported`. That case is unreachable for well-typed translations, and the
  heap invariant in §3.8 is what proves it.

### 3.5 Monad and control flow

- **`KM A = Heap -> Outcome A`,** with `pure`, `bind`, `throw`, and `tryCatch`. Add `finally`
  once a program needs it; the corpus has no `try` at all.
- **Fuel:**
  - Every translated function takes an explicit first parameter `(fuel : Nat)`.
  - It eliminates fuel at the top level (`| 0 => outOfFuel | suc n => …`), because Arend's
    termination checker only counts top-level `\elim`.
  - It passes `n` to every callee.
  - Loops are `whileM`/`forRange` helpers that recurse on the same fuel, so fuel bounds both call
    depth and the iterations of each loop.
- **`\data Comp (A R) | normal A | ret R | brk | cont`** models abrupt completion inside a
  function body. A non-local `return` from an inlined lambda (013's `?.let { return it }`) becomes
  an ordinary `ret`.
- **Combinators:**
  - `seq`, `ifM`, `andM`/`orM` (short-circuit), `whileM`;
  - `forRange` (`until`, `downTo`, `..`, `indices`);
  - `forEachArray`/`forEachList`/`forEachMap`: live iteration with the modification-counter
    check of §2.2 #2;
  - `notNull` for `!!`, throwing `NullPointerException`.

### 3.6 Collections and stdlib

- **`ArrayList` / `MutableList`:**
  - `add`; `get`/`set` (throwing `IndexOutOfBounds`); `removeAt` (shifts elements); `size`;
    `isEmpty`;
  - copy constructor; `toList`, `toMutableList`, `toIntArray`, `toTypedArray`.
- **Kotlin `ArrayDeque`:**
  - `addFirst`/`addLast`, `removeFirst`/`removeLast`, and `first()`/`last()`, which throw
    `NoSuchElement` when empty; `size`; `isEmpty`.
  - `java.util.LinkedList`, `java.util.ArrayDeque` and `Queue` (SUBSET.md 13.3) share this model.
  - There is deliberately no priority queue, because the Kotlin stdlib has none.
- **`LinkedMap` / `LinkedSet`:** insertion-ordered maps and sets, keyed through `KEq` and carrying
  a modification counter.
  - `HashMap`/`HashSet` store the same entries plus each key's JVM hash code and the table capacity;
    iteration sorts the entries stably by bucket index, and those of a bucket that is or was a tree by the order
    the tree gave them (rule 13.6).
  - Operations: `get`, `set`, `getOrDefault`, `containsKey`/`contains`, `remove`, and iteration
    over `keys`, `values`, and entries.
- **`Stdlib`:**
  - `maxOf`/`minOf` (2 and 3 arguments), `kotlin.math.max`, `coerceAtLeast`, `lastIndex`;
  - `IntArray.max()` and `first()`, both throwing `NoSuchElement` on an empty array;
  - `sort()`, and `sortBy`: a stable merge sort whose read-only key function is evaluated in
    index order (§2.2 #5).
- **Not in the library:** `filter`, `map`, `all`, `forEach`, `also`, `let`, `apply`,
  `IntArray(n) {…}`, `MutableList(n) {…}`. These are all `inline` in Kotlin, so the translator
  expands them into loops and `\let`s and no closures are needed.

### 3.7 Running programs and tests

- **`run (fuel : Nat) (p : Nat -> KM A) : Outcome A`,** starting from the empty heap.
- **`Marshal.ard`** turns `tests.json` inputs into heap structures and reads results back into
  plain Arend values. It is written once per encoding, not once per problem:
  - `int[]` and `int[][]`, strings, and `List<String>`.
  - Char grids in two encodings: 012 gives one string per row, while 025 gives one
    single-character string per cell. Either write both decoders or normalize the JSON first.
  - LeetCode level-order arrays into `TreeNode` objects (016–020). 017 also passes `p` and `q` as
    node values, which must be resolved to node references, and expects a node's value back.
  - Adjacency lists into `Node` graphs (013), and back into adjacency lists for comparison.
- **Generated tests** look like
  `\func t_example_1 : run 100000 (threeSum input) = ok expected => idp`. 002 marks its tests
  `"comparison": "unordered"`, so its results are put into a canonical order before comparing,
  still with `idp`.

### 3.8 Minimum proof boilerplate

These are not proofs about programs, only what the semantics needs to be usable:

- **Fuel monotonicity.** If fuel `n` gives a result other than `outOfFuel`, every `m ≥ n` gives
  the same result. This makes "the" meaning of a program well defined without picking a fuel
  amount, so it is itself a choice-freeness property. It needs one lemma per combinator, plus one
  per translated function, which the translator generates.
- **Heap invariant.** Every `vRef` points to an allocated object of the kind its static type
  promises, and every heap operation preserves this. It discharges the `unsupported` branches of
  the tag checks in §3.4.
- **Determinism needs no proof:** the semantics is a function.

## 4. What is written once and what is generated

| Written once (the library) | Generated for each program |
|---|---|
| everything in §3 | `ClassId` and the field layout of each class |
| | the type `D`: the program's sealed/data types as `\data`, with `KEq` and `Marshal` instances |
| | one `\func` per Kotlin function: fuel parameter, monadic code, local functions lambda-lifted |
| | one fuel-monotonicity lemma per function |
| | `Tests.ard`, from `tests.json` |

## 5. Phases, mapped to the corpus

| Phase | Adds | Problems that become runnable |
|---|---|---|
| P1 | `Base`, `Int32`, `Char16`, `Outcome`, `Heap` (arrays), `Monad`/`Control`, `Run`, array marshalling | 004, 005, 006, 007, 009, 012, 030 |
| P2 | `Str`, `ArrayList`, class instances and tree marshalling, `sort` | 001, 008, 010, 016, 017, 019, 022, 024, 025 |
| P3 | `LinkedMap`/`LinkedSet`, `ArrayDeque`, `sortBy`, `box`, graph marshalling. Needs the 014 and 029 ports first (SUBSET.md 13.3). | 002, 003, 011, 013, 014, 015, 018, 020, 021, 023, 026, 028, 029 |
| P4 | `Float64`, exact subset | 027 |
| P5 | sealed/data types end to end | none: the corpus doesn't use sealed/data types, so this phase needs new samples (e.g. an expression evaluator or an immutable tree) |

## 6. Risks

- **Evaluation speed.** Tests are checked by normalization, so the larger test inputs may be
  slow. Mitigations: tries instead of `at`-closures, `\eval`, profiling with
  `arend --show-times`, and trimming test sizes if needed.
- **Trust in the translator.** In a shallow embedding, translation correctness is outside Arend.
  Mitigation: differential testing, running each `tests.json` both on the JVM and in Arend and
  comparing results. A later deep embedding removes most of this trust.
- **Oracle soundness** (only if §2.3 is chosen): the univalence trap described there.
- **Arend version.** The installed Prelude contains experimental directed-type definitions
  (`\Cat`, `DI`, `DPath`). The library should use only the stable core (`Nat`, `Int`, `Fin`,
  `Array`, `Path`) and pin the Arend version in `arend.yaml`.

## 7. Decisions needed

1. ~~Unordered hash iteration~~ — decided: JVM order (SUBSET.md 13.6).
2. **Extend 13.4 to ban catching `Error` and its subclasses.** Recommended: yes. Without it, the
   semantics needs a stack-depth parameter.
3. **Add rule 13.7** (no reads of uninitialized properties during construction). Recommended:
   yes; the corpus already complies.
4. **Record the smaller restrictions from §2.2 in SUBSET.md:** #3 (identity `toString`/`hashCode`),
   #4 (exception messages), the read-only selectors of #5, and #6 (`Double.toString`).
5. **Shallow or deep embedding.** Recommended: shallow for now (§3).
6. ~~Port the 7 `java.util` files~~ — decided: model the documented members, port only 014 and 029 (SUBSET.md 13.3).
