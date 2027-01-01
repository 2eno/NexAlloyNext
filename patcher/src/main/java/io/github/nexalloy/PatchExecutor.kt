@file:OptIn(DexKitExperimentalApi::class)

package io.github.nexalloy

import android.app.Application
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface
import io.github.nexalloy.morphe.Fingerprint
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.DexKitCacheBridge
import org.luckypray.dexkit.annotations.DexKitExperimentalApi
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.wrap.DexClass
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod
import java.lang.reflect.Constructor
import java.lang.reflect.Member
import java.lang.reflect.Method
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KProperty
import kotlin.reflect.KProperty0

typealias FindFunc = DexKitBridge.() -> Any
typealias FindClassFunc = DexKitBridge.() -> ClassData
typealias FindMethodFunc = DexKitBridge.() -> MethodData
typealias FindMethodListFunc = DexKitBridge.() -> List<MethodData>
typealias FindFieldFunc = DexKitBridge.() -> FieldData
typealias FindFieldListFunc = DexKitBridge.() -> List<FieldData>

fun patch(
    name: String = "",
    description: String = "",
    use: Boolean = true,
    func: PatchExecutor.() -> Unit
) =
    Patch(name, description, use, func)

class Patch(
    val name: String,
    val description: String,
    val use: Boolean,
    val run: PatchExecutor.() -> Unit
)

abstract class IHook(val xposed: XposedInterface) : XposedInterface by xposed {
    abstract val classLoader: ClassLoader

    fun DexMethod.hookMethod(callback: XC_MethodHook) {
        toMember().hookMethod(callback)
    }

    fun DexMethod.hookMethod(block: HookDsl<IHookCallback>.() -> Unit) {
        toMember().hookMethod(block)
    }

    fun DexClass.toClass() = getInstance(classLoader)
    fun DexMethod.toMethod(): Method {
        var clz = classLoader.loadClass(className)
        do {
            return XposedHelpers.findMethodExactIfExists(clz, name, *paramTypeNames.toTypedArray())
                ?: continue
        } while (clz.superclass.also { clz = it } != null)
        throw NoSuchMethodException("Method $this not found")
    }

    fun DexMethod.toConstructor(): Constructor<*> {
        var clz = classLoader.loadClass(className)
        do {
            return XposedHelpers.findConstructorExactIfExists(clz, *paramTypeNames.toTypedArray())
                ?: continue
        } while (clz.superclass.also { clz = it } != null)
        throw NoSuchMethodException("Method $this not found")
    }

    fun DexMethod.toMember(): Member {
        return when {
            isMethod -> toMethod()
            isConstructor -> toConstructor()
            else -> throw NotImplementedError()
        }
    }

    fun DexField.toField() = getFieldInstance(classLoader)

    override fun getApiVersion(): Int = xposed.apiVersion
}

class DependedHookFailedException(
    subHookName: String, exception: Throwable
) : Exception("Depended hook $subHookName failed.", exception)

/**
 * Bookkeeping for patch execution: every patch runs at most once, and a failed patch is remembered so
 * that patches depending on it fail right away instead of running it (and logging its failure) again.
 */
internal class PatchTracker(
    private val isEnabled: (Patch) -> Boolean,
    private val runPatch: (Patch) -> Unit,
    private val onFailure: (Throwable) -> Unit,
) {
    private val appliedPatches = mutableSetOf<Patch>()
    private val failures = mutableMapOf<Patch, Throwable>()
    val failedPatches = mutableListOf<Patch>()

    fun execute(patches: Array<Patch>) {
        patches.forEach { hook ->
            if (hook in appliedPatches || hook in failures) return@forEach
            if (!isEnabled(hook)) return@forEach
            runOnce(hook)
        }
    }

    fun dependsOn(vararg patches: Patch) {
        patches.forEach { hook ->
            if (hook in appliedPatches) return@forEach
            failures[hook]?.let { throw DependedHookFailedException(hook.name, it) }
            runOnce(hook)
            failures[hook]?.let { throw DependedHookFailedException(hook.name, it) }
        }
    }

    /** Runs [hook] and records the outcome; failures are logged and recorded, never thrown. */
    private fun runOnce(hook: Patch) {
        runCatching { runPatch(hook) }.onSuccess {
            appliedPatches.add(hook)
        }.onFailure { err ->
            onFailure(err)
            failures[hook] = err
            failedPatches.add(hook)
        }
    }
}

// All fingerprints of a bundle share one DexKit cache, so keys include the declaring scope.
internal fun fingerprintCacheKey(fingerprint: Fingerprint): String {
    // Checked explicitly, because anonymous classes have a javaClass.name too.
    checkNotNull(fingerprint::class.simpleName) { "Anonymous Fingerprint has no cache key" }
    return fingerprint.javaClass.name
}

internal fun propertyCacheKey(property: KProperty<*>): String {
    val owner = (property as? CallableReference)?.owner as? ClassBasedDeclarationContainer
        ?: return property.name
    return "${owner.jClass.name}.${property.name}"
}

/**
 * Applies the patches of one [PatchBundle] to the hooked app.
 *
 * Patches run as extension functions of this class, so everything here is available inside `patch { }`.
 */
class PatchExecutor(
    val appContext: Application,
    val lpparam: XposedModuleInterface.PackageReadyParam,
    xposed: XposedInterface,
    /** The bundle the executed patches come from. */
    val bundle: BundleInfo,
    private val dexkit: DexKitCacheBridge.RecyclableBridge,
) : IHook(xposed) {
    override val classLoader = lpparam.classLoader

    private val patchPreferences = xposed.getRemotePreferences(lpparam.packageName)

    private val tracker = PatchTracker(
        isEnabled = { patchPreferences.getBoolean(patchPreferenceKey(bundle.id, it.name), it.use) },
        runPatch = { it.run(this) },
        onFailure = { XposedBridge.log(it) },
    )

    internal val failedPatches get() = tracker.failedPatches

    internal fun executePatches(patches: Array<Patch>) = tracker.execute(patches)

    internal fun closeDexKit() = dexkit.close()

    fun dependsOn(vararg patches: Patch) = tracker.dependsOn(*patches)

    val KProperty0<FindMethodFunc>.dexMethod
        get() = getDexMethod(propertyCacheKey(this), this.get())

    val KProperty0<FindMethodFunc>.method
        get() = dexMethod.toMethod()

    val KProperty0<FindMethodFunc>.constructor
        get() = dexMethod.toConstructor()

    val KProperty0<FindMethodFunc>.member
        get() = dexMethod.toMember()

    val KProperty0<FindMethodFunc>.memberOrNull
        get() = runCatching { this.member }.getOrNull()

    fun KProperty0<FindMethodFunc>.hookMethod(block: HookDsl<IHookCallback>.() -> Unit) {
        dexMethod.hookMethod(block)
    }

    fun KProperty0<FindMethodFunc>.hookMethod(callback: XC_MethodHook) {
        dexMethod.hookMethod(callback)
    }

    val KProperty0<FindMethodListFunc>.dexMethodList
        get() = getDexMethods(propertyCacheKey(this), this.get())

    val KProperty0<FindFieldListFunc>.dexFieldList
        get() = getDexFields(propertyCacheKey(this), this.get())

    val KProperty0<FindFieldFunc>.dexField
        get() = getDexField(propertyCacheKey(this), this.get())

    val KProperty0<FindFieldFunc>.field
        get() = dexField.toField()

    val KProperty0<FindFieldFunc>.declaredClass
        get() = classLoader.loadClass(dexField.declaredClassName)

    val KProperty0<FindFieldFunc>.type
        get() = classLoader.loadClass(dexField.className)

    val KProperty0<FindClassFunc>.dexClass
        get() = getDexClass(propertyCacheKey(this), this.get())

    val KProperty0<FindClassFunc>.clazz
        get() = dexClass.toClass()

    // Fingerprint object extensions

    private val Fingerprint.cacheKey
        get() = fingerprintCacheKey(this)

    fun Fingerprint.hookMethod(block: HookDsl<IHookCallback>.() -> Unit) {
        getDexMethod(cacheKey) { this@hookMethod.run() }.hookMethod(block)
    }

    fun Fingerprint.hookMethod(callback: XC_MethodHook) {
        getDexMethod(cacheKey) { this@hookMethod.run() }.hookMethod(callback)
    }

    val Fingerprint.dexMethod get() = getDexMethod(cacheKey) { this@dexMethod.run() }

    val Fingerprint.member get() = dexMethod.toMember()

    val Fingerprint.memberOrNull get() = runCatching { this.member }.getOrNull()

    val Fingerprint.method get() = dexMethod.toMethod()

    val Fingerprint.declaredClass get() = classLoader.loadClass(dexMethod.declaredClassName)

    val Fingerprint.constructor get() = dexMethod.toConstructor()

    private inline fun <reified T : Any> wrapFind(
        key: String,
        crossinline funcFunc: DexKitBridge.() -> T,
        crossinline serializer: (T) -> String
    ): DexKitBridge.() -> T? {
        return {
            try {
                funcFunc().also { PatcherLog.info { "$key Matches: ${serializer(it)}" } }
            } catch (e: Exception) {
                PatcherLog.info(e) { "Fingerprint $key Not Found" }
                null
            }
        }
    }

    private inline fun <reified T : Any> wrapFindList(
        key: String,
        crossinline funcFunc: DexKitBridge.() -> List<T>,
        crossinline serializer: (T) -> String
    ): DexKitBridge.() -> List<T> {
        return {
            try {
                funcFunc().also {
                    PatcherLog.info { "$key Matches: ${it.joinToString { serializer(it) }}" }
                }
            } catch (e: Exception) {
                PatcherLog.info(e) { "Fingerprint $key Not Found" }
                emptyList()
            }
        }
    }

    private inline fun getDexClass(
        key: String, crossinline findFunc: DexKitBridge.() -> ClassData
    ): DexClass = checkNotNull(dexkit.getClassDirectOrNull(key, wrapFind(key, findFunc) { it.descriptor })) {
        "Fingerprint not found: $key"
    }

    private inline fun getDexMethod(
        key: String, crossinline findFunc: DexKitBridge.() -> MethodData
    ): DexMethod = checkNotNull(dexkit.getMethodDirectOrNull(key, wrapFind(key, findFunc) { it.descriptor })) {
        "Fingerprint not found: $key"
    }

    private inline fun getDexField(
        key: String, crossinline findFunc: DexKitBridge.() -> FieldData
    ): DexField = checkNotNull(dexkit.getFieldDirectOrNull(key, wrapFind(key, findFunc) { it.descriptor })) {
        "Fingerprint not found: $key"
    }

    private inline fun getDexMethods(
        key: String, crossinline findFunc: DexKitBridge.() -> List<MethodData>
    ): List<DexMethod> = dexkit.getMethodsDirectOrEmpty(
        key, wrapFindList(key, findFunc) { it.descriptor })

    private inline fun getDexFields(
        key: String, crossinline findFunc: DexKitBridge.() -> List<FieldData>
    ): List<DexField> = dexkit.getFieldsDirectOrEmpty(
        key, wrapFindList(key, findFunc) { it.descriptor })
}
