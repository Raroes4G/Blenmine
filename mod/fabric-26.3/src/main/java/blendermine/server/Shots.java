package blendermine.server;

import blendermine.core.link.Message;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Objects of a scene that fly: shot by a weapon or by a boss. Where one is depends only on when it left: the players are told
 * once, then when it lands (see {@code ClientShots}).
 */
final class Shots {
    /** What a shot does where it lands. */
    record Load(double damage, double fire, double explosion, double push) {}

    private static final class Shot {
        int number, age;
        ServerLevel level;
        LivingEntity owner;
        Vec3 from, speed;
        double gravity;
        Load load;

        Vec3 at(double ticks) {
            double t = ticks / 20;
            return from.add(speed.x * t, speed.y * t - gravity * t * t / 2, speed.z * t);
        }
    }

    private static final int LIFE = 200, MOST = 512;
    private static final List<Shot> shots = new ArrayList<>();
    private static int numbers;

    private Shots() {}

    static void fire(ServerLevel level, LivingEntity owner, String scene, String object, Vec3 from, Vec3 speed, double gravity, Load load) {
        if (shots.size() >= MOST) {
            return;
        }
        Shot shot = new Shot();
        shot.number = ++numbers;
        shot.level = level;
        shot.owner = owner;
        shot.from = from;
        shot.speed = speed;
        shot.gravity = gravity;
        shot.load = load;
        shots.add(shot);
        JsonObject json = Message.json("scene_shot");
        json.addProperty("n", shot.number);
        json.addProperty("id", scene);
        json.addProperty("object", object);
        json.addProperty("dimension", level.dimension().identifier().toString());
        json.addProperty("gravity", gravity);
        JsonArray way = new JsonArray();
        for (double v : new double[] {from.x, from.y, from.z, speed.x, speed.y, speed.z}) {
            way.add(v);
        }
        json.add("way", way);
        WorldScenes.get().broadcast(Message.of(json));
    }

    /** A direction a little beside another, by at most so many degrees. */
    static Vec3 beside(Vec3 way, double degrees, net.minecraft.util.RandomSource random) {
        if (degrees <= 0) {
            return way.normalize();
        }
        double much = Math.tan(Math.toRadians(degrees)) * Math.sqrt(random.nextDouble()), turn = random.nextDouble() * Math.PI * 2;
        Vec3 ahead = way.normalize(), side = ahead.cross(Math.abs(ahead.y) > 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0)).normalize(), up = side.cross(ahead);
        return ahead.add(side.scale(Math.cos(turn) * much)).add(up.scale(Math.sin(turn) * much)).normalize();
    }

    static void tick() {
        for (Shot shot : List.copyOf(shots)) {
            Vec3 from = shot.at(shot.age), to = shot.at(++shot.age);
            if (shot.age > LIFE || !shot.level.isLoaded(BlockPos.containing(to)) || to.y < shot.level.getMinY() - 16) {
                end(shot, to);
                continue;
            }
            Entity watcher = shot.owner;
            BlockHitResult wall = shot.level.clip(watcher == null ? new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty())
                    : new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, watcher));
            Vec3 reached = wall.getType() == HitResult.Type.MISS ? to : wall.getLocation();
            LivingEntity touched = null;
            double nearest = Double.MAX_VALUE;
            for (Entity entity : shot.level.getEntities(shot.owner, new AABB(from, reached).inflate(1), e -> e instanceof LivingEntity && e.isAlive() && !e.isSpectator() && e != shot.owner)) {
                var hit = entity.getBoundingBox().inflate(0.2).clip(from, reached);
                double away = entity.getBoundingBox().inflate(0.2).contains(from) ? 0 : hit.map(p -> p.distanceToSqr(from)).orElse(Double.MAX_VALUE);
                if (away < nearest) {
                    nearest = away;
                    touched = (LivingEntity) entity;
                }
            }
            if (touched != null) {
                Vec3 speed = to.subtract(from);
                hurt(shot.level, shot.owner, touched, shot.load.damage, shot.load.push, speed);
                if (shot.load.fire > 0) {
                    touched.igniteForSeconds((float) shot.load.fire);
                }
                end(shot, from.add(speed.normalize().scale(Math.sqrt(nearest))));
            } else if (wall.getType() != HitResult.Type.MISS) {
                end(shot, reached);
            }
        }
    }

    /** Something of a scene hurts a creature, and pushes it. */
    static boolean hurt(ServerLevel level, LivingEntity owner, LivingEntity target, double damage, double push, Vec3 way) {
        DamageSource source = owner instanceof Player player ? level.damageSources().playerAttack(player)
                : owner != null ? level.damageSources().mobAttack(owner) : level.damageSources().generic();
        target.setInvulnerableTime(0);
        boolean done = damage <= 0 || target.hurtServer(level, source, (float) damage);
        if (done && push > 0 && way.horizontalDistanceSqr() > 1e-8) {
            target.knockback(0.4 * push, -way.x, -way.z, source, (float) damage);
            moved(target);
        }
        return done;
    }

    /** Players and others are told how it moves now. */
    static void moved(Entity entity) {
        entity.needsSync = true;
        if (entity instanceof net.minecraft.server.level.ServerPlayer player) {
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(player));
        }
    }

    private static void end(Shot shot, Vec3 at) {
        shots.remove(shot);
        if (shot.age <= LIFE) {
            if (shot.load.explosion > 0) {
                shot.level.explode(shot.owner, at.x, at.y, at.z, (float) shot.load.explosion, Level.ExplosionInteraction.MOB);
            } else {
                shot.level.sendParticles(ParticleTypes.CRIT, at.x, at.y, at.z, 6, 0.1, 0.1, 0.1, 0.1);
            }
        }
        JsonObject json = Message.json("scene_shot_end");
        json.addProperty("n", shot.number);
        json.addProperty("ticks", shot.age);
        WorldScenes.get().broadcast(Message.of(json));
    }

    /** For the tests. */
    static int flying() {
        return shots.size();
    }

    static void clear() {
        shots.clear();
    }
}
