package io.github.nexalloy.morphe

import java.lang.reflect.Method
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class InstanceOfFilterTest {
    private val type = "Lcom/example/Foo;"
    private val location = InstructionLocation.MatchAfterImmediately()

    private fun assertInstanceOf(filter: InstructionFilter) {
        assertIs<InstanceOfFilter>(filter)
        assertEquals(Opcode.INSTANCE_OF, filter.opcode)
        assertEquals(type, filter.type())
    }

    private fun assertCheckCast(filter: Any?) {
        assertIs<CheckCastFilter>(filter)
        assertEquals(Opcode.CHECK_CAST, filter.opcode)
        assertEquals(type, filter.type())
    }

    @Test
    fun `instanceOf with a string type matches INSTANCE_OF`() {
        assertInstanceOf(instanceOf(type))
        assertInstanceOf(instanceOf(type, location))
    }

    @Test
    fun `instanceOf with a lambda type matches INSTANCE_OF`() {
        assertInstanceOf(instanceOf({ type }))
        assertInstanceOf(instanceOf({ type }, location))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `deprecated instanceOf with a string type matches INSTANCE_OF`() {
        assertInstanceOf(instanceOf(type, StringComparisonType.EQUALS))
        assertInstanceOf(instanceOf(type, StringComparisonType.EQUALS, location))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `deprecated instanceOf with a lambda type matches INSTANCE_OF`() {
        assertInstanceOf(instanceOf({ type }, StringComparisonType.EQUALS))
        assertInstanceOf(instanceOf({ type }, StringComparisonType.EQUALS, location))
    }

    @Test
    fun `checkCast matches CHECK_CAST`() {
        assertCheckCast(checkCast(type))
        assertCheckCast(checkCast({ type }))
    }

    // Published bundles link against these exact descriptors, return type included.
    @Test
    fun `old JVM descriptors returning CheckCastFilter still exist and work`() {
        val string = String::class.java
        val lambda = Function0::class.java
        val comparison = StringComparisonType::class.java
        val lambdaValue = { type }

        val oldOverloads = listOf(
            listOf(lambda) to listOf(lambdaValue),
            listOf(string, comparison) to listOf(type, StringComparisonType.EQUALS),
            listOf(lambda, comparison) to listOf(lambdaValue, StringComparisonType.EQUALS),
        )
        for ((types, values) in oldOverloads) {
            val method = findCheckCastMethod("instanceOf", types + InstructionLocation::class.java)
            val filter = method.invoke(null, *values.toTypedArray(), location)
            assertCheckCast(filter)
            assertEquals(location, (filter as CheckCastFilter).location)

            val defaultMethod = findCheckCastMethod(
                "instanceOf\$default",
                types + listOf(InstructionLocation::class.java, Int::class.java, Any::class.java),
            )
            // The mask bit of the last parameter selects the default location.
            val mask = 1 shl types.size
            assertCheckCast(defaultMethod.invoke(null, *values.toTypedArray(), null, mask, null))
        }
    }

    private fun findCheckCastMethod(name: String, parameterTypes: List<Class<*>>): Method =
        assertNotNull(
            Class.forName("io.github.nexalloy.morphe.InstructionFilterKt").declaredMethods.find {
                it.name == name &&
                    it.returnType == CheckCastFilter::class.java &&
                    it.parameterTypes.toList() == parameterTypes
            },
            "Missing $name(${parameterTypes.joinToString { it.name }}): CheckCastFilter",
        )
}
