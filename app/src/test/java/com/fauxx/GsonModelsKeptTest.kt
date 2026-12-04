package com.fauxx

import java.io.File
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Every class Gson reads or writes by field name must keep its field names in release builds.
 *
 * R8 renames fields in the minified release build, and Gson then parses each field it cannot find
 * to null without an error. Debug builds and unit tests do not run R8, so the bug shows only in the
 * shipped app: the bundled blocklist (v0.2.6), the demographic tables (#49) and the device catalog
 * (fixed in v0.10.0, broken since v0.6.0) all broke that way.
 *
 * This finds the classes from the sources: each `X::class.java` or `Array<X>::class.java` passed to
 * `fromJson`, and each type named in a `TypeToken<...>`, then every app class reachable through
 * their fields (a `List<DeviceTemplate>` field reaches DeviceTemplate). Each must be annotated
 * `@Keep` or named by a `-keep` rule in proguard-rules.pro. Enums are left out: Gson reads them by
 * `name()`, which R8 does not change.
 */
class GsonModelsKeptTest {

    private val sourceRoot = File("src/main/java")
    private val proguardRules = File("proguard-rules.pro").readText()

    private class Declaration(val packageName: String, val file: File, val line: Int, val topLevel: List<String>)

    private val sources: Map<File, List<String>> by lazy {
        sourceRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.associateWith { it.readLines() }
    }

    /** Where each class is declared in the app's sources, by simple name. */
    private val declarations: Map<String, List<Declaration>> by lazy {
        val found = mutableMapOf<String, MutableList<Declaration>>()
        for ((file, lines) in sources) {
            val packageName = lines.firstOrNull { it.startsWith("package ") }?.removePrefix("package ")?.trim() ?: continue
            val topLevel = lines.filter { it.isNotEmpty() && !it[0].isWhitespace() }
                .mapNotNull { CLASS_DECLARATION.find(it)?.groupValues?.get(1) }
            lines.forEachIndexed { index, line ->
                CLASS_DECLARATION.find(line)?.let { match ->
                    found.getOrPut(match.groupValues[1]) { mutableListOf() } += Declaration(packageName, file, index, topLevel)
                }
            }
        }
        found
    }

    /** The simple names of the types handed to Gson in the app's sources. */
    private fun gsonRoots(): Set<String> {
        val roots = mutableSetOf<String>()
        for (lines in sources.values) {
            val text = lines.joinToString("\n")
            FROM_JSON_CLASS.findAll(text).forEach { roots += it.groupValues[1] }
            TYPE_TOKEN.findAll(text).forEach { token ->
                TYPE_NAME.findAll(token.groupValues[1]).forEach { roots += it.value }
            }
        }
        return roots
    }

    /** The app class [simpleName] names, loaded, or null for a library or platform type. */
    private fun appClass(simpleName: String): Pair<Class<*>, Declaration>? {
        for (declaration in declarations[simpleName].orEmpty()) {
            val candidates = listOf("${declaration.packageName}.$simpleName") +
                declaration.topLevel.filter { it != simpleName }.map { "${declaration.packageName}.$it\$$simpleName" }
            for (name in candidates) {
                val loaded = runCatching { Class.forName(name, false, javaClass.classLoader) }.getOrNull()
                if (loaded != null) return loaded to declaration
            }
        }
        return null
    }

    private fun appClassesIn(type: Type, into: MutableSet<Class<*>>) {
        when (type) {
            is Class<*> -> when {
                type.isArray -> appClassesIn(type.componentType, into)
                type.name.startsWith("com.fauxx.") && !type.isEnum -> into += type
            }
            is ParameterizedType -> {
                appClassesIn(type.rawType, into)
                type.actualTypeArguments.forEach { appClassesIn(it, into) }
            }
            is GenericArrayType -> appClassesIn(type.genericComponentType, into)
            is WildcardType -> type.upperBounds.forEach { appClassesIn(it, into) }
        }
    }

    /** [roots] and every app class reachable through their instance fields. */
    private fun reachable(roots: Collection<Class<*>>): Set<Class<*>> {
        val seen = mutableSetOf<Class<*>>()
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (!seen.add(next)) continue
            next.declaredFields
                .filterNot { Modifier.isStatic(it.modifiers) || Modifier.isTransient(it.modifiers) || it.isSynthetic }
                .forEach { field ->
                    val found = mutableSetOf<Class<*>>()
                    appClassesIn(field.genericType, found)
                    found.filterNot { it in seen }.forEach(queue::addLast)
                }
        }
        return seen
    }

    private fun isKept(type: Class<*>): Boolean {
        val name = type.name.replace('$', '.')
        val packageRule = Regex("""-keep\s+class\s+${Regex.escape(type.`package`.name)}\.\*\*""")
        val classRule = Regex("""-keep\s+class\s+${Regex.escape(name)}\s*\{""")
        if (packageRule.containsMatchIn(proguardRules) || classRule.containsMatchIn(proguardRules)) return true
        val declaration = declarations[type.simpleName].orEmpty().firstOrNull { it.packageName == type.`package`.name }
            ?: return false
        // The annotations directly above the declaration, past any other annotation lines.
        val lines = sources.getValue(declaration.file)
        var index = declaration.line
        if (KEEP.containsMatchIn(lines[index].substringBefore("class "))) return true
        while (--index >= 0) {
            val above = lines[index].trim()
            if (!above.startsWith("@")) break
            if (KEEP.matches(above)) return true
        }
        return false
    }

    @Test
    fun `every class Gson reads by field name is kept from R8 renaming`() {
        val roots = gsonRoots().mapNotNull(::appClass).map { it.first }
        assertTrue("found no Gson model classes; the source scan is broken", roots.size >= 10)
        val unkept = reachable(roots).filterNot(::isKept).map { it.name }.sorted()
        if (unkept.isNotEmpty()) {
            fail(
                "Gson reads these classes by field name, but nothing keeps their fields from R8, so they " +
                    "parse to null in release builds. Annotate each with @Keep:\n" + unkept.joinToString("\n")
            )
        }
    }

    @Test
    fun `the device catalog classes are among the Gson models`() {
        val names = reachable(gsonRoots().mapNotNull(::appClass).map { it.first }).map { it.name }
        listOf(
            "com.fauxx.data.device.DeviceCatalog",
            "com.fauxx.data.device.DeviceTemplate",
            "com.fauxx.data.device.Brand",
        ).forEach { assertTrue("$it not found as a Gson model", it in names) }
    }

    private companion object {
        val CLASS_DECLARATION = Regex("""^\s*(?:(?:public|internal|private|protected|data|open|sealed|abstract|inner)\s+)*class\s+(\w+)""")
        val FROM_JSON_CLASS = Regex("""fromJson\((?:[^()]|\([^()]*\))*?,\s*(?:Array<)?(\w+)>?::class\.java""")
        val TYPE_TOKEN = Regex("""TypeToken<(.+?)>\s*\(\)""")
        val TYPE_NAME = Regex("""\b[A-Z]\w*""")
        val KEEP = Regex("""@(?:androidx\.annotation\.)?Keep\b""")
    }
}
