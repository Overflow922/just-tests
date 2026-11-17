package dev.testingsuite.junit5

import org.junit.jupiter.api.extension.ExtendWith

/** Shorthand for `@ExtendWith(TestingSuiteExtension.class)` with the default configuration. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ExtendWith(TestingSuiteExtension::class)
public annotation class TestingSuite
