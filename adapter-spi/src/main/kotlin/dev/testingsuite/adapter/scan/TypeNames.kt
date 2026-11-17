package dev.testingsuite.adapter.scan

import java.lang.reflect.GenericArrayType
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import java.lang.reflect.WildcardType
import java.util.jar.JarFile

/** Types as endpoints.yaml writes them: Java syntax with full names, `java.util.List<com.acme.Order>`. */
public object TypeNames {
    /** [type] in Java syntax. A type variable becomes its bound: endpoints.yaml has no type variables. */
    @JvmStatic
    public fun of(type: Type): String = when (type) {
        is Class<*> -> if (type.isArray) of(type.componentType) + "[]" else type.canonicalName ?: type.name
        is ParameterizedType -> of(type.rawType) + type.actualTypeArguments.joinToString(", ", "<", ">") { of(it) }
        is GenericArrayType -> of(type.genericComponentType) + "[]"
        is WildcardType -> when {
            type.lowerBounds.isNotEmpty() -> "? super " + of(type.lowerBounds[0])
            type.upperBounds.isEmpty() || type.upperBounds[0] == Any::class.java -> "?"
            else -> "? extends " + of(type.upperBounds[0])
        }
        is TypeVariable<*> -> of(type.bounds.firstOrNull() ?: Any::class.java)
        else -> type.typeName
    }

    /** `groupId:artifactId` of the jar [type] comes from, or null for a class of a directory (the application's own). */
    @JvmStatic
    public fun artifactOf(type: Class<*>): String? {
        val location = type.protectionDomain?.codeSource?.location ?: return null
        if (!location.path.endsWith(".jar")) return null
        return try {
            JarFile(java.io.File(location.toURI())).use { jar ->
                val poms = jar.entries().asSequence().filter { it.name.startsWith("META-INF/maven/") && it.name.endsWith("/pom.properties") }.toList()
                val pom = poms.singleOrNull() ?: return null
                val properties = java.util.Properties().apply { jar.getInputStream(pom).use { load(it) } }
                "${properties.getProperty("groupId")}:${properties.getProperty("artifactId")}"
            }
        } catch (e: Exception) {
            null
        }
    }
}
