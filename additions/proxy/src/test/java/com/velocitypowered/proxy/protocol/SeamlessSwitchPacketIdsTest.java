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

package com.velocitypowered.proxy.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.protocol.packet.AddEntityMotionPacket;
import com.velocitypowered.proxy.protocol.packet.DamageEventPacket;
import com.velocitypowered.proxy.protocol.packet.EntityAnimationPacket;
import com.velocitypowered.proxy.protocol.packet.EntityEffectPacket;
import com.velocitypowered.proxy.protocol.packet.EntityEventPacket;
import com.velocitypowered.proxy.protocol.packet.EntityIdPayloadPacket;
import com.velocitypowered.proxy.protocol.packet.EntityMetadataPacket;
import com.velocitypowered.proxy.protocol.packet.EntityVelocityPacket;
import com.velocitypowered.proxy.protocol.packet.GameEventPacket;
import com.velocitypowered.proxy.protocol.packet.HurtAnimationPacket;
import com.velocitypowered.proxy.protocol.packet.RemoveEntitiesPacket;
import com.velocitypowered.proxy.protocol.packet.RemoveEntityEffectPacket;
import com.velocitypowered.proxy.protocol.packet.ScoreboardObjectivePacket;
import com.velocitypowered.proxy.protocol.packet.ScoreboardTeamPacket;
import com.velocitypowered.proxy.protocol.packet.SpawnEntityPacket;
import com.velocitypowered.proxy.protocol.packet.SwingAnimationPacket;
import com.velocitypowered.proxy.protocol.packet.UpdateAttributesPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Checks the packets Conduit tracks and writes for seamless switches against the packet ids in
 * Mojang's {@code packets.json} report. A seamless switch writes most of them itself, and a packet
 * without an id cannot be encoded, so a version missing here breaks the switch.
 */
class SeamlessSwitchPacketIdsTest {

  private static final int NONE = -1;

  /**
   * A packet and its ids in 26.2, 26.3 and 26.4. 26.4.1 did not move any packet.
   */
  private record Ids(Supplier<MinecraftPacket> packet, int before263, int from263, int from264) {

    int in(ProtocolVersion version) {
      if (version.noLessThan(ProtocolVersion.MINECRAFT_26_4)) {
        return from264;
      }
      return version.noLessThan(ProtocolVersion.MINECRAFT_26_3) ? from263 : before263;
    }
  }

  private static final List<Ids> PACKETS = List.of(
      new Ids(SpawnEntityPacket::new, 0x01, 0x01, 0x01),
      new Ids(AddEntityMotionPacket::new, NONE, NONE, 0x02),
      new Ids(EntityAnimationPacket::new, 0x02, 0x02, 0x03),
      new Ids(DamageEventPacket::new, 0x19, 0x19, 0x1A),
      new Ids(EntityEventPacket::new, 0x22, 0x22, 0x23),
      new Ids(GameEventPacket::new, 0x26, 0x27, 0x28),
      new Ids(HurtAnimationPacket::new, 0x2A, 0x2B, 0x2C),
      new Ids(RemoveEntitiesPacket::new, 0x4D, 0x4E, 0x4F),
      new Ids(RemoveEntityEffectPacket::new, 0x4E, 0x4F, 0x50),
      new Ids(EntityMetadataPacket::new, 0x63, 0x65, 0x66),
      new Ids(EntityVelocityPacket::new, 0x65, 0x67, 0x68),
      new Ids(ScoreboardObjectivePacket::new, 0x6A, 0x6C, 0x6D),
      new Ids(ScoreboardTeamPacket::new, 0x6D, 0x6F, 0x70),
      new Ids(SwingAnimationPacket::new, NONE, 0x7B, 0x7C),
      new Ids(UpdateAttributesPacket::new, 0x83, 0x86, 0x87),
      new Ids(EntityEffectPacket::new, 0x84, 0x87, 0x88));

  private static StateRegistry.PacketRegistry.ProtocolRegistry registry(ProtocolVersion version) {
    return StateRegistry.PLAY.getProtocolRegistry(ProtocolUtils.Direction.CLIENTBOUND, version);
  }

  @ParameterizedTest
  @EnumSource(value = ProtocolVersion.class,
      names = {"MINECRAFT_26_2", "MINECRAFT_26_3", "MINECRAFT_26_4", "MINECRAFT_26_4_1"})
  void idsMatchMojangsReport(ProtocolVersion version) {
    for (Ids ids : PACKETS) {
      MinecraftPacket packet = ids.packet().get();
      if (ids.in(version) == NONE) {
        assertThrows(IllegalArgumentException.class, () -> registry(version).getPacketId(packet));
        continue;
      }
      assertEquals(ids.in(version), registry(version).getPacketId(packet),
          () -> packet.getClass().getSimpleName() + " in " + version);
      assertInstanceOf(packet.getClass(), registry(version).createPacket(ids.in(version)));
    }
  }

  @Test
  void theNewestVersionTracksEveryPacket() {
    // Fails when a new Minecraft version is added upstream: check its ids, then extend the table.
    assertEquals(ProtocolVersion.MINECRAFT_26_4_1, ProtocolVersion.MAXIMUM_VERSION);
    for (Ids ids : PACKETS) {
      registry(ProtocolVersion.MAXIMUM_VERSION).getPacketId(ids.packet().get());
    }
  }

  @Test
  void rewritesTheEntityIdAndKeepsTheRest() {
    byte[] tail = {1, 2, 3, 4};
    for (EntityIdPayloadPacket packet
        : List.of(new SwingAnimationPacket(), new AddEntityMotionPacket())) {
      ByteBuf in = Unpooled.buffer();
      ProtocolUtils.writeVarInt(in, 300);
      in.writeBytes(tail);
      packet.decode(in, ProtocolUtils.Direction.CLIENTBOUND, ProtocolVersion.MINECRAFT_26_4);
      in.release();
      assertEquals(300, packet.getEntityId());

      packet.setEntityId(7);
      ByteBuf out = Unpooled.buffer();
      packet.encode(out, ProtocolUtils.Direction.CLIENTBOUND, ProtocolVersion.MINECRAFT_26_4);
      assertEquals(7, ProtocolUtils.readVarInt(out));
      assertArrayEquals(tail, ByteBufUtil.getBytes(out));
      out.release();
    }
  }
}
