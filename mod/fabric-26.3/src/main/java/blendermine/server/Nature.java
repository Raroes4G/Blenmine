package blendermine.server;

import blendermine.BlenderMine;
import blendermine.core.link.Message;
import blendermine.core.physics.PhysicsServer;
import blendermine.core.physics.Surroundings;
import blendermine.core.solid.SolidWorld;
import blendermine.core.solid.Triangles;
import blendermine.core.world.SceneEntry;
import blendermine.core.world.SceneServer;
import blendermine.water.Waters;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/** What the physics of the Blender objects meets in Minecraft: blocks, creatures, water, explosions, pickaxes. */
public final class Nature implements PhysicsServer.World {
    /** A player at work pushes with so many newtons: a crate, not a car. */
    private static final double PLAYER = 1500;

    private final MinecraftServer server;

    Nature(MinecraftServer server) {
        this.server = server;
    }

    private ServerLevel level(String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().identifier().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static String name(ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    @Override
    public void around(String dimension, double[] box, Surroundings into) {
        ServerLevel level = level(dimension);
        if (level == null) {
            return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int x0 = (int) Math.floor(box[0]), x1 = (int) Math.floor(box[3]), z0 = (int) Math.floor(box[2]), z1 = (int) Math.floor(box[5]);
        int y0 = Math.max((int) Math.floor(box[1]) - 1, level.getMinY()), y1 = Math.min((int) Math.floor(box[4]), level.getMaxY()); // a fence is higher than its block
        if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) * (y1 - y0 + 1) > 40_000) {
            return; // too large to be a thing that falls
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!level.isLoaded(pos.set(x, y0, z))) {
                    continue;
                }
                for (int y = y0; y <= y1; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    if (state.isAir()) {
                        continue;
                    }
                    VoxelShape shape = state.getCollisionShape(level, pos);
                    if (shape.isEmpty()) {
                        continue;
                    }
                    float slides = state.getBlock().getFriction();
                    double friction = slides > 0.9 ? 0.03 : 0.7, bounce = state.is(Blocks.SLIME_BLOCK) ? 0.85 : 0;
                    int bx = x, by = y, bz = z;
                    shape.forAllBoxes((ax, ay, az, cx, cy, cz) -> {
                        if (by + cy >= box[1]) {
                            into.box(bx + ax, by + ay, bz + az, bx + cx, by + cy, bz + cz, friction, bounce);
                        }
                    });
                }
            }
        }
        for (Entity entity : level.getEntities((Entity) null, new AABB(box[0], box[1], box[2], box[3], box[4], box[5]).inflate(0.2),
                entity -> entity instanceof LivingEntity && !entity.isSpectator() && !entity.noPhysics && !entity.isPassenger())) {
            AABB b = entity.getBoundingBox();
            Vec3 goes = goes(entity);
            double force = entity instanceof ServerPlayer ? PLAYER : 700 * entity.getBbWidth() * entity.getBbHeight();
            // what one stands on is not pushed, and one stops just before what one pushes
            double low = b.minY + Math.min(0.2, b.getYsize() / 3);
            into.creature(b.minX - 0.1, low, b.minZ - 0.1, b.maxX + 0.1, b.maxY - 0.05, b.maxZ + 0.1, goes.x, 0, goes.z, force);
        }
    }

    /** Where it wants to go, in blocks per second: what is in the way holds it, and yet it pushes. */
    private static Vec3 goes(Entity entity) {
        if (entity instanceof ServerPlayer player) {
            Input input = player.getLastClientInput();
            double ahead = (input.forward() ? 1 : 0) - (input.backward() ? 1 : 0), side = (input.left() ? 1 : 0) - (input.right() ? 1 : 0);
            double length = Math.hypot(ahead, side);
            if (length == 0) {
                return Vec3.ZERO;
            }
            double speed = (player.isSprinting() ? 5.6 : player.isShiftKeyDown() ? 1.3 : 4.3) / length, yaw = Math.toRadians(player.getYRot());
            return new Vec3((side * Math.cos(yaw) - ahead * Math.sin(yaw)) * speed, 0, (side * Math.sin(yaw) + ahead * Math.cos(yaw)) * speed);
        }
        Vec3 v = entity.getDeltaMovement().scale(20);
        return new Vec3(v.x, 0, v.z);
    }

    @Override
    public void meshes(String dimension, double[] box, Surroundings into) {
        SolidWorld solids = WorldScenes.get();
        ServerLevel level = level(dimension);
        if (solids == null || level == null) {
            return;
        }
        Triangles triangles = solids.nearStill(dimension, box, level.getGameTime() + 1);
        for (int i = 0; triangles != null && i < triangles.count(); i++) {
            into.triangle(triangles.corners(i), triangles.before(i), triangles.owner(i));
        }
    }

    @Override
    public double[] carried(String dimension, double[] box) {
        SolidWorld solids = WorldScenes.get();
        ServerLevel level = level(dimension);
        return solids == null || level == null ? null : solids.carried(dimension, box, level.getGameTime() + 1);
    }

    @Override
    public double[] carry(String dimension, double[] box) {
        SolidWorld solids = WorldScenes.get();
        ServerLevel level = level(dimension);
        return solids == null || level == null ? null : solids.carry(dimension, box, level.getGameTime() + 1);
    }

    @Override
    public void movers(String dimension, java.util.function.Consumer<double[]> into) {
        SolidWorld solids = WorldScenes.get();
        ServerLevel level = level(dimension);
        if (solids != null && level != null) {
            solids.movers(dimension, level.getGameTime() + 1, into);
        }
    }

    @Override
    public double water(String dimension, double x, double y, double z, double[] flow) {
        flow[0] = flow[1] = flow[2] = 0;
        ServerLevel level = level(dimension);
        if (level == null) {
            return Double.NaN;
        }
        Waters.Surface surface = Waters.surface(level, x, y, z);
        if (surface != null) {
            if (surface.y() < y) {
                return Double.NaN;
            }
            double[] carried = surface.state().carry(x, z, surface.open());
            flow[0] = surface.state().currentX + carried[0];
            flow[2] = surface.state().currentZ + carried[1];
            return surface.y();
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        FluidState fluid = level.isLoaded(pos) ? level.getFluidState(pos) : null;
        if (fluid == null || !fluid.is(FluidTags.WATER)) {
            return Double.NaN;
        }
        Vec3 goes = fluid.getFlow(level, pos).scale(1.5);
        flow[0] = goes.x;
        flow[1] = Math.min(goes.y, 0);
        flow[2] = goes.z;
        for (int i = 0; i < 32; i++) {
            FluidState above = level.getFluidState(pos.move(0, 1, 0));
            if (!above.is(FluidTags.WATER)) {
                pos.move(0, -1, 0);
                break;
            }
            fluid = above;
        }
        double top = pos.getY() + fluid.getHeight(level, pos);
        return top < y ? Double.NaN : top;
    }

    @Override
    public boolean awake(String dimension, double x, double y, double z) {
        ServerLevel level = level(dimension);
        return level != null && level.isPositionEntityTicking(BlockPos.containing(x, y, z));
    }

    @Override
    public double bottom(String dimension) {
        ServerLevel level = level(dimension);
        return level == null ? Double.NEGATIVE_INFINITY : level.getMinY() - 64;
    }

    @Override
    public void send(Message message) {
        SceneServer scenes = WorldScenes.get();
        if (scenes != null) {
            scenes.broadcast(message);
        }
    }

    private static final java.util.Map<String, Block> DUST = java.util.Map.of("glass", Blocks.GLASS, "wood", Blocks.OAK_PLANKS, "stone", Blocks.STONE, "metal", Blocks.IRON_BLOCK,
            "pottery", Blocks.TERRACOTTA);

    @Override
    public void drive(String scene, String object, blendermine.core.physics.Vehicle.Driver into) {
        if (WorldScenes.scripted() != null) {
            WorldScenes.scripted().drive(scene, object, into);
        }
    }

    @Override
    public double[] load(String scene, String body) {
        return Tanks.load(scene, body);
    }

    @Override
    public boolean wrecks(String scene, String body) {
        return WorldScenes.get() != null && Wreckers.body(WorldScenes.get(), scene, body) != null;
    }

    @Override
    public double wreck(String scene, String body, String dimension, int x, int y, int z, double energy, double[] speed) {
        ServerLevel level = level(dimension);
        Wreckers.How how = Wreckers.body(WorldScenes.get(), scene, body);
        return level == null || how == null ? 0 : Wreckers.meet(level, scene, how, x, y, z, energy, speed);
    }

    @Override
    public boolean landed(String scene, String body, String dimension, double[] at, double speed) {
        ServerLevel level = level(dimension);
        Wreckers.How how = Wreckers.body(WorldScenes.get(), scene, body);
        if (level == null || how == null || how.boom() <= 0) {
            return false;
        }
        level.explode(null, at[0], at[1], at[2], (float) how.boom(), net.minecraft.world.level.Level.ExplosionInteraction.BLOCK);
        return true;
    }

    @Override
    public void broke(String dimension, double[] box, String kind) {
        ServerLevel level = level(dimension);
        if (level == null) {
            return;
        }
        Block block = DUST.getOrDefault(kind, Blocks.STONE);
        double x = (box[0] + box[3]) / 2, y = (box[1] + box[4]) / 2, z = (box[2] + box[5]) / 2;
        SoundEvent sound = kind.equals("pottery") ? SoundEvent.createVariableRangeEvent(Identifier.withDefaultNamespace("block.decorated_pot.shatter"))
                : block.defaultBlockState().getSoundType().getBreakSound();
        level.playSeededSound(null, x, y, z, Holder.direct(sound), SoundSource.BLOCKS, 1.2F, 0.75F + level.getRandom().nextFloat() * 0.2F, level.getRandom().nextLong());
        double size = Math.max(box[3] - box[0], Math.max(box[4] - box[1], box[5] - box[2]));
        level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, block.defaultBlockState()), x, y, z, (int) Math.clamp(size * 25, 12, 150), (box[3] - box[0]) / 4,
                (box[4] - box[1]) / 4, (box[5] - box[2]) / 4, 0.05);
    }

    // ---------------------------------------------------------------- what the game does to them

    /** After Minecraft has worked out what an explosion does to blocks and creatures. */
    public static void explosion(ServerLevel level, Vec3 at, float power) {
        SceneServer scenes = WorldScenes.get();
        if (scenes != null && scenes.physics() != null) {
            scenes.physics().explode(name(level), at.x, at.y, at.z, power);
        }
    }

    public static void changed(net.minecraft.world.level.Level level, BlockPos pos) {
        SceneServer scenes = WorldScenes.get();
        if (level instanceof ServerLevel server && scenes != null && scenes.physics() != null) {
            scenes.physics().changed(name(server), pos.getX(), pos.getY(), pos.getZ());
        }
    }

    /** An arrow, a snowball: a small push. */
    public static void projectile(Entity entity, Vec3 at) {
        SceneServer scenes = WorldScenes.get();
        if (entity.level() instanceof ServerLevel level && scenes != null && scenes.physics() != null) {
            Vec3 v = entity.getDeltaMovement().scale(20 * 0.4); // as if it weighed 400 grams
            scenes.physics().hit(name(level), at.x, at.y, at.z, v.x, v.y, v.z);
        }
    }

    /** A player hits a breakable object: a pickaxe wears it, the better the faster. */
    static void hit(ServerPlayer player, SceneServer scenes, Message message) {
        SceneEntry entry = scenes.get(message.string("id"));
        Vec3 at = new Vec3(message.real("x"), message.real("y"), message.real("z"));
        if (entry == null || !entry.shownIn(name(player.level())) || player.isSpectator() || !(at.distanceTo(player.getEyePosition()) < player.blockInteractionRange() + 2)) {
            return;
        }
        ItemStack tool = player.getMainHandItem();
        ServerLevel level = player.level();
        if (!tool.is(ItemTags.PICKAXES)) {
            level.playSound(null, BlockPos.containing(at), Blocks.STONE.defaultBlockState().getSoundType().getHitSound(), SoundSource.PLAYERS, 0.4F, 1);
            return;
        }
        double left = scenes.physics().wear(entry.id(), message.string("object"), tool.getDestroySpeed(Blocks.STONE.defaultBlockState()) / 4, new double[] {at.x, at.y, at.z});
        if (left < 0) {
            return;
        }
        if (!player.isCreative()) {
            tool.hurtAndBreak(1, player, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        }
        if (left > 0) {
            level.playSound(null, BlockPos.containing(at), Blocks.STONE.defaultBlockState().getSoundType().getHitSound(), SoundSource.PLAYERS, 0.7F, 0.6F + (float) left * 0.4F);
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()), at.x, at.y, at.z, 6, 0.05, 0.05, 0.05, 0.02);
        }
    }
}
