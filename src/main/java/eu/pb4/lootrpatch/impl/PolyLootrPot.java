package eu.pb4.lootrpatch.impl;

import eu.pb4.lootrpatch.LootrPolymerPatch;
import eu.pb4.polymer.core.api.block.PolymerBlock;
import eu.pb4.polymer.virtualentity.api.BlockWithElementHolder;
import eu.pb4.polymer.virtualentity.api.ElementHolder;
import eu.pb4.polymer.virtualentity.api.data.DisplayEntityData;
import eu.pb4.polymer.virtualentity.api.elements.ItemDisplayElement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Brightness;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.BarrierBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import noobanidus.mods.lootr.common.block.entity.LootrDecoratedPotBlockEntity;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Shows Lootr's decorated pot on unmodded clients as a barrier plus a display entity holding a
 * block model of the pot.
 *
 * <p>Lootr's pot is drawn by its own block entity renderer from art and geometry an unmodded client
 * does not have, and its block entity does not exist on that client. Sending the vanilla pot block
 * state would make the client create its own vanilla pot block entity next to our display, so the
 * carrier is a barrier, which draws nothing. The display entity draws Lootr's closed or opened
 * model for each player and copies Lootr's countdown wobble as per-player transform updates.
 *
 * <p>The barrier is a full block, so the carrier's collision is a full block rather than the pot's
 * own shape. The server keeps the real Lootr pot and its interaction and collision shapes.
 */
public record PolyLootrPot(Block block) implements PolymerBlock, BlockWithElementHolder {
    /** Item definition holding the closed pot block model. */
    public static final String ITEM_MODEL = "decorated_pot";

    @Override
    public BlockState getPolymerBlockState(BlockState state, @Nullable PacketContext context) {
        BlockState out = Blocks.BARRIER.defaultBlockState();
        if (state.hasProperty(BlockStateProperties.WATERLOGGED)) {
            out = out.setValue(BarrierBlock.WATERLOGGED,
                    state.getValue(BlockStateProperties.WATERLOGGED));
        }
        return out;
    }

    @Override
    public boolean tickElementHolder(ServerLevel world, BlockPos pos, BlockState initialState) {
        return true;
    }

    @Override
    public @Nullable ElementHolder createElementHolder(ServerLevel world, BlockPos pos,
                                                       BlockState initialState) {
        return new PotHolder(world, pos, this, initialState);
    }

    /** The item definition id for the pot item in inventory. */
    public static Identifier itemModel() {
        return Identifier.fromNamespaceAndPath(LootrPolymerPatch.ASSETS, ITEM_MODEL);
    }

    /** The item definition id for one of the two pot looks. */
    public static Identifier model(boolean opened) {
        return Identifier.fromNamespaceAndPath(LootrPolymerPatch.ASSETS,
                opened ? "pot_open" : "pot_normal");
    }

    private static ItemStack stack(boolean opened) {
        ItemStack stack = new ItemStack(Items.DECORATED_POT);
        stack.set(DataComponents.ITEM_MODEL, model(opened));
        return stack;
    }

    private static Direction facing(BlockState state) {
        return state.hasProperty(HorizontalDirectionalBlock.FACING)
                ? state.getValue(HorizontalDirectionalBlock.FACING)
                : Direction.NORTH;
    }

    private static float yaw(Direction facing) {
        return facing.toYRot();
    }

    private static final class PotHolder extends ElementHolder {
        private final ServerLevel world;
        private final BlockPos pos;
        private final PolyLootrPot pot;
        private final ItemDisplayElement element;
        private final PlayerDisplay models;
        private final Map<UUID, Transform> transforms = new HashMap<>();
        private Direction facing;
        private int skyLight = -1;
        private int blockLight = -1;

        PotHolder(ServerLevel world, BlockPos pos, PolyLootrPot pot, BlockState state) {
            this.world = world;
            this.pos = pos;
            this.pot = pot;
            this.facing = facing(state);

            this.element = new ItemDisplayElement(stack(false));
            this.element.setItemDisplayContext(ItemDisplayContext.NONE);
            this.element.setDisplaySize(1f, 1f);
            this.element.setViewRange(1.5f);
            this.element.setTeleportDuration(0);
            this.element.setInvisible(true);
            this.element.setYaw(yaw(this.facing));
            this.addElement(this.element);
            // Consumes the element's initial item so its shared tracker never sends the closed
            // model to every watcher and undoes the per-player look.
            this.models = new PlayerDisplay(this.element);
        }

        @Override
        protected void onTick() {
            if (!this.world.isLoaded(this.pos)) {
                return;
            }

            BlockState state = this.world.getBlockState(this.pos);
            if (state.getBlock() != this.pot.block()) {
                return;
            }

            this.applyBrightness();
            Direction facing = facing(state);
            if (facing != this.facing) {
                this.facing = facing;
                this.element.setYaw(yaw(facing));
            }

            Transform wobble = this.activeWobble();
            var watchers = this.getWatchingPlayers();
            Set<UUID> present = new HashSet<>();
            for (var watcher : watchers) {
                ServerPlayer player = watcher.getPlayer();
                UUID uuid = player.getUUID();
                present.add(uuid);

                boolean looted = LootrOpenState.isLootedBy(this.world, this.pos, player);
                this.show(player, looted);
                this.sendTransform(player, looted ? Transform.STILL : wobble);
                if (!looted) {
                    UnopenedParticles.sparkle(this.world, player, this.motePoint(), 0.1);
                }
            }
            this.models.retain(watchers);
            this.transforms.keySet().retainAll(present);
        }

        /**
         * Lights the display from the space around the pot instead of from the barrier it stands
         * in, the same way the barrel and chest displays do.
         */
        private void applyBrightness() {
            int sky = 0;
            int block = 0;
            for (Direction direction : Direction.values()) {
                BlockPos neighbour = this.pos.relative(direction);
                sky = Math.max(sky, this.world.getBrightness(LightLayer.SKY, neighbour));
                block = Math.max(block, this.world.getBrightness(LightLayer.BLOCK, neighbour));
            }
            if (sky != this.skyLight || block != this.blockLight) {
                this.skyLight = sky;
                this.blockLight = block;
                this.element.setBrightness(new Brightness(block, sky));
            }
        }

        private void show(ServerPlayer player, boolean looted) {
            Identifier model = model(looted);
            if (this.models.stale(player, model)) {
                this.models.show(player, model, stack(looted));
            }
        }

        /** Where Lootr's unlooted motes start: above the pot's mouth. */
        private Vec3 motePoint() {
            return new Vec3(this.pos.getX() + 0.5, this.pos.getY() + 1.3, this.pos.getZ() + 0.5);
        }

        /** The wobble transform for this tick, or no transform when no countdown is playing. */
        private Transform activeWobble() {
            if (!(this.world.getBlockEntity(this.pos) instanceof LootrDecoratedPotBlockEntity be)
                    || be.lastWobbleStyle == null) {
                return Transform.STILL;
            }

            long elapsed = this.world.getGameTime() - be.wobbleStartedAtTick;
            float progress = elapsed / (float) be.lastWobbleStyle.duration;
            if (progress < 0f || progress >= 1f) {
                return Transform.STILL;
            }
            return wobble(be.lastWobbleStyle, progress);
        }

        private void sendTransform(ServerPlayer player, Transform desired) {
            UUID uuid = player.getUUID();
            Transform shown = this.transforms.getOrDefault(uuid, Transform.STILL);
            if (desired.equals(shown)) {
                return;
            }

            player.connection.send(this.transformPacket(desired));
            this.transforms.put(uuid, desired);
        }

        /**
         * Sends a player who has just been given the pot their model and current wobble with its
         * spawn packet.
         */
        @Override
        protected void startWatchingExtraPackets(ServerGamePacketListenerImpl watcher,
                                                 Consumer<Packet<ClientGamePacketListener>> bundle) {
            ServerPlayer player = watcher.getPlayer();
            boolean looted = LootrOpenState.isLootedBy(this.world, this.pos, player);
            this.models.show(player, model(looted), stack(looted), bundle);

            Transform desired = looted ? Transform.STILL : this.activeWobble();
            this.transforms.put(player.getUUID(), desired);
            if (!desired.equals(Transform.STILL)) {
                bundle.accept(this.transformPacket(desired));
            }
        }

        /**
         * One player's view of the display's transform. The translation and left rotation are not
         * set through the shared tracker because the wobble is per player and only a player who has
         * not looted the pot sees it.
         */
        private Packet<ClientGamePacketListener> transformPacket(Transform transform) {
            return new ClientboundSetEntityDataPacket(this.element.getEntityId(), List.of(
                    SynchedEntityData.DataValue.create(DisplayEntityData.TRANSLATION,
                            transform.translation()),
                    SynchedEntityData.DataValue.create(DisplayEntityData.LEFT_ROTATION,
                            transform.leftRotation())));
        }
    }

    /**
     * The display entity's translation and left rotation, in blocks, for one wobble frame.
     *
     * <p>An item display draws its model with a half turn about Y and a half block back and down,
     * so this compensates for that and for the display's anchor at the block centre. It is the same
     * pose Lootr's closed pot renderer builds around the pivot at the pot's base.
     */
    private record Transform(Vector3f translation, Quaternionf leftRotation) {
        private static final Transform STILL = new Transform(new Vector3f(), new Quaternionf());
    }

    /**
     * Lootr's countdown wobble as a display transform. Lootr's positive style tips and rolls the
     * pot around its base; the negative style turns it around the vertical axis.
     */
    private static Transform wobble(DecoratedPotBlockEntity.WobbleStyle style, float progress) {
        if (style == DecoratedPotBlockEntity.WobbleStyle.POSITIVE) {
            float angle = progress * (float) (Math.PI * 2);
            float x = (-1.5f * Mth.cos(angle) + 0.5f) * Mth.sin(angle / 2f);
            float tilt = x * 0.015625f;
            float roll = Mth.sin(angle) * 0.015625f;

            Quaternionf wobble = new Quaternionf().rotationX(tilt)
                    .mul(new Quaternionf().rotationZ(roll));
            Quaternionf left = new Quaternionf().rotationY((float) Math.PI)
                    .mul(wobble)
                    .mul(new Quaternionf().rotationY(-(float) Math.PI));

            Vector3f moved = new Vector3f(0f, 0.5f, 0f);
            wobble.transform(moved);
            return new Transform(
                    new Vector3f(-moved.x, moved.y - 0.5f, -moved.z),
                    left);
        }

        float turn = Mth.sin(-progress * 3f * (float) Math.PI) * 0.125f * (1f - progress);
        return new Transform(new Vector3f(),
                new Quaternionf().rotationY(turn));
    }
}
