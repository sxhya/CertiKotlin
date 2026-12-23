// Programs that kt2ard rejects, since a collection that changes could be reached in two ways: with collections
// as values one of them would keep the old contents. The comment before a function is part of the message.
package demo

// Names of one list, and elements that are lists

// rejected: g changes while r still refers to part of it
fun a3(): String { val g = mutableListOf(mutableListOf(1)); val r = g[0]; g[0].add(5); return r.joinToString() }

// rejected: g changes while r still refers to part of it
fun a4(): String { val g = mutableListOf(mutableListOf(1)); val r = g[0]; g.removeAt(0); r.add(7); return "${g.size} ${r.joinToString()}" }

// rejected: res gets this collection as an element, and it stays reachable as p
fun a5(): String { val res = mutableListOf<List<Int>>(); val p = mutableListOf<Int>(); for (i in 0 until 3) { p.add(i); res.add(p) }; return res[0].joinToString() }

// rejected: res gets this collection as an element, and it stays reachable as p
fun a8(): String { val res = mutableListOf<MutableList<Int>>(); val p = mutableListOf(1); res.add(p); p.add(2); return res[0].joinToString() }

// rejected: res gets this collection as an element, and it stays reachable as p
fun a9(): String { val res = mutableListOf<MutableList<Int>>(); val p = mutableListOf(1); res.add(p); res[0].add(2); return p.joinToString() }

// Lists in maps

// rejected: l changes, but it is only a name for part of m
fun b1(): String { val m = HashMap<Int, MutableList<Int>>(); val l = m.getOrDefault(1, mutableListOf()); l.add(4); return "${m.size}" }

// rejected: l changes, but it is only a name for part of m
fun b3(): String { val m = HashMap<Int, MutableList<Int>>(); m[1] = mutableListOf(1); val l = m.getOrDefault(1, mutableListOf()); l.add(4); return m[1]!!.joinToString() }

// rejected: l changes, but it is only a name for part of m
fun b8(): String { val m = HashMap<Int, MutableList<Int>>(); var k = 1; val l = m.getOrDefault(k, mutableListOf()); l.add(4); k = 2; m[k] = l; return "${m[1] == null} ${m[2]!!.size}" }

// rejected: l changes, but it is only a name for part of m
fun b9(): String { val m = HashMap<Int, MutableList<Int>>(); m[1] = mutableListOf(9); val l = m.getOrDefault(1, mutableListOf()); l.add(4); m[2] = l; m[2]!!.add(5); return m[1]!!.joinToString() }

// Loops over maps, sets and lists that change

// rejected: m changes in a loop over it
fun c7(): String { val m = mutableMapOf<Int, Int>(); m[1] = 1; m[2] = 2; for (e in m) { m[e.key] = 9 }; return m.values.joinToString() }

// rejected: m changes in a loop over it
fun c8(): String { val m = mutableMapOf<Int, Int>(); m[1] = 1; m[2] = 2; var s = ""; for ((k, v) in m) { m[2] = 9; s += "$k$v " }; return s }

// rejected: l changes in a loop over it
fun c9(): String { val l = mutableListOf(1, 2, 3); for (x in l) if (x == 1) l.add(4); return l.joinToString() }

// Arguments and results

// rejected: m changes while ks still refers to part of it
fun d2(): String { val m = HashMap<Int, Int>(); m[1] = 1; val ks = m.keys; m[2] = 2; return "${ks.size}" }

private fun grow(a: MutableList<Int>, b: MutableList<Int>): Int { a.add(1); return b.size }

// rejected: grow changes l, which it also gets as another argument
fun d4(): String { val l = mutableListOf<Int>(); return "${grow(l, l)}" }

// rejected: grow changes g, which it also gets as another argument
fun d6(): String { val g = mutableListOf(mutableListOf(1), mutableListOf(2)); return "${grow(g[0], g[1])}${g[0].size}" }

// rejected: same returns a
private fun same(a: MutableList<Int>): MutableList<Int> = a

// Queues, levels, and operations of lists

// rejected: prev gets this collection, and it stays reachable as cur
fun f3(): String { var cur = mutableListOf(1); var prev = mutableListOf<Int>(); for (i in 0 until 3) { prev = cur; cur.add(i) }; return prev.joinToString("") }

// rejected: c changes, but it is only a name for part of a, b
fun f4(): String { val a = mutableListOf(1); val b = mutableListOf(2); val c = if (a.size > b.size) a else b; c.add(3); return b.joinToString() }

// Arrays

// rejected: a new collection gets this one as an element, and it stays reachable as a
fun g6(): String { val a = intArrayOf(1, 2); val l = mutableListOf(a); a[0] = 5; return "${l[0][0]}" }

// Lambdas

// rejected: g changes while big still refers to part of it
fun h7(): String { val g = listOf(mutableListOf(1), mutableListOf(2, 3)); val big = g.filter { it.size > 1 }; g[1].add(4); return big[0].joinToString() }

// Order of evaluation, and strings

// rejected: this collection changes while the other arguments of add are evaluated
fun j5(): String { val g = mutableListOf(mutableListOf(1), mutableListOf(2)); g[0].add(g.removeAt(1).size); return g[0].joinToString() }

// Queues, nested maps, elements taken out

// rejected: x changes, but it is only a name for part of r
fun k6(): String { val r = mutableListOf(mutableListOf(1), mutableListOf(2)); for (x in r) x.add(0); return r[0].joinToString() }

// rejected: r changes while t still refers to part of it
fun k7(): String { val r = mutableListOf(mutableListOf(1), mutableListOf(2)); val t = r.toList(); r[0].add(5); return t[0].joinToString() }

// rejected: r changes while x still refers to part of it
fun k8(): String { val r = mutableListOf(mutableListOf(1), mutableListOf(2)); val x = r[0]; r.clear(); return x.joinToString() }

// Two names for one element

// rejected: r changes while y still refers to part of it
fun l1(): String { val r = mutableListOf(mutableListOf(1)); val x = r[0]; val y = r[0]; x.add(2); return y.joinToString() }

// rejected: m changes while x still refers to part of it
fun l3(): String { val m = HashMap<Int, MutableList<Int>>(); m[1] = mutableListOf(); val x = m[1]!!; m[1] = mutableListOf(7); x.add(2); return m[1]!!.joinToString() }

// rejected: a new collection gets this one as an element, and it stays reachable as p
fun l4(): String { val p = mutableListOf(1); val r = mutableListOf(p, p); r[0].add(2); return r[1].joinToString() }

// rejected: p changes while r still refers to part of it
fun l5(): String { val p = mutableListOf(1); val r = listOf(p); p.add(2); return r[0].joinToString() }

// rejected: r gets this collection as an element, and it stays reachable as r
fun l6(): String { val r = MutableList(2) { mutableListOf(0) }; r[1] = r[0]; r[0].add(3); return r[1].joinToString() }

// rejected: x gets this collection, and it stays reachable as r
fun l7(): String { val r = MutableList(2) { mutableListOf(0) }; var x = r[0]; x.add(3); return r[0].joinToString() }

// Local functions that assign variables, and borrows

// rejected: this collection changes while the other arguments of f are evaluated
fun m5(): String { val m = HashMap<Int, Int>(); m[1] = 1; fun f(k: Set<Int>, r: Int): String { return "${k.size}$r" }; return f(m.keys, m.remove(1)!!) }

// rejected: l changes while old still refers to part of it
fun m6(): String { var l = mutableListOf(1); fun reset() { l = mutableListOf(7, 8) }; val old = l; reset(); return "${old.size}${l.size}" }

// rejected: g changes while r still refers to part of it
fun m9(): String { val g = mutableListOf(mutableListOf(1), mutableListOf(2)); val r = g[0]; var n = 0; while (n < 2) { if (n == 0) g.add(mutableListOf(3)) else n += r.size; n++ }; return "$n" }

// Sorting, nullable elements, and early returns from lambdas

// rejected: l changes, but it is only a name for part of m
fun o8(): String { val m = HashMap<Int, MutableList<Int>>(); m[0] = mutableListOf(); for (i in 0..3) { val l = m.getOrDefault(i % 2, mutableListOf()); l.add(i); if (i == 2) continue; m[i % 2] = l }; return m[0]!!.joinToString() }

// rejected: l changes, but it is only a name for part of m
fun o9(): String { val m = HashMap<Int, MutableList<Int>>(); var i = 0; while (i < 4) { val l = m.getOrDefault(i, mutableListOf()); l.add(i); i++; m[i] = l }; return m.keys.joinToString() }

// Borrows of what changes

// rejected: m changes while y still refers to part of it
fun p1(): String { val m = HashMap<Int, MutableList<Int>>(); m[1] = mutableListOf(1); val y = m[1]!!; val l = m.getOrDefault(1, mutableListOf()); l.add(2); val n = y.size; m[1] = l; return "$n" }

// rejected: a changes in a loop over it
fun p2(): String { var a = intArrayOf(1, 2, 3); val l = mutableListOf<Int>(); for (x in a) { a[2] = 9; l.add(x); if (x == 7) a = intArrayOf() }; return l.joinToString() }

// rejected: res gets this collection as an element, and it stays reachable as r
fun p3(): String { val r = mutableListOf(mutableListOf(1)); val res = mutableListOf<List<Int>>(); for (x in r) res.add(x); r[0].add(2); return res[0].joinToString() }

// rejected: go changes l, which it also gets as another argument
fun p4(): String { val l = mutableListOf(1); fun go(x: MutableList<Int>): Int { l.add(1); return x.size }; return "${go(l)}" }

// rejected: m changes in a loop over it
fun p6(): String { var m = HashMap<Int, Int>(); m[1] = 1; m[2] = 2; for (k in m.keys) { m = HashMap(); m[5] = k }; return m.values.joinToString() }

// rejected: list gets this collection as an element, and it stays reachable as g
fun p8(): String { val g = Array(2) { CharArray(2) { '.' } }; val rows = g.map { it }; g[0][1] = 'Q'; return String(rows[0]) }

// Copies and aliases

// rejected: m changes while y still refers to part of it
fun q1(): String { val m = HashMap<Int, MutableList<Int>>(); m[1] = mutableListOf(1); val y = m[1]!!; val l = m[1] ?: mutableListOf(); l.add(2); m[1] = l; return y.joinToString() }

private fun addAll2(xs: MutableList<MutableList<Int>>) { for (i in xs.indices) xs[i].add(i) }

// rejected: r changes while x still refers to part of it
fun q5(): String { val r = mutableListOf(mutableListOf(1), mutableListOf(2)); val x = r[1]; addAll2(r); return "${x.size}" }

// rejected: v changes, but it is only a name for part of m, a temporary variable
fun q7(): String { val m = mutableMapOf<Int, MutableList<Int>>(); m[1] = mutableListOf(1); for ((k, v) in m) { v.add(k) }; return m[1]!!.joinToString() }
