package dev.testingsuite.adapter.scan

import dev.testingsuite.model.Config
import dev.testingsuite.model.Group
import dev.testingsuite.model.Kind

/**
 * Lists the endpoints of an application, for `scan` and for the drift check at the start of the tests. An adapter
 * implements it and lists it in `META-INF/services/dev.testingsuite.adapter.scan.EndpointScanner`.
 *
 * The scanner sees what the running application has: its REST handlers and listeners (entry points). Calls the
 * application makes are mostly invisible to it; those go into endpoints.yaml by hand (`origin: manual`).
 */
public interface EndpointScanner {
    /** The name written into endpoints.yaml as `adapter`: `spring`. */
    public val adapter: String

    /** Whether one of [ScanRequest.classes] is an application of this adapter's framework. */
    public fun accepts(request: ScanRequest): Boolean

    /** Starts the application, lists its endpoints, stops it. */
    public fun scan(request: ScanRequest): ScanResult
}

public class ScanRequest(
    /** The classes of the application (the main output directory, not the jars): where its main class is looked for. */
    public val classes: List<String>,
    public val config: Config,
    public val classLoader: ClassLoader,
)

public class ScanResult(
    /** Found groups, `origin: scan`, each with its source class. */
    public val groups: List<Group>,
    /** What the scanner saw but could not put into endpoints.yaml, for the report. */
    public val warnings: List<String>,
    /** The kinds and protocols the scanner lists completely; only these are compared in the drift check. */
    public val listable: Set<Pair<Kind, String>>,
)
