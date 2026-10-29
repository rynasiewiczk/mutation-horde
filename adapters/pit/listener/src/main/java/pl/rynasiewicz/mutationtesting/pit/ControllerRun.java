package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;
import org.pitest.classpath.ClassPath;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.engine.MutationDetails;

/**
 * The run's settings and shared state in PIT's main process, from PIT's free-form plugin
 * properties: `eventsFile`, `reportPath`, `workspaceRoot`, `target` (comma-separated
 * workspace-relative files or directories; empty means everything) and `excludeDescriptions`
 * (a regex over mutant descriptions).
 */
final class ControllerRun {
  private static ControllerRun current;

  final Path eventsFile;
  final Path reportPath;
  final Path workspaceRoot;
  private final List<String> targets;
  private final String excludeDescriptions;
  private final Collection<Path> sourceDirs;
  private final ClassPath classPath;
  private final Map<String, List<String>> sources = new HashMap<>();
  private final Map<String, Smap> smaps = new HashMap<>();

  ControllerRun(Properties props, Collection<Path> sourceDirs, ClassPath classPath) {
    this.eventsFile = Path.of(required(props, "eventsFile"));
    this.reportPath = Path.of(required(props, "reportPath"));
    this.workspaceRoot = Path.of(required(props, "workspaceRoot")).toAbsolutePath().normalize();
    this.targets = Arrays.stream(props.getProperty("target", "").split(","))
        .map(String::trim).filter(t -> !t.isEmpty()).map(t -> t.replaceAll("/+$", ""))
        .collect(Collectors.toList());
    String exclude = props.getProperty("excludeDescriptions", "");
    this.excludeDescriptions = exclude.isEmpty() ? null : exclude;
    this.sourceDirs = sourceDirs;
    this.classPath = classPath;
  }

  private static String required(Properties props, String key) {
    String value = props.getProperty(key);
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException("PIT plugin property '" + key + "' is required by the"
          + " mutation controller listener (pluginConfiguration / features)");
    }
    return value;
  }

  /** One per PIT main process; the first caller truncates the events file. */
  static synchronized ControllerRun open(ReportOptions options) {
    if (current == null) {
      current = new ControllerRun(options.getFreeFormProperties(), options.getSourcePaths(),
          options.getClassPath());
      try {
        Files.createDirectories(current.eventsFile.toAbsolutePath().getParent());
        Files.writeString(current.eventsFile, "");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return current;
  }

  synchronized void emit(String json) {
    try {
      Files.writeString(eventsFile, json + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Whether the mutant is in the run: inside a target and not excluded by description. */
  boolean keeps(MutationDetails d) {
    if (excludeDescriptions != null && d.getDescription().matches(excludeDescriptions)) return false;
    if (targets.isEmpty()) return true;
    String path = path(d);
    return targets.stream().anyMatch(t -> path.equals(t) || path.startsWith(t + "/"));
  }

  /** Workspace-relative `/` source path, found under one of PIT's source directories. */
  String path(MutationDetails d) {
    String name = d.getClassName().asJavaName();
    int dot = name.lastIndexOf('.');
    String pkgDir = dot < 0 ? "" : name.substring(0, dot).replace('.', '/') + "/";
    for (Path dir : sourceDirs) {
      Path candidate = dir.resolve(pkgDir + d.getFilename());
      if (Files.exists(candidate)) {
        return workspaceRoot.relativize(candidate.toAbsolutePath().normalize()).toString()
            .replace('\\', '/');
      }
    }
    return pkgDir + d.getFilename();
  }

  synchronized List<String> lines(String path) {
    return sources.computeIfAbsent(path, p -> {
      try {
        return Files.readAllLines(workspaceRoot.resolve(p), StandardCharsets.UTF_8);
      } catch (IOException e) {
        return new ArrayList<>();
      }
    });
  }

  String mutant(MutationDetails d, Optional<MutationResult> result) {
    return Mutants.json(d, result, lines(path(d)), () -> smap(d.getClassName().asJavaName()));
  }

  private synchronized Smap smap(String className) {
    return smaps.computeIfAbsent(className, name -> {
      try {
        return Smap.fromClass(classPath.getClassData(name));
      } catch (IOException e) {
        return Smap.EMPTY;
      }
    });
  }
}
