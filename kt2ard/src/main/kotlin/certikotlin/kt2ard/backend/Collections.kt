package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.Companion.app
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.ArendPrinter
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrTypeParameter
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classifierOrNull
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

/**
 * What the operations of lists, sets, maps, `StringBuilder` and arrays of objects mean in kotlin-shared's
 * `Kt.Collections` and `Kt.Strings` (SUBSET.md section 8). An operation is found by its name and by the
 * [Rep] of its receiver, since every class of lists has the same representation; an operation that is
 * not here is an error.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
object Collections {
    const val BUILDER = "java.lang.StringBuilder"

    private val lists = setOf("Iterable", "MutableIterable", "Collection", "MutableCollection", "List", "MutableList", "ArrayDeque").map { "kotlin.collections.$it" }.toSet() +
        setOf("ArrayList", "LinkedList", "ArrayDeque", "Deque", "Queue").map { "java.util.$it" }
    val sets = setOf("kotlin.collections.Set", "kotlin.collections.MutableSet", "java.util.HashSet", "java.util.LinkedHashSet")
    val maps = setOf("kotlin.collections.Map", "kotlin.collections.MutableMap", "java.util.HashMap", "java.util.LinkedHashMap")
    val entries = setOf("kotlin.collections.Map.Entry", "kotlin.collections.MutableMap.MutableEntry")
    val classes = lists + sets + maps + entries + BUILDER
    val primitiveArrays = setOf("kotlin.IntArray", "kotlin.CharArray", "kotlin.BooleanArray")

    /** Where the functions whose names [operation] knows are declared. */
    private val owners = classes + setOf("kotlin.collections", "kotlin.text", "kotlin.Array")

    /** A value of representation [rep], computed by [code], which is a `Result` if [effectful]. */
    class Value(val rep: Rep, val code: AExpr, val effectful: Boolean = false)

    /**
     * An operation. [result] is its value, computed from the receiver as it was; null for `Unit`.
     * [update] is the receiver's new value, if the operation changes it. With [self] the operation
     * returns the receiver itself (`sb.append(x)`).
     */
    class Operation(val result: Value?, val update: Value? = null, val self: Boolean = false)

    /** Whether a variable of type [b] can be another name for one of type [a]: both are lists, or sets, or maps, of the same nullability. */
    fun sameKind(a: IrType, b: IrType): Boolean {
        fun kind(t: IrType) = t.classFqName?.asString().let { fq -> listOf(lists, sets, maps).indexOfFirst { fq in it } }
        return kind(a) >= 0 && kind(a) == kind(b) && a.isMarkedNullable() == b.isMarkedNullable()
    }

    fun isIntrinsic(f: IrFunction) = f.origin == Lowering.INTRINSIC

    /** The name of [f] if it is an operation this object may know. */
    private fun nameOf(f: IrFunction): String? {
        if (isIntrinsic(f)) return f.name.asString()
        val fq = f.fqNameWhenAvailable?.asString() ?: return null
        return fq.substringAfterLast('.').takeIf { fq.substringBeforeLast('.') in owners }
    }

    /** What an argument is converted to: the receiver's element, key or value where the parameter has a type parameter's type. */
    fun argumentType(f: IrFunction, i: Int, receiver: IrType, types: TypeMapper): IrType {
        val declared = f.parameters[i].type
        val fq = receiver.classFqName?.asString()
        val generic = declared.classifierOrNull?.owner is IrTypeParameter || isIntrinsic(f) && f.name.asString() in setOf("add", "put", "isAbsent", "getExisting")
        if (i == 0 || !generic || !types.isCollection(receiver)) return declared
        return types.typeArgument(receiver, if (fq in maps && i >= 2) 1 else 0) ?: declared
    }

    // Kinds of operations, for Ownership

    private val PLACES = setOf("get", "first", "last", "getExisting", "getValue", "component1", "component2", "<get-key>", "<get-value>")
    private val VIEWS = setOf("<get-keys>", "<get-values>", "<get-entries>", "getOrDefault", "firstOrNull", "lastOrNull", "peek", "peekFirst", "peekLast", "getFirst", "getLast", "element")

    /** Whether [f] reads a part of its receiver that code can change in place: `xs[i]`, `m[k]`, `xs.last()`. */
    fun isPlace(f: IrFunction): Boolean = nameOf(f) in setOf("get", "first", "last", "getExisting")

    /** Whether what [f] returns is part of its receiver, or a view of it. */
    fun isPart(f: IrFunction): Boolean = nameOf(f).let { it in PLACES || it in VIEWS }

    /** `m.getOrDefault(k, d)`. */
    fun isGetOrDefault(f: IrFunction): Boolean = nameOf(f) == "getOrDefault"

    /** `m[k] = v`. */
    fun isPut(f: IrFunction): Boolean = nameOf(f) in setOf("set", "put")

    /** Whether [f] evaluates its receiver when it is called and keeps nothing else: it returns a new collection of the receiver's elements. */
    fun nameIs(f: IrFunction, vararg names: String): Boolean = nameOf(f) in names

    // Building blocks

    fun nil(element: Rep): AExpr = Id("(nil : KList ${argument(element.type)})")

    private fun argument(type: AExpr): String = ArendPrinter.inline(type).let { if (' ' in it && !it.startsWith("(")) "($it)" else it }

    fun literal(element: Rep, items: List<AExpr>): AExpr =
        Id((items.map { ArendPrinter.inline(it) } + "nil").joinToString(" :: ", "(", " : KList ${argument(element.type)})"))

    /** `==` on values of representation [rep], as a function to `Bool`; null if it compares references. */
    fun equality(rep: Rep): AExpr? = when (rep) {
        Rep.IntRep -> Id("ieq")
        Rep.CharRep -> Id("ceq")
        Rep.BoolRep -> Id("beq")
        Rep.StringRep -> Id("sEq")
        is Rep.NullableRep -> equality(rep.base)?.let { app("eqMaybe", it) }
        is Rep.ListRep -> equality(rep.element)?.let { app("listEq", it) }
        else -> null
    }

    /** `==` and `hashCode()` of the keys of a map or set, a `Key`. */
    fun key(rep: Rep): AExpr? = when (rep) {
        Rep.IntRep -> Id("intKey")
        Rep.CharRep -> Id("charKey")
        Rep.BoolRep -> Id("boolKey")
        Rep.StringRep -> Id("stringKey")
        is Rep.ListRep -> key(rep.element)?.let { app("listKey", it) }
        else -> null
    }

    /** `x.toString()`, or "null"; null if it is not modelled. */
    fun string(rep: Rep, x: AExpr): AExpr? = when (rep) {
        Rep.IntRep -> app("sOfInt", x)
        Rep.CharRep -> app("sOfChar", x)
        Rep.BoolRep -> app("sOfBool", x)
        Rep.StringRep, Rep.BuilderRep -> x
        Rep.NullableRep(Rep.StringRep) -> app("sOrNull", x)
        is Rep.NullableRep -> string(rep.base, Id("x"))?.takeIf { rep.base !is Rep.NullableRep }?.let { app("maybe", app("sOrNull", Id("nothing")), AExpr.Lam(listOf("x"), it), x) }
        else -> null
    }

    private fun default(rep: Rep): AExpr = if (rep.default == Rep.NO_DEFAULT) throw NoDefault() else rep.default

    /** An array of values that have none that can stand for a missing element. */
    private class NoDefault : Exception()

    /** The elements of a collection or array as a list, in the order of iteration. */
    fun elements(rep: Rep, xs: AExpr): Value? = when (rep) {
        is Rep.ListRep -> Value(rep, xs)
        is Rep.SetRep -> Value(Rep.ListRep(rep.element), app("setList", xs), effectful = true)
        is Rep.MapRep -> Value(Rep.ListRep(Rep.EntryRep(rep.key, rep.value)), app("mapPairs", xs), effectful = true)
        is Rep.ArrRep -> Value(Rep.ListRep(rep.element.elementRep!!), app("listOfArr", xs))
        is Rep.BoxedRep -> Value(Rep.ListRep(rep.element), app("listOfArr", xs))
        is Rep.GridRep -> Value(Rep.ListRep(Rep.ArrRep(rep.element)), app("listOfArr", xs))
        Rep.StringRep, Rep.BuilderRep -> Value(Rep.ListRep(Rep.CharRep), xs)
        else -> null
    }

    private fun map(v: Value, rep: Rep, f: (AExpr) -> AExpr): Value =
        if (v.effectful) Value(rep, AExpr.Bind(v.code, "xs", app("pureR", f(Id("xs"))), ">>=R"), effectful = true) else Value(rep, f(v.code))

    /**
     * The operation [f] on arguments [args] of representations [reps], the receiver first; null if it is not
     * one of these. An argument is null where the call leaves it to its default.
     */
    fun operation(f: IrFunction, args: List<AExpr?>, reps: List<Rep?>, result: Rep): Operation? {
        val name = nameOf(f) ?: return null
        return try {
            make(name, args, reps, result)
        } catch (e: NoDefault) {
            null
        }
    }

    private fun make(name: String, args: List<AExpr?>, reps: List<Rep?>, result: Rep): Operation? {
        val x = args.getOrNull(0) ?: return builders(name, args, reps, result)
        val rest = args.drop(1).takeWhile { it != null }.map { it!! }
        fun value(rep: Rep, code: AExpr) = Operation(Value(rep, code))
        fun effect(rep: Rep, code: AExpr) = Operation(Value(rep, code, effectful = true))
        fun change(update: AExpr, result: Value? = null) = Operation(result, Value(reps[0]!!, update))
        fun changeEffect(update: AExpr, result: Value? = null) = Operation(result, Value(reps[0]!!, update, effectful = true))
        val yes = Value(Rep.BoolRep, Id("true"))
        // The argument `ys` of `addAll(ys)` and the like, as a list.
        fun collection(i: Int) = elements(reps[i]!!, args[i]!!)
        fun given(n: Int) = args.count { it != null } == n + 1

        builders(name, args, reps, result)?.let { return it }
        return when (val r = reps[0]) {
            is Rep.ListRep -> {
                val e = r.element
                val eq = equality(e)
                fun optional(code: AExpr) = if (e is Rep.NullableRep) null else value(Rep.NullableRep(e), code)
                when (name) {
                    "<get-size>", "count" -> if (given(0)) value(Rep.IntRep, app("listSize", x)) else null
                    "isEmpty" -> value(Rep.BoolRep, app("listIsEmpty", x))
                    "isNotEmpty" -> value(Rep.BoolRep, app("not", app("listIsEmpty", x)))
                    "<get-lastIndex>" -> value(Rep.IntRep, app("listLastIndex", x))
                    "get" -> effect(e, app("listGet", x, rest[0]))
                    "first", "getFirst", "element" -> if (given(0)) effect(e, app("listFirst", x)) else null
                    "last", "getLast" -> if (given(0)) effect(e, app("listLast", x)) else null
                    "firstOrNull", "peek", "peekFirst" -> if (given(0)) optional(app("listFirstOrNull", x)) else null
                    "lastOrNull", "peekLast" -> if (given(0)) optional(app("listLastOrNull", x)) else null
                    "contains" -> eq?.let { value(Rep.BoolRep, app("listHas", it, x, rest[0])) }
                    "indexOf" -> eq?.let { value(Rep.IntRep, app("listIndexOf", it, x, rest[0])) }
                    "reversed" -> value(r, app("listReverse", x))
                    "take" -> effect(r, app("listTake", x, rest[0]))
                    "drop" -> effect(r, app("listDrop", x, rest[0]))
                    "plus" -> if (reps[1] == e) value(r, app("listAdd", x, rest[0])) else collection(1)?.takeIf { it.rep == r }?.let { ys -> Operation(map(ys, r) { app("listAddAll", x, it) }) }
                    "toIntArray", "toCharArray", "toBooleanArray", "toTypedArray", "listToArray" -> value(result, AExpr.App(Id("aOf"), listOf(AExpr.Implicit(e.type), default(e), x)))
                    "sum" -> if (e == Rep.IntRep) value(e, app("listSum", x)) else null
                    "max" -> if (e == Rep.IntRep) effect(e, app("listMax", x)) else null
                    "min" -> if (e == Rep.IntRep) effect(e, app("listMin", x)) else null

                    "add" -> if (given(2)) changeEffect(app("listInsert", x, rest[0], rest[1])) else change(app("listAdd", x, rest[0]), yes)
                    "addLast", "offer", "offerLast" -> change(app("listAdd", x, rest[0]), yes.takeIf { name != "addLast" })
                    "addFirst", "push", "offerFirst" -> change(app("cons", rest[0], x), yes.takeIf { name == "offerFirst" })
                    "addAll", "plusAssign" ->
                        if (name == "plusAssign" && reps[1] == e) change(app("listAdd", x, rest[0]))
                        else collection(1)?.takeIf { given(1) && it.rep == r }?.let { ys ->
                            Operation(null, map(ys, r) { app("listAddAll", x, it) })
                        }
                    "set" -> changeEffect(app("listSet", x, rest[0], rest[1]), Value(e, app("listGet", x, rest[0]), effectful = true))
                    "removeAt" -> change(app("listDropAt", x, rest[0]), Value(e, app("listGet", x, rest[0]), effectful = true))
                    "removeFirst", "pop" -> change(app("listTail", x), Value(e, app("listFirst", x), effectful = true))
                    "removeLast" -> change(app("listInit", x), Value(e, app("listLast", x), effectful = true))
                    "remove" -> when {
                        given(0) -> change(app("listTail", x), Value(e, app("listFirst", x), effectful = true))
                        eq != null && reps[1] == e -> change(app("listRemove", eq, x, rest[0]), Value(Rep.BoolRep, app("listHas", eq, x, rest[0])))
                        else -> null
                    }
                    "poll", "pollFirst" -> if (e is Rep.NullableRep) null else change(app("listTail", x), Value(Rep.NullableRep(e), app("listFirstOrNull", x)))
                    "pollLast" -> if (e is Rep.NullableRep) null else change(app("listInit", x), Value(Rep.NullableRep(e), app("listLastOrNull", x)))
                    "clear" -> change(nil(e))
                    "reverse" -> change(app("listReverse", x))
                    "sort" -> order(e)?.let { change(app("listSort", it, x)) }
                    "sorted" -> order(e)?.let { value(r, app("listSort", it, x)) }
                    else -> null
                }
            }

            is Rep.SetRep -> {
                val e = r.element
                val key = key(e) ?: return null
                when (name) {
                    "<get-size>", "count" -> if (given(0)) value(Rep.IntRep, app("mapSize", x)) else null
                    "isEmpty" -> value(Rep.BoolRep, app("mapIsEmpty", x))
                    "isNotEmpty" -> value(Rep.BoolRep, app("not", app("mapIsEmpty", x)))
                    "contains" -> value(Rep.BoolRep, app("setHas", key, x, rest[0]))
                    "add" -> change(app("setAdd", key, x, rest[0]), Value(Rep.BoolRep, app("not", app("setHas", key, x, rest[0]))))
                    "remove" -> change(app("setRemove", key, x, rest[0]), Value(Rep.BoolRep, app("setHas", key, x, rest[0])))
                    "plusAssign", "addAll" ->
                        if (name == "plusAssign" && reps[1] == e) change(app("setAdd", key, x, rest[0]))
                        else collection(1)?.takeIf { it.rep == Rep.ListRep(e) }?.let { ys -> Operation(null, map(ys, r) { app("setAddAll", key, x, it) }) }
                    "minusAssign" -> if (reps[1] == e) change(app("setRemove", key, x, rest[0])) else null
                    "clear" -> change(app("mapClear", x))
                    "sorted" -> order(e)?.let { le -> Operation(map(elements(r, x)!!, Rep.ListRep(e)) { app("listSort", le, it) }) }
                    else -> null
                }
            }

            is Rep.MapRep -> {
                val key = key(r.key) ?: return null
                val v = r.value
                when (name) {
                    "<get-size>", "count" -> if (given(0)) value(Rep.IntRep, app("mapSize", x)) else null
                    "isEmpty" -> value(Rep.BoolRep, app("mapIsEmpty", x))
                    "isNotEmpty" -> value(Rep.BoolRep, app("not", app("mapIsEmpty", x)))
                    "get" -> value(Rep.NullableRep(v), app("mapGet", key, x, rest[0]))
                    "getValue" -> effect(v, app("orThrow", Id("NoSuchElementException"), app("mapGet", key, x, rest[0])))
                    "getExisting" -> effect(v, app("notNullR", app("mapGet", key, x, rest[0])))
                    "containsKey", "contains" -> value(Rep.BoolRep, app("mapHas", key, x, rest[0]))
                    "isAbsent" -> value(Rep.BoolRep, app("not", app("mapHas", key, x, rest[0])))
                    "getOrDefault" -> value(v, app("mapGetOr", key, x, rest[0], rest[1]))
                    "<get-keys>" -> value(Rep.SetRep(r.key), app("mapKeys", x))
                    "<get-values>" -> effect(Rep.ListRep(v), app("mapValues", x))
                    "<get-entries>" -> value(r, x)
                    "set", "put" -> change(app("mapPut", key, x, rest[0], rest[1]), if (name == "put") Value(Rep.NullableRep(v), app("mapGet", key, x, rest[0])) else null)
                    "putPair" -> change(app("mapPut", key, x, AExpr.Proj(rest[0], 1), AExpr.Proj(rest[0], 2)))
                    "remove" -> if (given(1)) change(app("mapRemove", key, x, rest[0]), Value(Rep.NullableRep(v), app("mapGet", key, x, rest[0]))) else null
                    "clear" -> change(app("mapClear", x))
                    else -> null
                }
            }

            is Rep.EntryRep -> when (name) {
                "<get-key>", "component1" -> value(r.key, AExpr.Proj(x, 1))
                "<get-value>", "component2" -> value(r.value, AExpr.Proj(x, 2))
                else -> null
            }

            is Rep.BoxedRep -> when (name) {
                "<get-size>", "count" -> if (given(0)) value(Rep.IntRep, app("aSize", x)) else null
                "isEmpty" -> value(Rep.BoolRep, app("aIsEmpty", x))
                "isNotEmpty" -> value(Rep.BoolRep, app("aIsNotEmpty", x))
                "<get-lastIndex>" -> value(Rep.IntRep, app("aLastIndex", x))
                "get" -> effect(r.element, app("aGet", x, rest[0]))
                "set" -> changeEffect(app("aSet", x, rest[0], rest[1]))
                else -> null
            }

            is Rep.ArrRep -> when (name) {
                "sort" -> if (given(0)) order(r.element.elementRep!!)?.let { change(app("aSort", default(r.element.elementRep), it, x)) } else null
                "fill" -> if (given(1)) change(app("aFillAll", default(r.element.elementRep!!), x, rest[0])) else null
                "sum" -> if (r.element == ArrayElement.INT) value(Rep.IntRep, app("listSum", app("listOfArr", x))) else null
                "contains" -> value(Rep.BoolRep, app("listHas", equality(r.element.elementRep!!)!!, app("listOfArr", x), rest[0]))
                "toTypedArray" -> value(result, x)
                "concatToString", "String" -> if (r.element == ArrayElement.CHAR && given(0)) value(Rep.StringRep, app("sOfChars", x)) else null
                else -> null
            }

            Rep.BuilderRep -> when (name) {
                "append" -> if (!given(1)) null else string(reps[1]!!, rest[0])?.let { Operation(null, Value(r, app("sAppend", x, it)), self = true) }
                "toString" -> value(Rep.StringRep, x)
                "<get-length>", "length" -> value(Rep.IntRep, app("sLength", x))
                "get" -> effect(Rep.CharRep, app("sGet", x, rest[0]))
                "isEmpty" -> value(Rep.BoolRep, app("sIsEmpty", x))
                "isNotEmpty" -> value(Rep.BoolRep, app("not", app("sIsEmpty", x)))
                "reverse" -> Operation(null, Value(r, app("sReverse", x), effectful = true), self = true)
                "deleteCharAt", "deleteAt" -> Operation(null, Value(r, app("sDeleteAt", x, rest[0]), effectful = true), self = true)
                "setLength" -> changeEffect(app("sSetLength", x, rest[0]))
                "clear" -> Operation(null, Value(r, Id("nil")), self = true)
                else -> null
            }

            Rep.StringRep -> when (name) {
                "toCharArray" -> if (given(0)) value(result, app("sToChars", x)) else null
                "toInt" -> if (given(0)) effect(Rep.IntRep, app("sToInt", x)) else null
                "reversed" -> effect(Rep.StringRep, app("sReverse", x))
                else -> null
            }

            Rep.IntRep -> when (name) {
                "not" -> null
                "inc" -> value(r, app("iinc", x))
                "plus" -> value(r, app("iadd", x, rest[0]))
                // The size of an array: `NegativeArraySizeException`, not what a list of that size throws.
                "arraySize" -> effect(r, app("arraySize", x))
                "newListOf" -> effect(result, app("newListOf", x))
                else -> null
            }

            Rep.BoolRep -> if (name == "not") value(r, app("not", x)) else null
            else -> null
        }
    }

    /** `<=` on elements that `sort` orders. */
    private fun order(rep: Rep): AExpr? = when (rep) {
        Rep.IntRep -> Id("ile")
        Rep.CharRep -> Id("cle")
        else -> null
    }

    /** Functions that make a new collection, from the elements of another one or of nothing. */
    private fun builders(name: String, args: List<AExpr?>, reps: List<Rep?>, result: Rep): Operation? {
        fun value(rep: Rep, code: AExpr) = Operation(Value(rep, code))
        if (args.isEmpty()) return empty(name, result)
        val x = args[0] ?: return null
        val xs = elements(reps[0] ?: return null, x) ?: return null
        val e = (xs.rep as Rep.ListRep).element
        val alone = args.drop(1).all { it == null }
        return when (name) {
            "toList", "toMutableList" -> if (alone && result is Rep.ListRep) Operation(xs) else null
            "toSet", "toMutableSet" -> key(e)?.let { k -> Operation(map(xs, Rep.SetRep(e)) { app("linkedSetOf", k, it) }) }
            "toHashSet" -> key(e)?.let { k -> Operation(map(xs, Rep.SetRep(e)) { app("hashSetOf", k, it) }) }
            "joinToString" -> {
                val separator = args.getOrNull(1) ?: Id("(44 :: 32 :: nil : KString)")
                if (args.drop(2).any { it != null }) return null
                when (e) {
                    Rep.StringRep -> Operation(map(xs, Rep.StringRep) { app("sJoin", it, separator) })
                    Rep.IntRep -> Operation(map(xs, Rep.StringRep) { app("intsToString", it, separator) })
                    Rep.CharRep -> Operation(map(xs, Rep.StringRep) { app("charsToString", it, separator) })
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun empty(name: String, result: Rep): Operation? {
        fun value(code: AExpr) = Operation(Value(result, code))
        return when (name) {
            "listOf", "mutableListOf", "arrayListOf", "emptyList", "newList" -> (result as? Rep.ListRep)?.let { value(nil(it.element)) }
            "setOf", "mutableSetOf", "linkedSetOf", "emptySet", "mapOf", "mutableMapOf", "linkedMapOf", "emptyMap", "newMap" -> value(typed("linkedMap", result))
            "hashSetOf", "hashMapOf" -> value(typed("hashMap", result))
            else -> null
        }
    }

    private fun typed(name: String, rep: Rep): AExpr = Id("($name : ${ArendPrinter.inline(rep.type)})")

    /** `ArrayList()`, `HashSet(xs)`, ... of class [fq]. */
    fun constructor(fq: String, args: List<AExpr>, reps: List<Rep>, result: Rep): Value? {
        val from = args.firstOrNull()?.let { elements(reps[0], it) }
        val sized = reps.singleOrNull() == Rep.IntRep
        return when {
            args.size > 1 -> null
            fq == BUILDER -> if (args.isEmpty()) Value(result, Id("(nil : KString)")) else if (reps[0] == Rep.StringRep) Value(result, args[0]) else null
            result is Rep.ListRep -> when {
                args.isEmpty() -> Value(result, nil(result.element))
                sized -> if (fq == "java.util.ArrayDeque") null else Value(result, app("newListOf", args[0]), effectful = true)
                else -> from?.takeIf { it.rep == result }
            }
            args.isEmpty() -> Value(result, typed(if ("Linked" in fq) "linkedMap" else "hashMap", result))
            result is Rep.SetRep && from != null && !sized -> key(result.element)?.let { k ->
                map(from, result) { app(if ("Linked" in fq) "linkedSetOf" else "hashSetFrom", k, it) }
            }
            else -> null
        }
    }

    /** `listOf(a, b)`, `mutableSetOf(a, b)`, `arrayOf(a, b)`, ... */
    fun literalOf(name: String, items: List<AExpr>, result: Rep): AExpr? = when {
        result is Rep.ListRep && name in setOf("listOf", "mutableListOf", "arrayListOf") -> literal(result.element, items)
        result is Rep.SetRep && name in setOf("setOf", "mutableSetOf", "linkedSetOf") -> key(result.element)?.let { app("linkedSetOf", it, literal(result.element, items)) }
        result is Rep.SetRep && name == "hashSetOf" -> key(result.element)?.let { app("hashSetOf", it, literal(result.element, items)) }
        result is Rep.BoxedRep && name == "arrayOf" && result.element.default != Rep.NO_DEFAULT ->
            AExpr.App(Id("aOf"), listOf(AExpr.Implicit(result.element.type), result.element.default, literal(result.element, items)))
        else -> null
    }

    val literals = setOf("listOf", "mutableListOf", "arrayListOf", "setOf", "mutableSetOf", "linkedSetOf", "hashSetOf").map { "kotlin.collections.$it" }.toSet() + "kotlin.arrayOf"
}
