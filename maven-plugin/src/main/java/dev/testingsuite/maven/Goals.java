package dev.testingsuite.maven;

import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugins.annotations.Execute;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/** The goals. Each is one command of the tools; what they do is described in docs/schema/README.md. */
final class Goals {
    private Goals() {
    }

    /**
     * Sets up a suite: config.yaml with the defaults as comments (if there is none), then scan and generate.
     * Compiles the application first; the tests need not compile yet.
     */
    @Mojo(name = "init", requiresDependencyResolution = ResolutionScope.TEST, threadSafe = true)
    @Execute(phase = LifecyclePhase.PROCESS_TEST_RESOURCES)
    public static final class Init extends ToolMojo {
        @Override
        protected String command() {
            return "init";
        }
    }

    /**
     * Starts the application, lists its endpoints and updates endpoints.yaml: what is new is added, what changed is
     * updated, what is gone is removed. Names, notes and manual entries are kept.
     */
    @Mojo(name = "scan", requiresDependencyResolution = ResolutionScope.TEST, threadSafe = true)
    @Execute(phase = LifecyclePhase.PROCESS_TEST_RESOURCES)
    public static final class Scan extends ToolMojo {
        @Override
        protected String command() {
            return "scan";
        }
    }

    /** Writes the drivers, the stubs and the copy facade of endpoints.yaml into the generated package of the test sources. */
    @Mojo(name = "generate", requiresDependencyResolution = ResolutionScope.TEST, threadSafe = true)
    @Execute(phase = LifecyclePhase.PROCESS_TEST_RESOURCES)
    public static final class Generate extends ToolMojo {
        @Override
        protected String command() {
            return "generate";
        }
    }

    /**
     * Fails the build if endpoints.yaml breaks a rule, names a type that is not on the class path, or does not match
     * the generated classes that are committed. Bound to the build, before the tests are compiled:
     *
     * <pre>{@code
     * <execution><goals><goal>check</goal></goals></execution>
     * }</pre>
     */
    @Mojo(name = "check", defaultPhase = LifecyclePhase.PROCESS_TEST_RESOURCES, requiresDependencyResolution = ResolutionScope.TEST, threadSafe = true)
    public static final class Check extends ToolMojo {
        @Parameter(defaultValue = "${session}", readonly = true, required = true)
        private MavenSession session;

        @Override
        protected String command() {
            return "check";
        }

        /**
         * A build that runs init, scan or generate is about to change what check would compare: checking the old
         * state first would only fail the very build that fixes it.
         */
        @Override
        protected boolean skipBecause(StringBuilder why) {
            for (String goal : session.getGoals()) {
                if (goal.contains("testing-suite") && (goal.endsWith(":init") || goal.endsWith(":scan") || goal.endsWith(":generate"))) {
                    why.append(goal).append(" runs in this build");
                    return true;
                }
            }
            return false;
        }
    }
}
