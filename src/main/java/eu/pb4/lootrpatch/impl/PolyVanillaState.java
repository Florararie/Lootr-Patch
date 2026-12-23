package eu.pb4.lootrpatch.impl;

import eu.pb4.polymer.core.api.block.PolymerBlock;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.jspecify.annotations.Nullable;

/**
 * Shows a Lootr block as its vanilla counterpart, with no display entity at all.
 *
 * <p>This is for blocks a client can draw from its block state. Lootr's brushables are the vanilla
 * suspicious sand and gravel with a loot table, and their dust is a block state property, so mapping
 * the state across keeps the shape and the brushed dust. Only the contents stay on the server.
 *
 * <p>Lootr's shulker box and decorated pot are deliberately not here: their appearance comes from
 * the mod's block entity renderers, and a client with no block entity draws nothing at all, so they
 * need the display stand-ins in {@link PolyLootrShulker} and {@link PolyLootrPot} instead.
 */
public record PolyVanillaState(String path, Block block) implements PolymerBlock {
    public static PolyVanillaState of(String path, Block block) {
        return new PolyVanillaState(path, block);
    }

    @Override
    public BlockState getPolymerBlockState(BlockState state, @Nullable PacketContext context) {
        return switch (this.path) {
            case "suspicious_sand" -> brushable(Blocks.SUSPICIOUS_SAND, state);
            case "suspicious_gravel" -> brushable(Blocks.SUSPICIOUS_GRAVEL, state);
            // The inventory block has no model of its own, so a barrier is what is left.
            default -> Blocks.BARRIER.defaultBlockState();
        };
    }

    /** A brushable keeps how far it has been brushed, which is the only state it has. */
    private static BlockState brushable(Block vanilla, BlockState state) {
        BlockState out = vanilla.defaultBlockState();
        if (state.hasProperty(BlockStateProperties.DUSTED)) {
            out = out.setValue(BlockStateProperties.DUSTED, state.getValue(BlockStateProperties.DUSTED));
        }
        return out;
    }
}
