package dev.testingsuite.spring

import dev.testingsuite.adapter.SuiteFiles
import dev.testingsuite.adapter.scan.EndpointScanner
import dev.testingsuite.adapter.scan.ScanRequest
import dev.testingsuite.adapter.scan.ScanResult
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.util.ClassUtils

/**
 * `scan` for Spring Boot: starts the application the way the tests do (random port, stubs for the exits,
 * no broker), lists its endpoints and stops it.
 */
public class SpringEndpointScanner : EndpointScanner {
    override val adapter: String = "spring"

    override fun accepts(request: ScanRequest): Boolean =
        ClassUtils.isPresent(BOOT_CONFIGURATION, request.classLoader) && applications(request).isNotEmpty()

    override fun scan(request: ScanRequest): ScanResult {
        val candidates = applications(request)
        val application = candidates.singleOrNull() ?: throw IllegalStateException(
            "There are ${candidates.size} Spring Boot applications among the classes: ${candidates.joinToString { it.name }}. " +
                "Set scan.packages in config.yaml to the package of the one under test",
        )
        val files = SuiteFiles.load(request.classLoader).let { SuiteFiles(request.config, it.endpoints) }
        val previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = request.classLoader
        try {
            SpringSuiteLauncher.launch(SuiteSpec(application, emptyList()), files, checkDrift = false).use { suite ->
                val listing = SpringEndpoints.list(suite.application, request.config)
                return ScanResult(listing.groups, listing.warnings, SpringEndpoints.LISTABLE)
            }
        } finally {
            Thread.currentThread().contextClassLoader = previous
        }
    }

    private fun applications(request: ScanRequest): List<Class<*>> {
        @Suppress("UNCHECKED_CAST")
        val annotation = Class.forName(BOOT_CONFIGURATION, false, request.classLoader) as Class<out Annotation>
        return request.classes.asSequence()
            .filter { name -> request.config.scanPackages.isEmpty() || request.config.scanPackages.any { name.startsWith("$it.") } }
            .mapNotNull { name -> runCatching { Class.forName(name, false, request.classLoader) }.getOrNull() }
            .filter { AnnotatedElementUtils.hasAnnotation(it, annotation) && !it.isAnnotation }
            .sortedBy { it.name }
            .toList()
    }

    private companion object {
        const val BOOT_CONFIGURATION = "org.springframework.boot.SpringBootConfiguration"
    }
}
