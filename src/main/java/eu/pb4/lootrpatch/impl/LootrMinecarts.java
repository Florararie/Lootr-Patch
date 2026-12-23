package eu.pb4.lootrpatch.impl;

import eu.pb4.lootrpatch.LootrPolymerPatch;
import eu.pb4.polymer.core.api.entity.PolymerEntity;
import eu.pb4.polymer.core.api.entity.PolymerEntityUtils;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.state.BlockState;
import noobanidus.mods.lootr.common.api.LootrRegistry;
import noobanidus.mods.lootr.common.api.data.ILootrContainerInstance;

/**
 * Shows Lootr's chest minecart to unmodded clients as vanilla's own chest minecart, with Lootr's
 * chest art and per-player opened state.
 *
 * <p>Lootr's cart is an entity type of its own, and an entity type travels as a registry id inside
 * the spawn packet. A vanilla client has no entry for a type it does not know, so the packet cannot
 * be read at all and the client drops the connection: summoning one kicks every unmodded player who
 * can see it.
 *
 * <p>It is therefore reported as {@code minecraft:chest_minecart}, and the client draws the cart and
 * the chest on it with its own renderer - the one it uses for a vanilla chest minecart. That is the
 * whole point: the chest is part of the cart's model, so it has vanilla's size, it sits where
 * vanilla puts it, and it turns, tilts and moves with the cart instead of being a second entity that
 * has to be told where the cart went. The cart stays Lootr's on the server, so it keeps its own
 * loot, its own opening and its own breaking rules.
 *
 * <p>A vanilla chest minecart takes its chest look from the display block state in its tracked data.
 * The cart is given a light block state instead of a chest state: light level 0 draws the pack's
 * closed Lootr chest model and light level 1 the opened one, while the light block itself stays
 * invisible. The state is chosen per player because Lootr's opened look is per player, so it is
 * written before the spawn packet and again whenever one player's look changes.
 */
public final class LootrMinecarts {
    /** The closed look, matching the pack's light blockstate model for level 0. */
    private static final BlockState CLOSED = Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, 0);

    /** The opened look, matching the pack's light blockstate model for level 1. */
    private static final BlockState OPENED = Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, 1);

    /**
     * The display block state field in a vanilla chest minecart's tracked data, resolved on first
     * use from Polymer's example data for that entity type. A negative value means it was not found.
     */
    private static volatile int displayId = -1;

    private LootrMinecarts() {
    }

    public static void register() {
        EntityType<?> cart = LootrRegistry.getMinecart();
        if (cart == null) {
            LootrPolymerPatch.LOGGER.warn("Lootr's chest minecart entity was not found; it will still drop unmodded clients.");
            return;
        }

        // An unmodded client has no id for lootr:chest_minecart, so the type has to be replaced in
        // the spawn packet before the client is asked to read it.
        registerOverlay(cart);
    }

    @SuppressWarnings("unchecked")
    private static void registerOverlay(EntityType<?> cart) {
        PolymerEntityUtils.registerOverlay((EntityType<Entity>) cart, CartOverlay::new);
    }

    /** Resolves the field once, after the server registries and tracked data factory are ready. */
    private static int displayId() {
        int id = displayId;
        if (id >= 0) {
            return id;
        }

        var data = PolymerEntityUtils.getDefaultSynchedEntityData(EntityType.CHEST_MINECART);
        if (data != null) {
            for (var item : data) {
                if (item != null && item.getAccessor().serializer() == EntityDataSerializers.OPTIONAL_BLOCK_STATE) {
                    id = item.getAccessor().id();
                    displayId = id;
                    return id;
                }
            }
        }

        LootrPolymerPatch.LOGGER.error("Could not find the display block state field on a vanilla chest minecart");
        return -1;
    }

    /** The look one player should see: opened once they have looted the cart, closed until then. */
    private static BlockState stateFor(Entity entity, ServerPlayer player) {
        boolean opened = entity instanceof ILootrContainerInstance lootr && lootr.hasVisualOpened(player);
        return opened ? OPENED : CLOSED;
    }

    /**
     * The per-entity replacement and per-player look tracking. One instance lives for each Lootr
     * chest minecart, so two carts with different openers stay independent.
     */
    private static final class CartOverlay implements PolymerEntity {
        private final Entity entity;
        private final Map<UUID, BlockState> shown = new HashMap<>();

        CartOverlay(Entity entity) {
            this.entity = entity;
        }

        @Override
        public EntityType<?> getPolymerEntityType(PacketContext context) {
            return EntityType.CHEST_MINECART;
        }

        @Override
        public void modifyRawTrackedData(List<SynchedEntityData.DataValue<?>> data,
                                         ServerPlayer player, boolean initial) {
            int id = displayId();
            if (id < 0) {
                return;
            }

            BlockState state = stateFor(this.entity, player);
            data.removeIf(value -> value.id() == id);
            // Always append the entry, even when every other field is at its default, because the
            // client starts a new cart with no display state at all.
            data.add(new SynchedEntityData.DataValue<>(id, EntityDataSerializers.OPTIONAL_BLOCK_STATE,
                    Optional.of(state)));
            this.shown.put(player.getUUID(), state);
        }

        @Override
        public void onEntityTrackerTick(Set<ServerPlayerConnection> players) {
            int id = displayId();
            if (id < 0) {
                return;
            }

            Set<UUID> present = new HashSet<>();
            for (var watcher : players) {
                ServerPlayer player = watcher.getPlayer();
                UUID uuid = player.getUUID();
                present.add(uuid);

                BlockState state = stateFor(this.entity, player);
                if (state.equals(this.shown.get(uuid))) {
                    continue;
                }

                // The packet is not attached to the entity, so Polymer does not rewrite it again;
                // the state goes to this watcher alone.
                watcher.send(new ClientboundSetEntityDataPacket(this.entity.getId(),
                        List.of(new SynchedEntityData.DataValue<>(id,
                                EntityDataSerializers.OPTIONAL_BLOCK_STATE, Optional.of(state)))));
                this.shown.put(uuid, state);
            }

            if (this.shown.size() > present.size()) {
                this.shown.keySet().retainAll(present);
            }
        }
    }
}
