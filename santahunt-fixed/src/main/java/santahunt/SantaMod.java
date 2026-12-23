package santahunt;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

public class SantaMod implements ModInitializer {
    public static final String ID = "santahunt";
    public static EntityType<SantaEntity> SANTA;

    // game state (saved per world)
    static boolean active, paused, finished;
    static int deaths;

    private static SantaEntity santa;
    private static int respawnTimer, awayTimer;
    private static EnderDragon dragon;

    @Override
    public void onInitialize() {
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE,
                Identifier.fromNamespaceAndPath(ID, "santa"));
        SANTA = Registry.register(BuiltInRegistries.ENTITY_TYPE, key,
                EntityType.Builder.of(SantaEntity::new, MobCategory.MISC)
                        .sized(0.6f, 1.8f).fireImmune().clientTrackingRange(10).build(key));
        FabricDefaultAttributeRegistry.register(SANTA, SantaEntity.attributes());

        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> {
            dispatcher.register(Commands.literal("start").executes(c -> {
                MinecraftServer s = c.getSource().getServer();
                if (finished) { finished = false; deaths = 0; }
                active = true;
                paused = false;
                respawnTimer = 100;
                say(s, "Ho ho ho! Santa is coming. You have 5 seconds...");
                save(s);
                return 1;
            }));
            dispatcher.register(Commands.literal("santaflee").executes(c -> {
                escape(c.getSource().getServer());
                return 1;
            }));
            dispatcher.register(Commands.literal("pause").executes(c -> {
                paused = true;
                say(c.getSource().getServer(), "Santa is paused. Use /start to resume.");
                save(c.getSource().getServer());
                return 1;
            }));
        });

        ServerLifecycleEvents.SERVER_STARTED.register(SantaMod::load);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> { save(s); santa = null; dragon = null; });
        ServerTickEvents.END_SERVER_TICK.register(SantaMod::tick);

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity == santa && !finished) {
                deaths++;
                santa.cleanup();
                santa = null;
                respawnTimer = 200;
                MinecraftServer s = ((ServerLevel) entity.level()).getServer();
                say(s, "Santa will be back in 10 seconds, and stronger (level " + deaths + ").");
                save(s);
            }
        });
    }

    private static void tick(MinecraftServer server) {
        if (!active) return;
        boolean alive = santa != null && !santa.isRemoved() && santa.isAlive();

        if (!finished && dragonDied(server)) {
            escape(server);
            return;
        }
        if (finished) return;

        if (alive) santa.setFrozen(paused);
        if (paused) return;

        if (!alive) {
            santa = null;
            if (respawnTimer-- > 0) return;
            ServerPlayer p = closest(server, null);
            if (p != null) spawnNear(p);
            return;
        }

        ServerPlayer target = closest(server, santa);
        santa.target = target;
        if (target == null) return;

        boolean otherDimension = santa.level() != target.level();
        boolean tooFar = otherDimension || santa.distanceTo(target) > 48
                || santa.getY() < santa.level().getMinY() - 5;
        awayTimer = tooFar ? awayTimer + 1 : 0;
        if (awayTimer > 60) {   // 3 second grace period
            spawnNear(target);
            awayTimer = 0;
        }
    }

    private static boolean dragonDied(MinecraftServer server) {
        ServerLevel end = server.getLevel(Level.END);
        if (end == null) return false;
        // also catches a dragon that vanished at once, for example through /kill
        if (dragon != null && dragon.getRemovalReason() == Entity.RemovalReason.KILLED) return true;
        for (EnderDragon d : end.getDragons()) {
            dragon = d;
            if (d.getHealth() <= 0 || d.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.DYING)
                return true;
        }
        return false;
    }

    private static void escape(MinecraftServer server) {
        active = true;
        finished = true;
        paused = false;
        dragon = null;
        say(server, "The dragon is dead! Santa is running away on his sleigh!");
        boolean alive = santa != null && !santa.isRemoved() && santa.isAlive();
        ServerPlayer p = closest(server, alive ? santa : null);
        if (p == null) p = server.getPlayerList().getPlayers().stream().findFirst().orElse(null);
        if (p != null) spawnNear(p);   // bring him close so everyone sees him leave
        if (santa != null) santa.flee();
        save(server);
    }

    /** Closest survival/adventure player. Players in Santa's dimension come first. */
    private static ServerPlayer closest(MinecraftServer server, SantaEntity from) {
        ServerPlayer best = null;
        double bestScore = Double.MAX_VALUE;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!p.isAlive() || p.isCreative() || p.isSpectator()) continue;
            double score = from == null ? 0
                    : from.level() == p.level() ? from.distanceToSqr(p) : 1e18;
            if (score < bestScore) { bestScore = score; best = p; }
        }
        return best;
    }

    /** Moves Santa (or creates him) about 10 blocks from a player, in that player's dimension. */
    private static void spawnNear(ServerPlayer p) {
        ServerLevel level = (ServerLevel) p.level();
        BlockPos spot = findSpot(level, p.blockPosition());
        float health = santa != null && santa.isAlive() ? santa.getHealth() : -1;
        if (santa != null) {
            santa.cleanup();
            santa.discard();
        }
        santa = SANTA.create(level, EntitySpawnReason.MOB_SUMMONED);
        if (santa == null) return;
        santa.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0, 0);
        santa.powerUp(deaths);
        if (health > 0) santa.setHealth(health);
        santa.target = p;
        level.addFreshEntity(santa);
    }

    private static BlockPos findSpot(ServerLevel level, BlockPos center) {
        double start = Math.random() * Math.PI * 2;
        for (int i = 0; i < 16; i++) {
            double a = start + i * Math.PI / 8;
            BlockPos base = center.offset((int) Math.round(Math.cos(a) * 10), 0, (int) Math.round(Math.sin(a) * 10));
            for (int dy = 5; dy >= -8; dy--) {
                BlockPos pos = base.above(dy);
                if (level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()
                        && !level.getBlockState(pos.below()).isAir()) return pos;
            }
        }
        BlockPos fallback = center.offset(10, 0, 0);
        if (level.getBlockState(fallback.below()).isAir())
            level.setBlockAndUpdate(fallback.below(), Blocks.SNOW_BLOCK.defaultBlockState());
        return fallback;
    }

    private static void say(MinecraftServer s, String text) {
        s.getPlayerList().broadcastSystemMessage(Component.literal("[Santa] " + text), false);
    }

    private static Path file(MinecraftServer s) {
        return s.getWorldPath(LevelResource.ROOT).resolve("santahunt.properties");
    }

    private static void save(MinecraftServer s) {
        Properties p = new Properties();
        p.setProperty("active", "" + active);
        p.setProperty("paused", "" + paused);
        p.setProperty("finished", "" + finished);
        p.setProperty("deaths", "" + deaths);
        try (OutputStream out = Files.newOutputStream(file(s))) {
            p.store(out, null);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static void load(MinecraftServer s) {
        Properties p = new Properties();
        santa = null;
        respawnTimer = 100;
        try (InputStream in = Files.newInputStream(file(s))) {
            p.load(in);
        } catch (IOException ignored) { }
        active = Boolean.parseBoolean(p.getProperty("active"));
        paused = Boolean.parseBoolean(p.getProperty("paused"));
        finished = Boolean.parseBoolean(p.getProperty("finished"));
        deaths = Integer.parseInt(p.getProperty("deaths", "0"));
    }
}
