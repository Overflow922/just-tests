package dev.testingsuite.tooling

import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * `java -cp <test classpath of the project> dev.testingsuite.tooling.Main <command> [options]`: what the Maven
 * plugin runs. The test classpath is what makes the tools see the application and its DTOs as the tests do.
 *
 * Commands: `init`, `scan`, `generate`, `check`. Options (paths of a Maven project by default):
 * `--files src/test/resources/testing-suite`, `--sources src/test/java`, `--classes target/classes`.
 */
public object Main {
    @JvmStatic
    public fun main(args: Array<String>) {
        val code = try {
            run(args)
        } catch (e: Throwable) {
            System.out.println("problem: ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace(System.out)
            2
        }
        System.out.flush()
        // the scanned application may leave threads behind
        exitProcess(code)
    }

    internal fun run(args: Array<String>): Int {
        val command = args.firstOrNull() ?: return usage()
        val options = HashMap<String, String>()
        var i = 1
        while (i < args.size) {
            val name = args[i].removePrefix("--")
            val value = args.getOrNull(i + 1) ?: return usage()
            options[name] = value
            i += 2
        }
        val layout = Layout(
            Path.of(options.remove("files") ?: "src/test/resources/testing-suite"),
            Path.of(options.remove("sources") ?: "src/test/java"),
            Path.of(options.remove("classes") ?: "target/classes"),
        )
        if (options.isNotEmpty()) return usage()
        val tool = Tool(layout, Thread.currentThread().contextClassLoader ?: Main::class.java.classLoader, System.out)
        return when (command) {
            "init" -> tool.init()
            "scan" -> tool.scan()
            "generate" -> tool.generate()
            "check" -> tool.check()
            else -> usage()
        }
    }

    private fun usage(): Int {
        System.out.println("usage: init|scan|generate|check [--files dir] [--sources dir] [--classes dir]")
        return 2
    }
}
