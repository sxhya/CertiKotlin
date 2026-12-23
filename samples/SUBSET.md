# Kotlin language subset used by samples/problems

Sections 1–12 catalogue every language construct and standard-library / Java-interop API actually
invoked across the 30 `Solution.kt` files in `problems/`: an inventory of what a checker *must*
support to parse and give semantics to this corpus. Section 13 adds design rules for the *target*
subset. These rules go beyond the corpus: they allow some constructs it doesn't use and forbid some
it does. Where the two conflict, section 13 wins, and it lists the corpus files that break it.
Representative file references are given throughout; most constructs recur in many more files than
the ones cited.

## 1. Declarations

- **Packages & imports**: every file starts with `package problems.pNNN_slug`. Imports are a mix of
  Kotlin stdlib functions (`import kotlin.math.max`, `003`, `030`) and Java collection classes
  (`import java.util.LinkedList`, `import java.util.PriorityQueue`, `import java.util.ArrayDeque`;
  `015`, `014`, `020`, `021`, `026`, `029`).
- **Classes with a primary constructor + body properties**: `013`'s `class Node(var `val`: Int) { var
  neighbors: ArrayList<Node?> = ArrayList() }`. Constructor parameter promoted to a mutable property
  (`var`), plus a further mutable property declared in the class body with a default initializer.
  LeetCode declares `TreeNode` (`016`–`020`) the same way, with `var left`/`var right`; the corpus
  declares it as `class TreeNode(val `val`: Int, val left: TreeNode?, val right: TreeNode?)`, a value
  class (13.7), since none of these solutions changes a node after building it.
- **Backtick-escaped identifiers**: the property name `` `val` `` (a reserved keyword) is used
  throughout the tree/graph node classes, e.g. `node.`val`` (`016`, `017`, `019`).
- **Member functions, `private` visibility, helper/overload methods**: nearly every solution splits
  into a public entry point plus one or more `private fun` helpers (`009 robRange`, `012 dfs`, `024
  dfs`, `025 backtrack`/`hasBit`). `018` declares two public-looking recursive helpers both named
  `serialize` (and two named `deserialize`) with different signatures — ordinary overload
  resolution by parameter list, not polymorphism.
- **Private instance fields for shared mutable state**: `024` (`rows`, `cols`) and `025`
  (`emptyCells`, `rows`, `cols`, `boxes`) hold solver state on the `Solution` instance instead of
  threading it through parameters.
- **Local (nested) functions with closures**: `021`'s `fun backtrack()` and `023`'s `fun
  backtrack(row: Int)` are declared inside the outer function and mutate variables captured from the
  enclosing scope (`count`, `permut`, `res`; `cols`, `posDiag`, `negDiag`, `board`). `027` declares a
  local `fun getNext() = when { ... }` that mutates captured indices `i1`, `i2` as a side effect of
  being called from an array-initializer lambda.
- **Single-expression function bodies** (`fun f(...): T = expr`): `025`'s `private fun hasBit(x:
  Int, k: Int): Boolean = (x shr k) and 1 == 1` and `027`'s `getNext()`.
- **Functions with inferred `Unit` return / no return type**: `025`'s `fun solveSudoku(board:
  Array<CharArray>)` performs only side effects and has no explicit return type or `return`
  statement.
- No default parameter values, no named arguments at call sites, no user-defined vararg parameters,
  no generic classes/functions, no `data class`, `sealed class`/`interface`, `enum class`, `object`
  declarations/expressions, `companion object`, extension functions, operator-function
  declarations, `inner` classes, or delegation (`by`) appear anywhere in the corpus.

## 2. Types

- Primitives: `Int`, `Boolean`, `Char`, `Double`; boxed-by-necessity generic use of `Int` inside
  collections.
- `String`, with indexing, `.length`, and standard operations (section 8).
- Nullable types (`T?`) are pervasive on tree/graph node fields and on parameters that may be absent
  (`TreeNode?`, `Node?`, `Int?` in `016`'s bound parameters).
- Arrays: both boxed `Array<T>` (`Array<CharArray>`, `Array<IntArray>`, `Array<String>`) and the
  specialized primitive array types `IntArray`, `CharArray`, and `BooleanArray` (`010`);
  `DoubleArray` and the other primitive array types are not used. 2D arrays appear as `Array<IntArray>` /
  `Array<CharArray>` (board/grid problems: `012`, `024`, `025`, `026`) and as a nested builder,
  `Array(n) { IntArray(m) { ... } }` (`008`).
- Collections: `List`/`MutableList`, `Map`/`MutableMap`, `Set`/`MutableSet`, their `Hash*`
  implementations (`HashMap`, `HashSet`), and `Pair`.
- Java interop types used directly as declared types: `java.util.LinkedList`,
  `java.util.ArrayDeque`, `java.util.PriorityQueue`, and the interface type `java.util.Queue`
  (`018`: `val queue: Queue<String> = LinkedList(...)`).
- Type inference (`val`/`var` without an explicit type) is the default everywhere; explicit type
  annotations appear mainly on fields/parameters and when the declared type is a supertype of the
  initializer's type (the `Queue<String>` case above).

## 3. Control flow

- **`if`/`else`**: both as a statement (side-effecting branches, `005`) and as an expression whose
  value is used directly (`008`'s `cache[i][j] = if (...) ... else ...`, `007`'s `return if (...) -1
  else dp[amount]`).
- **`when`**: always subject-less, used as a multi-way `if`-replacement with a final `else` branch
  (`001`), or as the body of an expression function (`027`). No sealed-class exhaustiveness checking
  is exercised anywhere in the corpus; section 13.2 adds it to the target subset.
- **Loops**: `for` over integer ranges (`0 until n`, `n - 1 downTo 0`, closed range `0..n`, char
  range `'a'..'z'`), `for` over arrays/collections (`for (s in strs)`, `for (c in s)`), `for` over
  `.indices`, and destructuring `for` over pairs/map entries (section 6). Plain `while` and `while
  (true)` with an internal `return` as the only exit (`020`).
- **`continue`** (unlabeled, inside both `for` and `while`; `001`, `003`). **`break`** (unlabeled,
  `024`). No labeled loops, labeled `break`/`continue`, or labeled `return` appear.
- **Recursion**: roughly half the solutions recurse (tree problems `016`–`020`, graph DFS `012`,
  `013`, backtracking `022`–`025`, closure-based backtracking `021`, `023`); the other half is
  purely iterative with explicit stacks/queues/DP arrays. No `tailrec`.
- **No exception handling**: no `try`/`catch`/`finally`, `throw`, or custom exception types anywhere
  in the corpus (section 13.4 allows them in the target subset, with limits).

## 4. Null safety

- Nullable types `T?`, the safe-call operator `?.` (`013`'s `visited[oldNode]?.let { return it }`,
  `017`'s `root.`val` == p?.`val``), the Elvis operator `?:` (`017`'s `return left ?: right`), and
  the non-null assertion `!!` (`011`, `021`: `preReq[it]!!`, `count[n]!!`).
- **Smart casts** after a guard clause are the dominant null-handling idiom: `if (node == null)
  return ...` followed by unguarded use of `node` as non-null (`016`, `017`, `019`, `012`'s grid
  bounds check is the non-nullable analogue of the same pattern).

## 5. Operators

- Arithmetic (`+ - * / %`), comparison, logical `&&`/`||`/`!`.
- Compound assignment (`+= *= -=`) and both prefix/postfix increment/decrement, including inside an
  expression position: `nums1[i1++]` (`027`), `if (--remaining == 0)` (`020`).
- Ranges and range-based infix functions: `..`, `until`, `downTo`, plus membership `in`/`!in` (`023`:
  `col in cols`).
- Indexed access via `[]` (operator `get`/`set`) on arrays, `IntArray`, `CharArray`, and `MutableMap`.
- Kotlin's **named infix bitwise functions** instead of symbolic operators: `shl`, `shr`, `or`
  (`025`'s bitmask Sudoku solver: `rows[r] = rows[r] or (1 shl value)`).
- `Char`-`Int` arithmetic producing a `Char` (`025`: `('0' + value)`) and `Char`-`Char` arithmetic
  producing an `Int` (`002`: `c - 'a'`).

## 6. Functional / lambda features

- Trailing-lambda syntax is the default calling convention for every higher-order stdlib function
  used (`.also { }`, `.forEach { }`, `IntArray(n) { 1 }`).
- Implicit single-parameter name `it` (pervasive) vs. an explicit multi-parameter lambda (`014`'s
  comparator `{ edge1, edge2 -> edge1[1] - edge2[1] }`, the only one in the corpus).
- Lambda passed where a Java functional interface is expected, resolved via **SAM conversion**:
  `PriorityQueue<IntArray> { a, b -> ... }` is a `Comparator<IntArray>` (`014`); `compareBy { -it }`
  builds a `Comparator<Int>` that is then passed to the `PriorityQueue` constructor (`029`).
- Scope functions: `.also { }` (`002`), `.let { }` with a non-local `return` from inside the lambda
  (`013`), `.apply { }` with an implicit `this` receiver (`010`). `run` and `with` are not used.
- No user-declared function types, function-typed parameters, or `::` function/method references
  anywhere — only stdlib higher-order functions are consumed, never produced.

## 7. Destructuring declarations

- `Pair` destructuring in a `for` loop: `for ((adjNode, adjWeight) in adjList[node])` (`014`).
- `Map.Entry` destructuring in a `for` loop: `for ((n, c) in count)` (`028`).
- Array destructuring via the stdlib's synthetic `component1()`..`component5()` on arrays:
  `val (source, target, weight) = time` where `time: IntArray` (`014`).

## 8. Collections & stdlib APIs exercised

- Builders: `arrayListOf`, `hashMapOf`, `mutableListOf`, `mutableSetOf`, `mutableMapOf`,
  `intArrayOf`, `arrayOf`-equivalents via the `Array(n) { ... }` / `IntArray(n) { ... }` /
  `BooleanArray(n)` sized-constructor-with-initializer-lambda form, including nested builders
  (`MutableList<MutableList<Int>>(n) { mutableListOf() }`, `028`).
- Queries: `isEmpty()`/`isNotEmpty()`, `contains`, `getOrDefault`, `.indices`, `.lastIndex`, `.size`,
  `.first()` (on arrays, as a selector in `026`'s `sortBy { it.first() }`).
- Mutation: `add`, `addLast`/`removeLast` (`021`, via `java.util.LinkedList`'s `Deque` methods),
  `removeAt`, `remove`.
- Sorting/selection: `sort()` (in-place, `001`), `sortBy { }` (`026`), `maxOf`/`minOf` (2- and 3-arg
  forms, `008`), `.max()` as an array-aggregate call (`006`), `coerceAtLeast` (`030`).
- Conversions: `toList()`, `toMutableList()`, `toMutableSet()`, `toTypedArray()`, `toIntArray()`,
  `toCharArray()`, `joinToString()`.
- **Java-getter-as-Kotlin-property interop**: `list.last` on a `java.util.LinkedList<IntArray>`
  resolves to Java's `getLast()` through Kotlin's synthetic-property convention, then `[1]` indexes
  into the returned `IntArray` (`026`). The same file also calls `Math.max` directly (Java static
  method) rather than Kotlin's `maxOf`, so both styles coexist even within one file.

## 9. String APIs exercised

`.length`, indexing (`s[i]`), `.substring(i, j)`, `.split(",")`, `.toCharArray()`, the `String(chars:
CharArray)` constructor, and structural equality `==`. **No string templates/interpolation
(`"$x"`/`"${...}"`) appear anywhere in the corpus** — every string is built by concatenation,
`StringBuilder`, or `joinToString`, despite interpolation being one of Kotlin's most idiomatic
features; this looks like an artifact of the sources being close ports of Java-style LeetCode
solutions rather than a deliberate omission.

## 10. Java interop surface

Beyond the getter-as-property and SAM-conversion points above, the corpus directly imports and calls
methods on `java.util.LinkedList` (`add`, `poll`, `addLast`, `removeLast`, used both as a `List` and
as a `Deque`/`Queue`), `java.util.ArrayDeque` (`push`, `pop`, used as a stack — note this is the
*Java* `ArrayDeque`, explicitly imported, shadowing `kotlin.collections.ArrayDeque`), and
`java.util.PriorityQueue` (`add`, `poll`, constructor overloads taking a `Comparator`). Section
13.3 admits the documented, deterministic members among these and excludes `PriorityQueue`.

## 11. Comments

Single-line `//` comments (source attribution headers added during corpus assembly, and a handful of
inline rationale comments, e.g. `019`'s "A negative contribution ... is never worth taking"). One
recurring KDoc-style `/** ... */` block is boilerplate copied from LeetCode itself, documenting the
`TreeNode` shape — it is prose, not a real KDoc tag (`@param`, `@return`, etc. are never used).

## 12. Notably absent

To be explicit about the boundary: this corpus never uses — `data class`, `sealed class`/`sealed
interface`, `enum class`, `object` declarations/expressions, `companion object`, user-defined
extension functions, user-defined `operator fun` or `infix fun`, user-defined generic classes/type
parameters or variance (`in`/`out`), default or named arguments, user-defined `vararg` parameters,
string templates, `try`/`catch`/`finally`/`throw`, labeled loops/`break`/`continue`/`return`,
`tailrec`, `inline`/`reified`, delegation (`by`), lambdas with receivers declared by the user,
coroutines/`suspend`, or annotations. A checker that covers everything in sections 1–11 but none of
this section would cover 100% of the current corpus. Section 13 adds `sealed` types, `data class`,
`throw`, and `try`/`catch` of specific exception types to the target subset.

## 13. Target-subset rules beyond the corpus

These are design decisions, not observations about the corpus. For each rule this section gives
how it is read here, whether the corpus already follows it, and what the rule implies.

### 13.1 Final classes

Every user-declared class is final. That means no `open` or `abstract` classes and no ordinary
(non-sealed) `interface`s, so user types can only subtype each other inside a sealed hierarchy
(13.2). Sealed classes are implicitly abstract and are the only exception.

**Corpus: follows it.** The only user classes are `Solution`, `Codec` (`018`), `TreeNode`
(`016`–`020`) and `Node` (`013`). All are final, and no file uses `open`, `abstract`, `interface`, or
`override`.

### 13.2 Sealed and data types with `val`s

Added to the subset (the corpus uses neither):

- `sealed class` / `sealed interface` hierarchies whose leaves are `data class`es.
- `data class`es whose properties are all `val`, both in the primary constructor and in the body.

Constructs that come with them:

- `when` with a subject over a sealed type, using `is` branches and checked for exhaustiveness so
  that no `else` branch is needed. The corpus never does this (section 3).
- `is` / `!is` type tests and smart casts on the tested value. A smart cast needs a stable value, so
  making properties `val` is what lets `if (t.left is Leaf) t.left.value` type-check.
- The compiler-generated `equals`/`hashCode`/`toString`/`copy`/`componentN`. `componentN` adds
  data-class destructuring (`val (l, r) = node`) to the forms in section 7. Since properties are
  `val`, `copy` is the only way to "update" a value.

Caveats:

- `val` makes the reference immutable, not the object it points to. In `data class Board(val
  cells: IntArray)` the cells can still be mutated, and the generated `equals`/`hashCode` compare
  array properties by identity, not content. A checker should either forbid array and
  mutable-collection properties in data types or model both effects.
- The LeetCode node classes are ordinary final classes, not data types. `013`'s `Node` keeps its
  `var` fields; `TreeNode` has `val` fields and is a value class (13.7).

Open points:

- **Nullary cases.** A `data class` needs at least one constructor parameter, so a variant like
  `Nil` or `Empty` needs `object` or `data object`, and neither is in the subset yet. Suggested:
  allow `data object` as a sealed leaf only.
- **Type parameters.** User generics are absent (section 1), so a sealed type can't be written as,
  say, `sealed interface Tree<out T>` yet and has to use concrete types.

### 13.3 Modelled Java members only, checked platform types, no `lateinit`

Revised from an earlier, stricter rule that banned platform types outright. That rule could not be
enforced as written: on the JVM, `HashMap`, `HashSet`, `ArrayList` and `StringBuilder` are
typealiases for `java.util` / `java.lang` classes, and the compiler's IR confirms that even the
"pure Kotlin" samples call Java members through them (`013`'s `visited[oldNode]` is
`java.util.HashMap.get`, with an `@EnhancedNullability` result type).

The rule has three parts:

1. **Allow-list.** A Java member may be called only if the semantics has a model of it, whether it
   is reached through a `java.*` import, a Java static call or a Kotlin typealias. The initial list
   is the collection members the corpus uses through `HashMap`/`HashSet`/`ArrayList`,
   `java.util.LinkedList`, `java.util.ArrayDeque` and `java.util.Queue` (all with documented,
   deterministic behaviour), `StringBuilder.append`/`toString`, and `Math.max`.
   `java.util.PriorityQueue` is not on it: the order in which it returns equal elements is not
   documented, and its comparator would have to be stored in the heap.
2. **Checked use.** A platform-typed value (`T!`) may only be discarded or consumed by a null
   check: the compiler's implicit not-null check where the value is used as a non-null type (it
   throws `NullPointerException`), an explicit `== null` test, `?.`, `?:` or `!!`. Passing it on
   with its nullability still unknown is excluded, e.g. storing a possibly-null `T!` into a
   `List<T>`. Java members are modelled as returning `T?` wherever the JDK documents a `null`
   result (`poll()` on an empty queue), so the check becomes a modelled `NullPointerException`.
3. **No `lateinit`**, so that every property is initialized at construction and
   `UninitializedPropertyAccessException` cannot occur.

**Corpus: `lateinit` is never used**, and the fields in `024` and `025` are initialized where they
are declared. Seven files use `java.util` directly:

| File | Java members and platform-typed results | Status |
|---|---|---|
| 014 | `java.util.PriorityQueue` with a SAM-converted comparator; `minHeap.poll()` → `IntArray!`, then destructured | **outside**: needs a port |
| 015 | `java.util.LinkedList`: `queue.poll()` → `String!`, passed to a `String` parameter (checked) | in |
| 018 | `java.util.Queue`/`LinkedList`: `queue.remove()` → `String!`; `sb.append(...)` returns `java.lang.StringBuilder!`, and `serialize` chains another call onto it | in |
| 020 | `java.util.ArrayDeque`: `stack.pop()` → `TreeNode!`, dereferenced (checked) | in |
| 021 | `java.util.LinkedList`: `permut.removeLast()` → `Int!`, discarded | in |
| 026 | `java.util.LinkedList`: `list.last` (Java `getLast()`) → `IntArray!`, indexed (checked); `Math.max`, which returns a primitive `int` | in |
| 029 | `java.util.PriorityQueue` built from `compareBy { -it }`; `java.util.ArrayDeque`: `q.peek()`, `q.poll()` → `Pair<Int, Int>!` | **outside**: needs a port |

The "checked" entries are read off the source; the subset checker is what will confirm them, one
implicit not-null node at a time.

How 014 and 029 can be ported: the Kotlin stdlib has no priority queue, so they need either a
hand-written binary heap or an algorithm without a heap: O(n²) array-based Dijkstra for 014
(n ≤ 100), and the closed-form counting solution for 029.

### 13.4 No catching `Throwable`

The rule implies that `throw` and `try`/`catch` of specific exception types are part of the subset.
What's forbidden is a handler that catches `Throwable`. Such a catch-all also catches JVM `Error`s,
such as `StackOverflowError` (relevant because about half the corpus recurses with no depth bound)
and `OutOfMemoryError`, and a checker cannot reason about recovering from those.

- `runCatching { }` and `Result` catch `Throwable` internally, so they are excluded by the same rule.
- **Open point:** whether the ban extends to `catch (e: Error)` and its subclasses, which have the
  same problem.

**Corpus: follows it.** The corpus contains no `try`, `catch`, or `throw` at all.

### 13.5 Single-threaded (for now)

Execution is single-threaded: no threads, coroutines/`suspend`, `synchronized`, `@Volatile`, atomics,
or `java.util.concurrent`. The rule is expected to be relaxed later.

**Corpus: follows it.** Some of its mutable state is only sound when execution is sequential:

- the instance fields in `024` and `025`;
- the variables captured and written by closures in `021`, `023`, and `027`.

`025` is also not safe to call twice on the same instance. `emptyCells`, `rows`, `cols`, and
`boxes` are never reset, so a second `solveSudoku` call on the same `Solution` starts from stale
state. That's a reentrancy problem rather than a threading one, but it is the kind of fact a
checker needs to track either way.

### 13.6 Hash collections iterate in JVM order

Iterating a `HashMap` or `HashSet` (including `hashMapOf()`, and their `keys`, `values` and
`entries`) is in the subset, and the semantics fixes the order to that of OpenJDK's
`java.util.HashMap`. The Javadoc leaves the order unspecified; the algorithm below has been stable
since JDK 8, and fixing it is a deliberate dependence on that implementation:

- an entry with key hash `h` lives in bucket `(h xor (h ushr 16)) and (capacity - 1)`;
- within a bucket, entries keep their insertion order (resizing splits buckets without reordering,
  and re-putting an existing key keeps its position);
- iteration visits buckets in index order;
- the table is allocated on the first insertion (default capacity 16, or the next power of two
  of a requested initial capacity), doubles when the size exceeds `3 * capacity / 4`, and also
  doubles when a bucket reaches 9 entries while the capacity is below 64;
- a bucket reaching 9 entries at capacity 64 or more becomes a red-black tree, ordered by hash code and then
  by `compareTo`. Its iteration order starts with the root, and a new key comes after its parent in
  the tree. When the table doubles, a part of a tree with at most 6 entries becomes a list again, as
  does a tree that gets too small by removals; it keeps the order that the tree gave it.

Restricted, with an explicit `unsupported` outcome:

- a tree with two different keys that have the same hash code and are not `Comparable` (lists, but not numbers,
  characters, booleans or strings), which the JDK orders by `System.identityHashCode`;
- iterating a hash collection whose keys have identity hash codes (instances of non-data
  classes, arrays). Lookups in such maps are unaffected; `013` only does lookups.

Hash codes are those of the JVM: `Int` and `Char` hash to their value, `Boolean` to `1231`/`1237`,
`String` to `s[0]*31^(n-1) + ... + s[n-1]` with 32-bit wraparound, and `Pair` (like data classes) to
`31 * first.hashCode() + second.hashCode()`.

`LinkedHashMap` and `LinkedHashSet` (`mutableMapOf()`, `mutableSetOf()`, `toMutableSet()`) iterate in
insertion order, as Kotlin documents.

**Corpus:** `002`, `021`, `028` and `029` iterate hash maps with `String`, `Int` and `Char` keys, all
covered without edits (kt2ard translates `002`, `021` and `028`). This rule replaces the earlier proposal (AREND_PLAN §2.2 #1) to require
`mutableMapOf` in those four files.

### 13.7 Value classes and effect tiers

A **value class** is a final class whose fields are all `val`s initialized from primary constructor
parameters, with no `init` blocks, and whose fields have value types: `Int`, `Char`, `Boolean`, value
classes, and nullable versions of those. Nothing can change an instance, and nothing may observe its
identity: `==` and `===` on instances of value classes are outside the subset, since Kotlin compares
them by reference. (For a `data class` with these properties, `==` is structural and could be
allowed; it is not translated yet.) An instance is then a value, and a checker can treat a value
class as an inductive type. The price is that a specification cannot tell an instance from an
equal copy: a function that is to return a node of a tree satisfies its specification just as well
by returning a new node with the same value and children. Since nothing in the subset can observe
identity, the difference shows only outside it.

A function's **effect tier** is what it changes that its caller can see:

| Tier | The function may change | How a checker can treat it |
|---|---|---|
| 0 | nothing, or only arrays and collections that nothing else can refer to | a function of values, which returns the new values of its caller's arrays and collections that it changes |
| 1 | only arrays and objects it allocates, which it may return | a function of values, whose body uses a private heap |
| 2 | its caller's arrays or objects, which something else may refer to | a function of the heap, with frame conditions |

Arrays and instances of classes that are not value classes are the data a function can change. An
array that is allocated and never changed is a value. A function is of tier 2 if it may change data
reachable from a parameter, may return one of its arguments, or takes or returns an instance of a
class that is not a value class. A function whose changes are all to arrays with
one name is of tier 0 instead: it takes their values and returns the new ones (kt2ard README, "State
passing", has the rules). The tiers are inferred, not declared: kt2ard computes them by an
analysis of which arrays and objects each local may hold (kt2ard README, "Effect tiers"). The rule is
what makes specifications of tier 0 and 1 functions statements about values, with no heap.

**Corpus:** `TreeNode` is declared with `val` fields (section 1), which made `018`'s `deserialize`
build each node with its children instead of assigning them after construction. `Solution` and
`Codec` have no fields, so they are value classes too. Of the translatable problems, `005`, `009`,
`016`, `017` and `030` change nothing (tier 0); `019`'s `maxGain` changes its `best` argument, an array
that only `maxPathSum` holds, so both are of tier 0 by state passing, as are `008`, which fills its own
table, and `012`, whose `dfs` changes the grid; `004`, `006` and `007` are of tier
1. The twelve that use lists, sets, maps or `StringBuilder`s (`001`, `002`, `003`, `010`, `011`, `015`,
`018`, `020`–`023`, `028`) are of tier 0 by state passing: kt2ard has no heap version of collections, and
rejects code where a collection that changes has a second name (kt2ard README, "Collections"). Among the others, `024`
and `025` change their input board in place, and `013` builds a mutable, cyclic
graph of `Node`s.

### 13.8 Recursion depth

The JVM gives each thread a fixed stack, 512 KB to 1 MB by default, so deep recursion ends in
`StackOverflowError`. The subset does not bound recursion: a checker models a call as taking a unit of
some resource that a run may have arbitrarily much of (kt2ard's fuel), so a program that is correct
in the model can overflow the stack on the JVM. Statements that say how deep a function recurses
make the requirement explicit. 016's and 017's say their solutions return within `nodeCount root +
2` and `nodeCount root + 1` nested calls (kt2ard's `f-returns-in`, whose fuel bounds the nesting of
calls and loop iterations). Their constraints allow 10^4 and 10^5 nodes, and a tree can be a
chain, so on the JVM they need a larger stack than the default (`-Xss`). With the default stack on
OpenJDK 21, 016 overflowed on a chain of 10,000 nodes, its largest input, and 017 on chains of 10,000
to 20,000 nodes, far below its largest; the exact depth depends on how much of the code the JIT has
compiled.

**Corpus:** recursion is as deep as the input tree in `016`–`020` and as deep as the search in
`021`–`025`; `012`'s flood fill is as deep as an island is large, up to 90,000
calls within its constraints. Its proof, like the others, says nothing about the JVM's stack.

### 13.9 Array constructors with an initializer

`IntArray(n) { init }`, `CharArray(n) { init }` and `BooleanArray(n) { init }` are in the subset.
Kotlin evaluates `n`, allocates the array, throwing `NegativeArraySizeException` if `n` is negative,
and then evaluates `init` once per element, in index order, with the index as its parameter.

kt2ard translates the constructor when `init` does not use the index and is **total and pure**: it
is built from constants, reads of local variables and parameters of type `Int`, `Char` or `Boolean`,
comparisons and `==`, and operations that cannot throw or touch the heap (`+`, `-`, `*`, unary
minus, `inc`/`dec`, `maxOf`/`minOf`, `max`/`min`, `coerceAtLeast`/`coerceAtMost`, `!`, `Char`
arithmetic and `code`). Such an initializer has the same value for every element, and nothing can
tell how often it was evaluated, so the translation evaluates it once, after `n` and before the
allocation (also when `n` is 0 or negative, where Kotlin does not evaluate it at all). Any other
initializer is reported as not supported: one that uses the index, divides (`/` and `%` throw on
zero), reads an array, calls a user function, or contains an `if`, `when`, `&&` or `||`. It could
throw, or have an effect, once per element.

Two other array features of `006` and `007` translate without restrictions: `for (x in arr)` over a
primitive array, which reads `arr[i]` when it gets to index `i` (so it sees a change to a later
element made in the loop body), and `arr.max()` on an `IntArray`, which throws
`NoSuchElementException` on an empty array.

**Corpus:** `006` (`IntArray(nums.size) { 1 }`) and `007` (`IntArray(amount + 1) { amount + 1 }`)
are of the translated form, and so is `008`'s `IntArray(word2.length + 1) { Int.MAX_VALUE }` (a
constant). `027`'s `IntArray(nums1.size + nums2.size) { getNext() }` is not: `getNext` advances two
cursors, so it has to be called once per element.

## Appendix: quick feature → problem lookup

| Feature | Representative problems |
|---|---|
| Nullable types, safe call, Elvis, `!!` | 013, 016, 017, 019, 011, 021 |
| Smart cast after guard clause | 012, 016, 017, 019 |
| Local function + closure | 021, 023, 027 |
| Recursion (incl. overloaded helpers) | 012, 013, 016–020, 022–025 |
| `when` (subject-less) | 001, 027 |
| Pair / Map.Entry / array destructuring | 014, 028 |
| Scope functions `also`/`let`/`apply` | 002, 013, 010 |
| SAM conversion / `compareBy` comparator | 014, 029 |
| Bitwise infix (`shl`/`shr`/`or`) | 025 |
| Java `LinkedList`/`ArrayDeque`/`PriorityQueue`/`Queue` | 015, 018, 020, 021, 026, 014, 029 |
| Java getter-as-property (`list.last`) | 026 |
| 2D arrays / nested array builders | 008, 012, 024, 025, 026 |
| Backtick-escaped `` `val` `` identifier | 013, 016–020 |
| Expression-bodied function (`= ...`) | 025, 027 |
| Platform-typed expressions (13.3: checked use) | 014, 015, 018, 020, 021, 026, 029 |
| `PriorityQueue` (excluded by 13.3) | 014, 029 |
| Hash-collection iteration (13.6: JVM order) | 002, 021, 028, 029 |
