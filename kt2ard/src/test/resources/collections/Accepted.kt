// Programs with collections that kt2ard translates. The comment before a function is what the JVM computes:
// its result, or the exception it throws. Kt2ArdTest checks that the translation computes the same.
package demo

// Names of one list, and elements that are lists

// => 1, 2, 3
fun a1(): String { val a = mutableListOf(1, 2); val b = a; b.add(3); return a.joinToString() }

// => 1, 5|1, 5
fun a2(): String { val g = mutableListOf(mutableListOf(1), mutableListOf(2)); val r = g[0]; r.add(5); return g[0].joinToString() + "|" + r.joinToString() }

// => 0/01/012
fun a6(): String { val res = mutableListOf<List<Int>>(); val p = mutableListOf<Int>(); for (i in 0 until 3) { p.add(i); res.add(ArrayList(p)) }; return res.map { it.joinToString("") }.joinToString("/") }

// => 00/11/24
fun a7(): String { val res = mutableListOf<List<Int>>(); for (i in 0 until 3) { val p = mutableListOf(i); p.add(i * i); res.add(p) }; return res.map { it.joinToString("") }.joinToString("/") }

// Lists in maps

// => 4
fun b2(): String { val m = HashMap<Int, MutableList<Int>>(); val l = m.getOrDefault(1, mutableListOf()); l.add(4); m[1] = l; return m[1]!!.joinToString() }

// => 0, 2, 4/1, 3, 5
fun b4(): String { val m = HashMap<Int, MutableList<Int>>(); for (i in 0..5) { val l = m[i % 2] ?: mutableListOf(); l.add(i); m[i % 2] = l }; return m[0]!!.joinToString() + "/" + m[1]!!.joinToString() }

// => 0, 2, 4/1, 3, 5
fun b5(): String { val m = HashMap<Int, MutableList<Int>>(); for (i in 0..5) { val l = m[i % 2]; if (l != null) l.add(i) else m[i % 2] = mutableListOf(i) }; return m[0]!!.joinToString() + "/" + m[1]!!.joinToString() }

// => 0, 2, 4/1, 3, 5
fun b6(): String { val m = HashMap<Int, MutableList<Int>>(); for (i in 0..5) m.getOrPut(i % 2) { mutableListOf() }.add(i); return m[0]!!.joinToString() + "/" + m[1]!!.joinToString() }

// => 1 1, 2
fun b7(): String { val m = HashMap<Int, MutableList<Int>>(); m[3] = mutableListOf(1); m[3]?.add(2); m[4]?.add(5); return "${m.size} " + m[3]!!.joinToString() }

// Loops over maps, sets and lists that change

// => 1, 2, 3, 4
fun c1(): String { val m = HashMap<Int, Int>(); for (i in 0..3) m[i] = i; for (k in m.keys) m[k] = m[k]!! + 1; return m.values.joinToString() }

// throws ConcurrentModificationException
fun c2(): String { val m = HashMap<Int, Int>(); for (i in 0..3) m[i] = i; for (k in m.keys) m[k + 10] = 1; return m.values.joinToString() }

// => 0, 1, 2
fun c3(): String { val m = HashMap<Int, Int>(); for (i in 0..3) m[i] = i; for (k in m.keys) if (k == 3) m.remove(k); return m.values.joinToString() }

// throws ConcurrentModificationException
fun c4(): String { val m = HashMap<Int, Int>(); for (i in 0..3) m[i] = i; for (k in m.keys) { m.remove(k); m[k] = 7 }; return m.values.joinToString() }

// => 1, 2, 3
fun c5(): String { val s = mutableSetOf(1, 2, 3); for (x in s) { if (x == 1) s.add(2) }; return s.joinToString() }

// throws ConcurrentModificationException
fun c6(): String { val s = mutableSetOf(1, 2, 3); for (x in s) { if (x == 1) s.add(4) }; return s.joinToString() }

// Arguments and results

// => 1, 2, 3
fun d1(): String { val l = mutableListOf(1, 2); val ks = l; var s = 0; for (x in ks) { s += x }; l.add(s); return ks.joinToString() }

// => 12
fun d3(): String { val m = HashMap<Int, Int>(); m[1] = 1; val n = m.keys.size; m[2] = 2; return "$n${m.size}" }

private fun grow(a: MutableList<Int>, b: MutableList<Int>): Int { a.add(1); return b.size }

// => 21
fun d5(): String { val l = mutableListOf<Int>(); val k = mutableListOf(1, 2); return "${grow(l, k)}${l.size}" }

// => 32, 1
fun d7(): String { val g = mutableListOf(mutableListOf(1), mutableListOf(2)); val k = mutableListOf(1, 2, 3); return "${grow(g[1], k)}${g[1].joinToString()}" }

// => 1, 1
fun d8(): String { val g = mutableListOf(mutableListOf(1)); val r = g[0]; val k = mutableListOf(1, 2, 3); grow(r, k); return g[0].joinToString() }

// StringBuilder

// => a1ctrue7
fun e1(): String { val sb = StringBuilder(); sb.append("a").append(1).append('c').append(true); return sb.toString() + sb.length }

// => zy
fun e2(): String { val sb = StringBuilder("xyz"); sb.append(sb.length); sb.reverse(); sb.deleteCharAt(0); sb.setLength(2); return sb.toString() }

// => qr
fun e3(): String { val sb = StringBuilder(); val t = sb; t.append("q"); sb.append("r"); return t.toString() }

private fun put(sb: StringBuilder, n: Int) { if (n > 0) { sb.append(n); put(sb, n - 1); sb.append('.') } }

// => 321...
fun e4(): String { val sb = StringBuilder(); put(sb, 3); return sb.toString() }

// throws StringIndexOutOfBoundsException
fun e5(): String { val sb = StringBuilder("ab"); sb.deleteCharAt(2); return "no" }

// => nullnull
fun e6(): String { val s: String? = null; val sb = StringBuilder(); sb.append(s); return "$sb$s" }

// Queues, levels, and operations of lists

// => 1 17 11 177 172 117 112 
fun f1(): String { val q = ArrayDeque<List<Int>>(); q.addLast(listOf(1)); var out = ""; while (q.isNotEmpty()) { val p = q.removeFirst(); out += p.joinToString("") + " "; if (p.size < 3) { q.addLast(p + 7); q.addLast(p + p.size) } }; return out }

// => 13241324
fun f2(): String { var cur = mutableListOf(1); for (i in 0 until 3) { val next = mutableListOf<Int>(); for (x in cur) { next.add(x); next.add(x + i) }; cur = next }; return cur.joinToString("") }

// => 1, 2, 32, 1, 33, 11, 2632false
fun f5(): String { val l = listOf(3, 1, 2); return l.sorted().joinToString() + l.reversed().joinToString() + l.take(2).joinToString() + l.drop(1).joinToString() + l.sum() + l.max() + l.indexOf(2) + l.contains(4) }

// => 4, 591
fun f6(): String { val l = mutableListOf(5, 6, 5); l.remove(5); l.add(0, 9); l[1] = 4; val x = l.removeAt(0); return l.joinToString() + x + l.lastIndex }

// throws IndexOutOfBoundsException
fun f7(): String { val l = mutableListOf(5); l.removeAt(1); return "" }

// throws IndexOutOfBoundsException
fun f8(): String { val l = mutableListOf(5); return "${l[-1]}" }

// throws IllegalArgumentException
fun f9(): String { val l = ArrayList<Int>(-1); return "${l.size}" }

// Arrays

// => 923
fun g1(): String { val a = intArrayOf(3, 1, 2); a.sort(); val b = a; b[0] = 9; return a.joinToString("") }

// => 02
fun g2(): String { val g = Array(2) { mutableListOf<Int>() }; g[1].add(4); g[1].add(5); return "${g[0].size}${g[1].size}" }

// => 0, 5
fun g3(): String { val g = Array(2) { IntArray(2) }; val r = g[0]; r[1] = 5; val l = mutableListOf<Int>(); for (x in g[0]) l.add(x); return l.joinToString() }

// => ca2
fun g4(): String { val w = arrayOf("b", "a"); w[0] = "c"; var s = ""; for (x in w) s += x; return s + w.size }

// => 1, 2, 9
fun g5(): String { val a = intArrayOf(1, 2, 3); val l = mutableListOf<Int>(); for (x in a) { a[2] = 9; l.add(x) }; return l.joinToString() }

// Lambdas

// => 4, 16truefalse3true143
fun h1(): String { val l = listOf(1, 2, 3, 4); return l.filter { it % 2 == 0 }.map { it * it }.joinToString() + l.any { it > 3 } + l.all { it > 3 } + l.count { it > 1 } + l.none { it > 9 } + l.sumOf { it + 1 } + (l.find { it > 2 } ?: 0) }

// => 12
fun h2(): String { val l = listOf(1, 2, 3); var s = 0; l.forEach { if (it == 2) return@forEach; s += it }; l.forEachIndexed { i, x -> s += i * x }; return "$s" }

// => early2
fun h3(): String { listOf(1, 2, 3).forEach { if (it == 2) return "early$it" }; return "late" }

// => 4, 2|4, 1, 2
fun h4(): String { val s = listOf(4, 2, 4).toSet(); val t = hashSetOf(1); t.addAll(s); return s.joinToString() + "|" + t.joinToString() }

// => /0/02
fun h5(): String { val g = List(3) { i -> MutableList(i) { j -> i * j } }; return g.map { it.joinToString("") }.joinToString("/") }

// => 1, 31123
fun h6(): String { val n = listOf(1, 2, 3).fold(1) { a, x -> a * 10 + x }; return listOf(1, 2).mapIndexed { i, x -> i + x }.joinToString() + n }

// => 431
fun h8(): String { val x = mutableListOf(1).also { it.add(2) }.apply { add(3) }; return x.let { it.size + 1 }.toString() + with(x) { size } + x.run { this[0] } }

// Local functions

// => 3, 2, 1
fun i1(): String { val l = mutableListOf<Int>(); fun go(n: Int) { if (n == 0) return; l.add(n); go(n - 1) }; go(3); return l.joinToString() }

// => false20
fun i2(): String { val l = mutableListOf<Int>(); val seen = HashSet<Int>(); fun even(n: Int): Boolean { l.add(n); return if (n == 0) true else odd(n, l) }; return "${even(2)}${l.size}${seen.size}" }

private fun odd(n: Int, l: MutableList<Int>): Boolean { l.add(-n); return false }

// => 1
fun i3(): String { var c = 0; fun inc() { c++ }; inc(); return "$c" }

// => 610 14
fun i4(): String { val memo = HashMap<Int, Int>(); fun fib(n: Int): Int { if (n < 2) return n; memo[n]?.let { return it }; val r = fib(n - 1) + fib(n - 2); memo[n] = r; return r }; return "${fib(15)} ${memo.size}" }

// Order of evaluation, and strings

// => 23
fun j1(): String { val a = mutableListOf(1); val s = a.size + (a.also { it.add(2) }).size * 10 + a.size; return "$s" }

// => 112
fun j2(): String { val a = mutableListOf(1, 2); return "${a[0]}${a.removeAt(0)}${a[0]}" }

// => 2, 1
fun j3(): String { val a = mutableListOf(1, 2); a.add(a.removeAt(0)); return a.joinToString() }

// throws IndexOutOfBoundsException
fun j4(): String { val a = mutableListOf(1, 2); a[a.size - 1] = a.removeAt(0); return a.joinToString() }

// => 40142baabc
fun j6(): String { val s = "a,b,,c".split(","); return "${s.size}${s[2].length}" + "x".toCharArray().size + "42".toInt() + "ab".reversed() + s.joinToString("") }

// => aet
fun j7(): String { return listOf("eat", "tea").map { w -> val c = w.toCharArray(); c.sort(); String(c) }.toSet().joinToString() }

// => b5a3xyz
fun j8(): String { var s = ""; for (c in 'x'..'z') s += c; for (c in "ab") s = c + s.length.toString() + s; return s }

// => truefalse
fun j9(): String { val a = listOf(1, 2); val b = mutableListOf(1); b.add(2); return "${a == b}${listOf("a") == listOf("b")}" }

// Queues, nested maps, elements taken out

// => 1truetruetrue
fun k1(): String { val q = java.util.LinkedList<Int>(); q.offer(1); q.push(2); val a = q.poll(); val b = q.poll(); val c = q.poll(); return "$a".length.toString() + (a == 2) + (b == 1) + (c == null) }

// throws NoSuchElementException
fun k2(): String { val q = java.util.ArrayDeque<Int>(); q.pop(); return "" }

// => b2, a1truetrue
fun k3(): String { val m = mutableMapOf<String, Int>(); for (w in listOf("b", "a", "b")) m[w] = (m[w] ?: 0) + 1; return m.entries.map { "${it.key}${it.value}" }.joinToString() + m.containsKey("a") + m.remove("a") .let { it == 1 } }

// => 5, 6
fun k4(): String { val m = HashMap<String, MutableMap<Int, MutableSet<Int>>>(); m.getOrPut("a") { mutableMapOf() }.getOrPut(1) { mutableSetOf() }.add(5); m["a"]!![1]!!.add(6); return m["a"]!![1]!!.joinToString() }

// => 12/02/10
fun k5(): String { val g = Array(3) { mutableListOf<Int>() }; for (e in arrayOf(intArrayOf(0, 1), intArrayOf(1, 2), intArrayOf(0, 2))) { g[e[0]].add(e[1]); g[e[1]].add(e[0]) }; return g.map { it.joinToString("") }.joinToString("/") }

// => 1, 8
fun k9(): String { val r = mutableListOf(mutableListOf(1), mutableListOf(2)); val x = r.removeAt(0); r.add(x); r[1].add(8); return r[1].joinToString() }

// Two names for one element

// => 1, 2, 3
fun l2(): String { val r = mutableListOf(mutableListOf(1)); val x = r[0]; x.add(2); val y = r[0]; y.add(3); return r[0].joinToString() }

// => 1, 5, 6, 7
fun l8(): String { val a = mutableListOf(1); val b = mutableListOf<Int>(); b.addAll(a); a.add(2); b += 5; b += listOf(6, 7); return b.joinToString() }

// => 0, 0
fun l9(): String { val a = mutableListOf(1, 2, 3); for (i in a.indices) { if (i == 0) a.removeAt(2) ; if (i < a.size) a[i] = 0 }; return a.joinToString() }

// Local functions that assign variables, and borrows

// => 48
fun m1(): String { var c = 0; val l = mutableListOf(1, 2, 3); fun go(i: Int) { if (i == l.size) return; c += l[i]; go(i + 1); c *= 2 }; go(0); return "$c" }

// => 8 4
fun m2(): String { var best = 0; fun depth(n: Int): Int { if (n == 0) return 0; val d = 1 + depth(n - 1); if (d > best) best = d; return d }; val r = best + depth(4) + best; return "$r $best" }

// => 12 6
fun m3(): String { var c = 1; fun go(a: Int, b: Int): Int { c += a; return c * b }; return "${go(go(1, 2), c)} $c" }

// => 5 3
fun m4(): String { var c = 1; fun inc(): Int { c++; return c }; fun twice(): Int { return inc() + inc() }; val x = twice(); return "$x $c" }

// => 7, 8, 9
fun m7(): String { var l = mutableListOf(1); fun reset() { l = mutableListOf(7, 8) }; l.add(3); reset(); l.add(9); return l.joinToString() }

// => 12 6
fun m8(): String { val a = intArrayOf(1, 2, 3); var s = 0; fun go(i: Int) { if (i < a.size) { a[i] = a[i] * 2; s += a[i]; go(i + 1) } }; go(0); return "$s ${a[2]}" }

// More borrows, and orders of iteration

// => 13/2/51
fun n1(): String { val g = mutableListOf(mutableListOf(1), mutableListOf(2)); val r = g[0]; r.add(3); g.add(mutableListOf(5)); g[2].add(1); return g.map { it.joinToString("") }.joinToString("/") }

// => 1:14, 2:25
fun n2(): String { val m = mutableMapOf<Int, MutableList<Int>>(); for (i in 0..6) { val l = m[i % 3]; if (l == null) m[i % 3] = mutableListOf(i) else { l.add(i); if (l.size == 3) m.remove(i % 3) } }; return m.map { "${it.key}:${it.value.joinToString("")}" }.joinToString() }

// => 1, 2, 3
fun n3(): String { val g = mutableListOf(mutableListOf(1)); val a = g[0]; val b = a; b.add(2); a.add(3); return g[0].joinToString() }

// => 1, 22
fun n4(): String { val g = mutableListOf(mutableListOf(mutableListOf(1))); val a = g[0]; val b = a[0]; b.add(2); return g[0][0].joinToString() + a[0].size }

// => 1, 4, 5
fun n5(): String { val g = mutableListOf(mutableListOf(1)); g.last().add(4); g.first().add(5); return g[0].joinToString() }

// => bee, owl, elk, ant, cow, emu, fox, pig, hen, bat, cat, bird, ape, dog
fun n6(): String { val s = HashSet<String>(); for (w in listOf("dog", "cat", "bird", "ant", "bee", "fox", "owl", "cow", "pig", "hen", "elk", "bat", "ape", "emu")) s.add(w); return s.joinToString() }

// =>  8a1b1c1d1e3f1g1h2i1j1k1l1m1n1o4p1q1r2s1t2u2v1w1x1y1z1
fun n7(): String { val m = HashMap<Char, Int>(); for (c in "the quick brown fox jumps over the lazy dog") m[c] = m.getOrDefault(c, 0) + 1; var s = ""; for ((k, v) in m) s += "$k$v"; return s }

// => 832, 3200, 17408, 24512, 2497, 19073, 3977, 15817, 1868, 8972, 20812, 7825, 10193, 30617, 92, 4828, 14300, 28508, -352, 6752, 11488, 32800, 1313, 22625, -167, 425, 26473, 5753, 12857
fun n8(): String { val s = HashSet<Int>(); for (i in 1..30) s.add(i * i * 37 - 500); s.remove(-463); return s.joinToString() }

// => null5
fun n9(): String { val x: Int? = null; val y: Int? = 5; return "$x$y" }

// Sorting, nullable elements, and early returns from lambdas

// => 1, 2, 3acac1, 2
fun o1(): String { val l = mutableListOf(3, 1, 2); l.sort(); val c = charArrayOf('c', 'a'); c.sort(); return l.joinToString() + String(c) + c.joinToString("") + intArrayOf(1, 2).toList().joinToString() }

// => 25nulltrue
fun o2(): String { val l = mutableListOf<Int?>(); l.add(5); l.add(null); return "${l.size}${l[0]}${l[1]}${l.last() == null}" }

// => 1213true4
fun o3(): String { val a = IntArray(3); a.fill(4); val b = a.toMutableList(); b.add(1); return "${a.sum()}${b.sum()}${a.contains(4)}${b.toIntArray().size}" }

// => 0, 8, 2
fun o4(): String { val r = mutableListOf<MutableList<Int>>(); repeat(3) { i -> r.add(mutableListOf(i)) }; r[1] = mutableListOf(8); return r.map { it[0] }.joinToString() }

// => 2, 0, 6
fun o5(): String { val l = listOf(1, 2, 3); return l.map { x -> if (x == 2) return@map 0; x * 2 }.joinToString() }

// => falsetrue2
fun o6(): String { return "${"abc".all { it != 'a' }}${"abc".any { it == 'c' }}${"abca".count { it == 'a' }}" }

// => 1, 3
fun o7(): String { val m = HashMap<Int, MutableList<Int>>(); for (i in 0..3) { m[i % 2] = (m[i % 2] ?: mutableListOf()).also { it.add(i) } }; return m[1]!!.joinToString() }

// Borrows of what changes

// => abcd
fun p5(): String { val sb = StringBuilder("a"); val t = sb.append("b"); t.append("c"); sb.append("d"); return sb.toString() }

// => .Q/..
fun p7(): String { val g = Array(2) { CharArray(2) { '.' } }; g[0][1] = 'Q'; return g.map { String(it) }.joinToString("/") }

// => 1
fun p9(): String { val q = mutableListOf(1, 2, 3); while (q.isNotEmpty()) { val x = q.removeAt(q.size - 1); if (x == 2) break }; return q.joinToString() }

// Copies and aliases

// => 1, 2, 34
fun q2(): String { val l = listOf(1, 2, 3); val it = l.toMutableList(); it.add(4); return l.joinToString() + it.size }

private fun total(xs: List<List<Int>>): Int { var s = 0; for (x in xs) for (y in x) s += y; return s }

// => 6
fun q3(): String { val r = mutableListOf(mutableListOf(1)); r[0].add(5); return "${total(r)}" }

private fun addAll2(xs: MutableList<MutableList<Int>>) { for (i in xs.indices) xs[i].add(i) }

// => 2
fun q4(): String { val r = mutableListOf(mutableListOf(1), mutableListOf(2)); val x = r[1]; addAll2(r); return "${r[1].size}" }

// => 3, 11, 3true2
fun q6(): String { val s = mutableSetOf(3, 1); val t = s.toMutableSet(); t.remove(3); t.add(3); return s.joinToString() + t.joinToString() + (3 in t) + t.size }

// => 1, 11, 2
fun q8(): String { val m = mutableMapOf<Int, MutableList<Int>>(); m[1] = mutableListOf(1); m[2] = mutableListOf(1); for (k in m.keys) m[k]!!.add(k); return m[1]!!.joinToString() + m[2]!!.joinToString() }

// => 1, 2, 3, 4
fun q9(): String { val a = mutableListOf(1, 2); val b = a.also { it.add(3) }; b.add(4); return a.joinToString() }
