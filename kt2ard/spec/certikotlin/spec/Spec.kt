// Specifications for kt2ard, in the style of SnaKt's `preconditions { }` / `postconditions { }`,
// except that each condition is an Arend proposition, written in a string. A `Bool` expression is
// read as "is true" (kotlin-shared's `Kt.Base`).
//
// kt2ard adds this file to every compilation. To compile annotated code with plain kotlinc, add
// it to the sources: the functions do nothing at run time.
package certikotlin.spec

/**
 * Conditions the caller guarantees: Arend propositions over the function's parameters (by their
 * names in the generated Arend code) and `heap`, the heap at entry. Must be the first statement of
 * the function body, before any `postconditions`.
 */
@Suppress("UNUSED_PARAMETER")
fun preconditions(vararg arend: String) {}

/**
 * Conditions that hold when the function returns normally: Arend propositions over the
 * parameters, `result`, `heap` (the heap at entry) and `heap'` (the heap at exit). Must come right
 * after `preconditions`, or first.
 */
@Suppress("UNUSED_PARAMETER")
fun postconditions(vararg arend: String) {}

/** Arend definitions used by this file's specifications; kt2ard copies them into the generated module. */
@Target(AnnotationTarget.FILE)
@Retention(AnnotationRetention.SOURCE)
annotation class ArendDefinitions(val text: String)
