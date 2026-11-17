package dev.testingsuite.spring

/** What a test run asks of the adapter. Equal specs share one running application. */
internal data class SuiteSpec(
    val application: Class<*>,
    val properties: List<String>,
) {
    companion object {
        fun of(annotation: SpringSuite): SuiteSpec = SuiteSpec(annotation.application.java, annotation.properties.toList())
    }
}
