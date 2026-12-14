/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.conduit;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.conduit.version.VersionPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Moves conduit.toml options that duplicated a velocity.toml setting into velocity.toml, then
 * removes them from conduit.toml.
 *
 * <p>Earlier Conduit releases carried their own copy of three things velocity.toml already has:
 *
 * <ul>
 *   <li>{@code [versions] minimum} / {@code maximum} — now velocity.toml's {@code minimum-version}
 *       / {@code maximum-version}. When the version gate was on, both ranges were enforced, so the
 *       range a player actually had to be in was their intersection; that intersection is what is
 *       written to velocity.toml. With the gate off (or an {@code allow} list set) the two keys did
 *       nothing and are simply removed.</li>
 *   <li>{@code [modded] legacy-forge-compat = false} — now velocity.toml's
 *       {@code disable-forge = true}.</li>
 *   <li>{@code [modded] announce-modded-in-ping = true} — now velocity.toml's
 *       {@code announce-forge = true}.</li>
 * </ul>
 *
 * <p>Only a value that differs from the old default is carried over; a default value never changes
 * velocity.toml. Both files are edited as text, so every other line, comment and blank line is kept
 * exactly. A removed option leaves a one-line comment saying where it went. The migration runs
 * before either file is loaded, so the moved values apply on the same start, and it does nothing
 * once the old keys are gone.
 *
 * <p>A conduit.toml that set an unparseable version, or a range that is inverted or does not
 * overlap velocity.toml's, would have rejected every login before; that is reported as a
 * configuration error with neither file changed, rather than guessed at.
 */
final class VelocityTomlMigration {

  private static final Logger logger = LogManager.getLogger(VelocityTomlMigration.class);

  private static final Pattern SECTION_HEADER = Pattern.compile("^\\s*\\[([^\\[\\]]+)]\\s*(#.*)?$");
  private static final Pattern KEY_LINE = Pattern.compile("^\\s*([A-Za-z0-9_-]+)\\s*=.*$");

  private VelocityTomlMigration() {
  }

  /** A conduit.toml key this migration removes, and the comment left in its place. */
  record Removal(String section, String key, String pointer) {
  }

  /**
   * Migrates the duplicated options, if conduit.toml still has any.
   *
   * @param conduitFile  the operator's conduit.toml
   * @param velocityFile velocity.toml in the same directory (created from Velocity's defaults if
   *                     a value has to be written and it does not exist yet)
   * @throws IllegalArgumentException if conduit.toml's version range cannot be carried over
   *                                  faithfully; neither file is changed in that case
   */
  static void migrate(Path conduitFile, Path velocityFile) {
    if (!Files.exists(conduitFile)) {
      return;
    }
    String conduitText;
    CommentedConfig conduit;
    try {
      conduitText = Files.readString(conduitFile, StandardCharsets.UTF_8);
      conduit = parse(conduitText);
    } catch (IOException | ParsingException e) {
      return; // ConduitConfig reports an unreadable or malformed file itself.
    }

    CommentedConfig versions = conduit.get("versions");
    CommentedConfig modded = conduit.get("modded");
    List<Removal> removals = new ArrayList<>();
    // maximum first: it sits right under minimum, and removing it second would take minimum's
    // pointer comment with it as if it were maximum's own comment block.
    if (versions != null && versions.contains("maximum")) {
      removals.add(new Removal("versions", "maximum", null));
    }
    if (versions != null && versions.contains("minimum")) {
      removals.add(new Removal("versions", "minimum",
          "# minimum / maximum moved to velocity.toml: minimum-version / maximum-version."));
    }
    if (modded != null && modded.contains("legacy-forge-compat")) {
      removals.add(new Removal("modded", "legacy-forge-compat",
          "# legacy-forge-compat moved to velocity.toml: disable-forge (inverted)."));
    }
    if (modded != null && modded.contains("announce-modded-in-ping")) {
      removals.add(new Removal("modded", "announce-modded-in-ping",
          "# announce-modded-in-ping moved to velocity.toml: announce-forge."));
    }
    if (removals.isEmpty()) {
      return;
    }

    try {
      CommentedConfig velocity = Files.exists(velocityFile)
          ? parse(Files.readString(velocityFile, StandardCharsets.UTF_8))
          : parse(defaultVelocityToml());

      // Work out every velocity.toml change before touching either file, so a range that cannot be
      // carried over leaves both exactly as they were.
      Map<String, Object> changes = new LinkedHashMap<>();
      if (versions != null) {
        versionChanges(versions, velocity, changes);
      }
      if (modded != null) {
        if (Boolean.FALSE.equals(modded.get("legacy-forge-compat"))
            && !Boolean.TRUE.equals(velocity.get("disable-forge"))) {
          changes.put("disable-forge", true);
        }
        if (Boolean.TRUE.equals(modded.get("announce-modded-in-ping"))
            && !Boolean.TRUE.equals(velocity.get("announce-forge"))) {
          changes.put("announce-forge", true);
        }
      }

      if (!changes.isEmpty()) {
        if (!Files.exists(velocityFile)) {
          Files.writeString(velocityFile, defaultVelocityToml(), StandardCharsets.UTF_8);
        }
        String velocityText = Files.readString(velocityFile, StandardCharsets.UTF_8);
        Files.writeString(velocityFile, setTopLevel(velocityText, changes),
            StandardCharsets.UTF_8);
        List<String> described = new ArrayList<>();
        changes.forEach((key, value) -> described.add(key + " = " + render(value)));
        logger.info("[Conduit] velocity.toml: carried over from conduit.toml: {}",
            String.join(", ", described));
      }

      Files.writeString(conduitFile, removeKeys(conduitText, removals), StandardCharsets.UTF_8);
      List<String> names = new ArrayList<>();
      removals.forEach(r -> names.add(r.section() + "." + r.key()));
      logger.info("[Conduit] conduit.toml: removed {} option(s) that duplicated velocity.toml: {}",
          names.size(), String.join(", ", names));
    } catch (IOException e) {
      logger.warn("[Conduit] Could not move duplicated options from conduit.toml to velocity.toml"
          + " ({}); leaving both files unchanged.", e.toString());
    }
  }

  /**
   * Adds the velocity.toml range change implied by conduit.toml's {@code [versions]} section.
   *
   * <p>Only an active range mattered: the gate enabled, no {@code allow} list, and at least one
   * bound. Anything else never restricted a player, so nothing is carried over.
   */
  private static void versionChanges(CommentedConfig versions, CommentedConfig velocity,
      Map<String, Object> changes) {
    boolean enabled = Boolean.TRUE.equals(versions.get("enabled"));
    Object allow = versions.get("allow");
    boolean hasAllowList = allow instanceof List<?> list && !list.isEmpty();
    if (!enabled || hasAllowList) {
      return;
    }
    ProtocolVersion conduitMin = VersionPolicy.parseVersion("versions.minimum",
        asString(versions.get("minimum")));
    ProtocolVersion conduitMax = VersionPolicy.parseVersion("versions.maximum",
        asString(versions.get("maximum")));
    if (conduitMin == null && conduitMax == null) {
      return;
    }
    if (conduitMin != null && conduitMax != null && conduitMin.greaterThan(conduitMax)) {
      throw new IllegalArgumentException("conduit.toml: versions.minimum ("
          + conduitMin.getVersionIntroducedIn() + ") must be <= versions.maximum ("
          + conduitMax.getMostRecentSupportedVersion() + "). These two keys now live in"
          + " velocity.toml as minimum-version / maximum-version; fix them in conduit.toml so they"
          + " can be moved, or delete them and set velocity.toml directly.");
    }

    String velocityMinText = asString(velocity.get("minimum-version"));
    String velocityMaxText = asString(velocity.get("maximum-version"));
    ProtocolVersion velocityMin = VersionPolicy.fromVelocityMinimum(velocityMinText);
    ProtocolVersion velocityMax = VersionPolicy.fromVelocityMaximum(velocityMaxText);

    // Both ranges were enforced, so a player had to be inside both: keep the intersection.
    ProtocolVersion min = higher(conduitMin, velocityMin);
    ProtocolVersion max = lower(conduitMax, velocityMax);
    if (min != null && max != null && min.greaterThan(max)) {
      throw new IllegalArgumentException("conduit.toml's [versions] range ("
          + label(conduitMin, conduitMax) + ") and velocity.toml's minimum-version /"
          + " maximum-version (" + label(velocityMin, velocityMax) + ") do not overlap, so no"
          + " version could join. Conduit now uses velocity.toml's range only: set"
          + " minimum-version / maximum-version there and delete minimum / maximum from"
          + " conduit.toml's [versions] section.");
    }
    if (min != velocityMin) {
      // Velocity looks versions up by name, and an unknown name silently means 1.7.2, so write the
      // name rather than whatever form (a protocol number, say) conduit.toml used.
      changes.put("minimum-version", min.getVersionIntroducedIn());
    }
    if (max != velocityMax) {
      changes.put("maximum-version", max.getMostRecentSupportedVersion());
    }
  }

  private static ProtocolVersion higher(ProtocolVersion a, ProtocolVersion b) {
    if (a == null) {
      return b;
    }
    if (b == null) {
      return a;
    }
    return a.greaterThan(b) ? a : b;
  }

  private static ProtocolVersion lower(ProtocolVersion a, ProtocolVersion b) {
    if (a == null) {
      return b;
    }
    if (b == null) {
      return a;
    }
    return a.lessThan(b) ? a : b;
  }

  private static String label(ProtocolVersion min, ProtocolVersion max) {
    String from = min == null ? "any" : min.getVersionIntroducedIn();
    String to = max == null ? "any" : max.getMostRecentSupportedVersion();
    return from + " to " + to;
  }

  /**
   * Sets top-level keys (those before the first {@code [section]}) in velocity.toml's text. An
   * existing line is replaced in place; a missing key is added at the end of the top-level block.
   */
  static String setTopLevel(String text, Map<String, Object> values) {
    String eol = text.contains("\r\n") ? "\r\n" : "\n";
    List<String> lines = splitLines(text);
    int firstSection = lines.size();
    for (int i = 0; i < lines.size(); i++) {
      if (SECTION_HEADER.matcher(lines.get(i)).matches()) {
        firstSection = i;
        break;
      }
    }
    for (Map.Entry<String, Object> entry : values.entrySet()) {
      String line = entry.getKey() + " = " + render(entry.getValue());
      boolean replaced = false;
      for (int i = 0; i < firstSection; i++) {
        Matcher m = KEY_LINE.matcher(lines.get(i));
        if (m.matches() && m.group(1).equals(entry.getKey())) {
          lines.set(i, line);
          replaced = true;
          break;
        }
      }
      if (!replaced) {
        // Keep a blank line between the new key and the section that follows.
        int at = firstSection;
        while (at > 0 && lines.get(at - 1).isBlank()) {
          at--;
        }
        lines.add(at, line);
        firstSection++;
      }
    }
    return String.join(eol, lines);
  }

  /**
   * Removes each key's line from conduit.toml's text, together with the comment block directly
   * above it (the operator's file was generated from the shipped defaults, whose comment above each
   * key describes only that key). A removal with a pointer leaves that one comment in its place.
   */
  static String removeKeys(String text, List<Removal> removals) {
    String eol = text.contains("\r\n") ? "\r\n" : "\n";
    List<String> lines = splitLines(text);
    for (Removal removal : removals) {
      int keyLine = findKey(lines, removal.section(), removal.key());
      if (keyLine < 0) {
        continue;
      }
      int start = keyLine;
      while (start > 0 && lines.get(start - 1).trim().startsWith("#")
          && !SECTION_HEADER.matcher(lines.get(start - 1)).matches()) {
        start--;
      }
      lines.subList(start, keyLine + 1).clear();
      if (removal.pointer() != null) {
        lines.add(start, removal.pointer());
      } else if (start > 0 && start < lines.size() && lines.get(start - 1).isBlank()
          && lines.get(start).isBlank()) {
        lines.remove(start); // don't leave two blank lines where a key used to be
      }
    }
    return String.join(eol, lines);
  }

  private static int findKey(List<String> lines, String section, String key) {
    boolean inSection = false;
    for (int i = 0; i < lines.size(); i++) {
      Matcher header = SECTION_HEADER.matcher(lines.get(i));
      if (header.matches()) {
        inSection = header.group(1).trim().equals(section);
        continue;
      }
      if (inSection) {
        Matcher m = KEY_LINE.matcher(lines.get(i));
        if (m.matches() && m.group(1).equals(key)) {
          return i;
        }
      }
    }
    return -1;
  }

  private static String render(Object value) {
    if (value instanceof String s) {
      return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    return String.valueOf(value);
  }

  private static String asString(Object value) {
    return value == null ? "" : String.valueOf(value);
  }

  private static List<String> splitLines(String text) {
    List<String> lines = new ArrayList<>();
    for (String line : text.split("\n", -1)) {
      lines.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
    }
    return lines;
  }

  private static CommentedConfig parse(String text) {
    return TomlFormat.instance().createParser().parse(new StringReader(text));
  }

  private static String defaultVelocityToml() throws IOException {
    try (InputStream in = VelocityTomlMigration.class.getClassLoader()
        .getResourceAsStream("default-velocity.toml")) {
      if (in == null) {
        throw new IOException("default-velocity.toml is missing from the jar");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
