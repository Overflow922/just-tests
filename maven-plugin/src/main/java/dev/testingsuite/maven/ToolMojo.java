package dev.testingsuite.maven;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * Runs one command of the tools ({@code dev.testingsuite.tooling.Main}) in a new JVM whose class path is the test
 * class path of the project: the tools see the application and its DTOs the way the tests do, and nothing of
 * Maven's own class path gets in the way. The same JVM runs locally and in Jenkins.
 */
abstract class ToolMojo extends AbstractMojo {
    private static final String TOOLS_GROUP = "dev.testingsuite";

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${plugin}", readonly = true, required = true)
    private PluginDescriptor plugin;

    /** Where config.yaml and endpoints.yaml are. */
    @Parameter(property = "testing-suite.files", defaultValue = "${project.basedir}/src/test/resources/testing-suite")
    private File files;

    /** The test sources the generated package goes into. */
    @Parameter(property = "testing-suite.sources", defaultValue = "${project.build.testSourceDirectory}")
    private File sources;

    /** The application's own classes, where scan looks for its main class. */
    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true)
    private File classes;

    /** Options of the JVM the tools run in, such as {@code -Xmx1g}. */
    @Parameter(property = "testing-suite.jvmArgs")
    private List<String> jvmArgs = new ArrayList<>();

    @Parameter(property = "testing-suite.skip", defaultValue = "false")
    private boolean skip;

    /** The command of the tools: init, scan, generate or check. */
    protected abstract String command();

    /** Whether this goal has nothing to do in this build; if so, [why] says why. */
    protected boolean skipBecause(StringBuilder why) {
        return false;
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        StringBuilder why = new StringBuilder();
        if ("pom".equals(project.getPackaging())) {
            why.append("a project of packaging pom has no tests");
        }
        if (skip || why.length() > 0 || skipBecause(why)) {
            getLog().info("testing-suite:" + command() + " is skipped" + (why.length() > 0 ? ": " + why : ""));
            return;
        }
        Path work = Path.of(project.getBuild().getDirectory(), "testing-suite");
        List<String> commandLine = new ArrayList<>();
        commandLine.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        commandLine.addAll(jvmArgs);
        // the tools print UTF-8 whatever the console of the machine uses (JDK 17 knows only the sun. property)
        commandLine.add("-Dstdout.encoding=UTF-8");
        commandLine.add("-Dsun.stdout.encoding=UTF-8");
        commandLine.add("-Dfile.encoding=UTF-8");
        commandLine.add("-cp");
        commandLine.add(pathingJar(work).toString());
        commandLine.add("dev.testingsuite.tooling.Main");
        commandLine.add(command());
        commandLine.add("--files");
        commandLine.add(files.getPath());
        commandLine.add("--sources");
        commandLine.add(sources.getPath());
        commandLine.add("--classes");
        commandLine.add(classes.getPath());

        int code = run(commandLine);
        if (code == 1) {
            throw new MojoFailureException("testing-suite:" + command() + " found problems, they are listed above");
        }
        if (code != 0) {
            throw new MojoExecutionException("testing-suite:" + command() + " failed with exit code " + code + ", see above");
        }
    }

    /**
     * A jar that holds nothing but the class path in its manifest. A command line with the class path of a Spring
     * Boot application can be longer than Windows allows; a manifest has no such limit.
     */
    private Path pathingJar(Path work) throws MojoExecutionException {
        Set<String> entries = new LinkedHashSet<>();
        try {
            for (String element : project.getTestClasspathElements()) {
                entries.add(uri(Path.of(element)));
            }
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("The test class path of the project is not resolved", e);
        }
        // the tools themselves, after the project: the project's versions of shared libraries win
        for (Artifact artifact : plugin.getArtifacts()) {
            if (TOOLS_GROUP.equals(artifact.getGroupId()) && artifact.getFile() != null) {
                entries.add(uri(artifact.getFile().toPath()));
            }
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, String.join(" ", entries));
        Path jar = work.resolve("classpath.jar");
        try {
            Files.createDirectories(work);
            try (OutputStream out = Files.newOutputStream(jar); JarOutputStream ignored = new JarOutputStream(out, manifest)) {
                // the manifest is all there is
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot write " + jar, e);
        }
        return jar;
    }

    /** A class path entry of a manifest: a URL, and a directory ends with a slash. */
    private static String uri(Path path) {
        String uri = path.toAbsolutePath().toUri().toString();
        return Files.isDirectory(path) || (!Files.exists(path) && !uri.endsWith(".jar")) ? (uri.endsWith("/") ? uri : uri + "/") : uri;
    }

    private int run(List<String> commandLine) throws MojoExecutionException {
        getLog().debug("testing-suite: " + String.join(" ", commandLine));
        try {
            Process process = new ProcessBuilder(commandLine).directory(project.getBasedir()).redirectErrorStream(true).start();
            process.getOutputStream().close();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("problem: ")) {
                        getLog().error(line.substring("problem: ".length()));
                    } else if (line.startsWith("note: ")) {
                        getLog().warn(line.substring("note: ".length()));
                    } else {
                        getLog().info(line);
                    }
                }
            }
            return process.waitFor();
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot start " + commandLine.get(0), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Interrupted", e);
        }
    }
}
