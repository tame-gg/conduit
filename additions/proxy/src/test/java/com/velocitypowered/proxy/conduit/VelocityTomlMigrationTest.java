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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.network.ProtocolVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VelocityTomlMigrationTest {

  private static final String VELOCITY = """
      # velocity.toml
      config-version = "2.9"

      # Modify the minimum version.
      minimum-version = "1.7.2"

      # Set to "unbounded" for no maximum version.
      maximum-version = "unbounded"

      announce-forge = false

      disable-forge = false

      [servers]
      lobby = "127.0.0.1:30066"
      """;

  @TempDir
  Path dir;

  private Path conduit() {
    return dir.resolve("conduit.toml");
  }

  private Path velocity() {
    return dir.resolve("velocity.toml");
  }

  private void migrate() {
    VelocityTomlMigration.migrate(conduit(), velocity());
  }

  @Test
  void activeRangeMovesToVelocityToml() throws Exception {
    Files.writeString(velocity(), VELOCITY);
    Files.writeString(conduit(), """
        [versions]
        enabled = true
        allow = []

        # Lowest and highest Minecraft version accepted.
        minimum = "1.21.4"
        maximum = ""
        ping-version-name = "Conduit {versions}"
        """);

    migrate();

    String velocityText = Files.readString(velocity());
    assertTrue(velocityText.contains("minimum-version = \"1.21.4\""), velocityText);
    assertTrue(velocityText.contains("maximum-version = \"unbounded\""), velocityText);
    // Everything else in velocity.toml is untouched, comments included.
    assertEquals(VELOCITY.replace("minimum-version = \"1.7.2\"", "minimum-version = \"1.21.4\""),
        velocityText);

    String conduitText = Files.readString(conduit());
    assertFalse(conduitText.contains("minimum ="), conduitText);
    assertFalse(conduitText.contains("maximum ="), conduitText);
    assertFalse(conduitText.contains("Lowest and highest"), conduitText);
    assertTrue(conduitText.contains("moved to velocity.toml"), conduitText);
    assertTrue(conduitText.contains("ping-version-name"), conduitText);

    ConduitConfig config = ConduitConfig.load(dir);
    assertTrue(config.getVersionPolicy().isEnabled());
    assertEquals(ProtocolVersion.MINECRAFT_1_21_4, config.getVersionPolicy().getMinimum());
    assertEquals(null, config.getVersionPolicy().getMaximum());
  }

  @Test
  void keepsTheIntersectionOfBothRanges() throws Exception {
    Files.writeString(velocity(), VELOCITY
        .replace("minimum-version = \"1.7.2\"", "minimum-version = \"1.20.5\"")
        .replace("maximum-version = \"unbounded\"", "maximum-version = \"1.21.11\""));
    Files.writeString(conduit(), """
        [versions]
        enabled = true
        minimum = "1.21.4"
        maximum = "26.1"
        """);

    migrate();

    String velocityText = Files.readString(velocity());
    assertTrue(velocityText.contains("minimum-version = \"1.21.4\""), velocityText);
    assertTrue(velocityText.contains("maximum-version = \"1.21.11\""), velocityText);
  }

  @Test
  void protocolNumberIsWrittenAsVersionName() throws Exception {
    Files.writeString(velocity(), VELOCITY);
    Files.writeString(conduit(), """
        [versions]
        enabled = true
        minimum = "774"
        maximum = 774
        """);

    migrate();

    String velocityText = Files.readString(velocity());
    assertTrue(velocityText.contains("minimum-version = \"1.21.11\""), velocityText);
    assertTrue(velocityText.contains("maximum-version = \"1.21.11\""), velocityText);
  }

  @Test
  void inactiveRangeIsDroppedWithoutTouchingVelocityToml() throws Exception {
    Files.writeString(velocity(), VELOCITY);
    Files.writeString(conduit(), """
        [versions]
        enabled = false
        minimum = "1.21.11"
        maximum = "1.21.11"
        """);

    migrate();

    assertEquals(VELOCITY, Files.readString(velocity()));
    assertFalse(Files.readString(conduit()).contains("minimum ="));
  }

  @Test
  void rangesThatDoNotOverlapAreRefusedAndBothFilesLeftAlone() throws Exception {
    String velocityText = VELOCITY
        .replace("maximum-version = \"unbounded\"", "maximum-version = \"1.20.4\"");
    String conduitText = """
        [versions]
        enabled = true
        minimum = "1.21.4"
        """;
    Files.writeString(velocity(), velocityText);
    Files.writeString(conduit(), conduitText);

    assertThrows(IllegalArgumentException.class, this::migrate);

    assertEquals(velocityText, Files.readString(velocity()));
    assertEquals(conduitText, Files.readString(conduit()));
  }

  @Test
  void forgeSettingsMoveToVelocityToml() throws Exception {
    Files.writeString(velocity(), VELOCITY);
    Files.writeString(conduit(), """
        [modded]
        max-known-packs = 1024

        # Enable compatibility handling for legacy Forge (FML1/FML2) clients.
        legacy-forge-compat = false

        # Include a [MODDED] tag in server list ping responses so launchers can filter.
        announce-modded-in-ping = true

        log-mod-handshakes = false
        """);

    migrate();

    String velocityText = Files.readString(velocity());
    assertTrue(velocityText.contains("disable-forge = true"), velocityText);
    assertTrue(velocityText.contains("announce-forge = true"), velocityText);
    String conduitText = Files.readString(conduit());
    assertFalse(conduitText.contains("legacy-forge-compat ="), conduitText);
    assertFalse(conduitText.contains("announce-modded-in-ping ="), conduitText);
    assertFalse(conduitText.contains("Enable compatibility handling"), conduitText);
    assertTrue(conduitText.contains("max-known-packs = 1024"), conduitText);
    assertTrue(conduitText.contains("log-mod-handshakes = false"), conduitText);
  }

  @Test
  void defaultValuesAreRemovedWithoutChangingVelocityToml() throws Exception {
    Files.writeString(velocity(), VELOCITY);
    Files.writeString(conduit(), """
        [modded]
        legacy-forge-compat = true
        announce-modded-in-ping = false
        """);

    migrate();

    assertEquals(VELOCITY, Files.readString(velocity()));
    String conduitText = Files.readString(conduit());
    assertFalse(conduitText.contains("legacy-forge-compat ="), conduitText);
    assertFalse(conduitText.contains("announce-modded-in-ping ="), conduitText);
  }

  @Test
  void missingVelocityTomlIsCreatedFromDefaultsWhenValueMoves() throws Exception {
    Files.writeString(conduit(), """
        [modded]
        legacy-forge-compat = false
        """);

    migrate();

    String velocityText = Files.readString(velocity());
    assertTrue(velocityText.contains("disable-forge = true"), velocityText);
    assertTrue(velocityText.contains("[servers]"), "the rest of Velocity's defaults are there");
  }

  @Test
  void keyMissingFromVelocityTomlIsAddedBeforeTheFirstSection() throws Exception {
    Files.writeString(velocity(), """
        config-version = "2.9"

        [servers]
        lobby = "127.0.0.1:30066"
        """);
    Files.writeString(conduit(), """
        [modded]
        announce-modded-in-ping = true
        """);

    migrate();

    assertEquals("""
        config-version = "2.9"
        announce-forge = true

        [servers]
        lobby = "127.0.0.1:30066"
        """, Files.readString(velocity()));
  }

  @Test
  void runningAgainChangesNothing() throws Exception {
    Files.writeString(velocity(), VELOCITY);
    Files.writeString(conduit(), """
        [versions]
        enabled = true
        minimum = "1.21.4"

        [modded]
        legacy-forge-compat = false
        """);

    migrate();
    String velocityText = Files.readString(velocity());
    String conduitText = Files.readString(conduit());
    migrate();

    assertEquals(velocityText, Files.readString(velocity()));
    assertEquals(conduitText, Files.readString(conduit()));
  }

  @Test
  void shippedConduitTomlHasNoDuplicatedOptions() throws Exception {
    // A fresh install extracts the shipped file; nothing in it should need moving.
    ConduitConfig.load(dir);
    String conduitText = Files.readString(conduit());

    assertFalse(Files.exists(velocity()), "nothing was written to velocity.toml");
    assertFalse(conduitText.contains("legacy-forge-compat ="));
    assertFalse(conduitText.contains("announce-modded-in-ping ="));
    assertFalse(conduitText.matches("(?s).*\\nminimum = .*"));
    assertFalse(conduitText.matches("(?s).*\\nmaximum = .*"));
  }
}
