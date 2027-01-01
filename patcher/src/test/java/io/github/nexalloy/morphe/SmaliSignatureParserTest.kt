package io.github.nexalloy.morphe

import io.github.nexalloy.morphe.FieldAccessFilter.Companion.parseJvmFieldAccess
import io.github.nexalloy.morphe.MethodCallFilter.Companion.parseJvmMethodCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SmaliSignatureParserTest {
    @Test
    fun `method signature returning a multi-dimensional primitive array is parsed`() {
        val filter = parseJvmMethodCall("Lcom/example/A;->b()[[B")

        assertEquals("Lcom/example/A;", filter.definingClass)
        assertEquals("b", filter.name)
        assertEquals(emptyList<String>(), filter.parameters)
        assertEquals("[[B", filter.returnType)
    }

    @Test
    fun `method signature with mixed parameters and an object array return type is parsed`() {
        val filter = parseJvmMethodCall(
            "Lcom/example/A;->b(I[[JLjava/lang/String;[Z)[[[Ljava/lang/String;"
        )

        assertEquals("Lcom/example/A;", filter.definingClass)
        assertEquals("b", filter.name)
        assertEquals(listOf("I", "[[J", "Ljava/lang/String;", "[Z"), filter.parameters)
        assertEquals("[[[Ljava/lang/String;", filter.returnType)
    }

    @Test
    fun `field signature of a multi-dimensional object array type is parsed`() {
        val filter = parseJvmFieldAccess("Lcom/example/A;->c:[[Ljava/lang/String;")

        assertEquals("Lcom/example/A;", filter.definingClass)
        assertEquals("c", filter.name)
        assertEquals("[[Ljava/lang/String;", filter.type)
    }

    @Test
    fun `field signature of a multi-dimensional primitive array type is parsed`() {
        assertEquals("[[I", parseJvmFieldAccess("Lcom/example/A;->c:[[I").type)
    }

    @Test
    fun `malformed method signatures are rejected`() {
        listOf(
            "Lcom/example/A;->b()",
            "Lcom/example/A;->b()[[",
            "Lcom/example/A;->b()[[Q",
            "Lcom/example/A;->b()[[Ljava/lang/String",
            "Lcom/example/A;->b()B[[",
            "Lcom/example/A;->b()[[BB",
            "Lcom/example/A;->b(Ljava/lang/String)V",
            "Lcom/example/A;->b[[B",
            "com/example/A->b()[[B",
        ).forEach { signature ->
            assertFailsWith<IllegalArgumentException>(signature) { parseJvmMethodCall(signature) }
        }
    }

    @Test
    fun `malformed field signatures are rejected`() {
        listOf(
            "Lcom/example/A;->c:",
            "Lcom/example/A;->c:[[",
            "Lcom/example/A;->c:[[Q",
            "Lcom/example/A;->c:[[Ljava/lang/String",
            "Lcom/example/A;->c:I[[",
            "Lcom/example/A;->c:[[II",
            "Lcom/example/A;->c[[I",
            "com/example/A->c:[[I",
        ).forEach { signature ->
            assertFailsWith<IllegalArgumentException>(signature) { parseJvmFieldAccess(signature) }
        }
    }
}
