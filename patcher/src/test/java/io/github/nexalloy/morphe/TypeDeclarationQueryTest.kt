package io.github.nexalloy.morphe

import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import kotlin.test.Test
import kotlin.test.assertEquals

class TypeDeclarationQueryTest {

    private val typeNames = listOf(
        "this" to null,
        "Lcom/foo/Bar;" to "com.foo.Bar",
        "Z" to "boolean",
        "B" to "byte",
        "C" to "char",
        "S" to "short",
        "I" to "int",
        "F" to "float",
        "J" to "long",
        "D" to "double",
        "V" to "void",
        "[I" to "int[]",
        "[[Lcom/foo/Bar;" to "com.foo.Bar[][]",
        "L" to null,
        "Lcom/foo" to null,
        "/Foo;" to null,
        "Foo" to null,
        "[" to null,
        "[[" to null,
        "[Lcom/foo" to null,
        "[/Foo;" to null,
    )

    // Class name and match type the query uses for a defining class declaration.
    private val definingClasses = listOf(
        "this" to null,
        "Lcom/foo/Bar;" to ("com.foo.Bar" to StringMatchType.Equals),
        "I" to ("int" to StringMatchType.Equals),
        "[I" to ("int[]" to StringMatchType.Equals),
        "Lcom/foo" to ("com.foo" to StringMatchType.StartsWith),
        "/Foo;" to (".Foo" to StringMatchType.EndsWith),
        "Foo" to ("Foo" to StringMatchType.Contains),
        "com/foo" to ("com.foo" to StringMatchType.Contains),
        // DexKit would read a bare primitive name as the primitive type.
        "int" to null,
        "L" to null,
        "[" to null,
        "[Lcom/foo" to null,
        "[/Foo;" to null,
    )

    private fun ClassMatcher?.query() =
        this?.classNameMatcher?.let { it.value to it.matchType }

    @Test
    fun `only complete descriptors are converted to a type name`() {
        for ((declaration, expected) in typeNames) {
            assertEquals(expected, getTypeNameCompat(declaration), declaration)
        }
    }

    @Test
    fun `fingerprint queries the defining class`() {
        for ((declaration, expected) in definingClasses) {
            val matcher = Fingerprint(definingClass = declaration).buildMethodMatcher()
            assertEquals(expected, matcher.classMatcher.query(), declaration)
        }
    }

    @Test
    fun `method call filter queries the defining class`() {
        for ((declaration, expected) in definingClasses) {
            val matcher = MethodMatcher()
            with(matcher) { methodCall(definingClass = declaration).addQuery() }
            val invoked = matcher.invokeMethodsMatcher!!.methodsMatcher!!.single()
            assertEquals(expected, invoked.classMatcher.query(), declaration)
        }
    }

    @Test
    fun `field access filter queries the defining class`() {
        for ((declaration, expected) in definingClasses) {
            val matcher = MethodMatcher()
            with(matcher) { fieldAccess(definingClass = declaration, name = "a").addQuery() }
            val field = matcher.usingFieldsMatcher!!.single().matcher!!
            assertEquals(expected, field.classMatcher.query(), declaration)
        }
    }
}
