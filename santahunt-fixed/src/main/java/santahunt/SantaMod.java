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

    /** One Santa per player. */
    private static class Hunt {
        SantaEntity santa;
        int respawnTimer = 100, awayTimer, lonelyTimer;
    }
    private static final Map<UUID, Hunt> HUNTS = new HashMap<>();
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
                if (finished) { finished = false; deaths = 0; removeAll(); }
                active = true;
                paused = false;
                say(s, "Ho ho ho! One Santa per player is coming...");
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
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> { save(s); HUNTS.clear(); dragon = null; });
        ServerTickEvents.END_SERVER_TICK.register(SantaMod::tick);

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (finished) return;
            for (Hunt h : HUNTS.values()) {
                if (entity != h.santa) continue;
                deaths++;
                h.santa.cleanup();
                h.santa = null;
                h.respawnTimer = 200;
                MinecraftServer s = ((ServerLevel) entity.level()).getServer();
                say(s, "A Santa will be back in 10 seconds, and stronger (level " + deaths + ").");
                save(s);
                return;
            }
        });
    }

    private static void tick(MinecraftServer server) {
        if (!active) return;

        if (!finished && dragonDied(server)) {
            escape(server);
            return;
        }
        if (finished) return;

        for (Hunt h : HUNTS.values()) if (alive(h.santa)) h.santa.setFrozen(paused);
        if (paused) return;

        // remove the Santas of players who left
        HUNTS.entrySet().removeIf(e -> {
            if (server.getPlayerList().getPlayer(e.getKey()) != null) return false;
            remove(e.getValue());
            return true;
        });

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            Hunt h = HUNTS.computeIfAbsent(p.getUUID(), id -> new Hunt());
            if (!p.isAlive() || p.isCreative() || p.isSpectator()) {
                if (h.santa != null) {
                    remove(h);
                    h.respawnTimer = 100;   // 5 seconds of safety after respawning
                }
                h.lonelyTimer = 0;
                continue;
            }
            if (!alive(h.santa)) {
                h.santa = null;
                h.lonelyTimer++;
                if (h.respawnTimer-- <= 0 || h.lonelyTimer >= 6000) spawnNear(h, p);
                continue;
            }
            h.santa.target = p;
            boolean tooFar = h.santa.level() != p.level() || h.santa.distanceTo(p) > 85
                    || h.santa.getY() < h.santa.level().getMinY() - 5;
            h.awayTimer = tooFar ? h.awayTimer + 1 : 0;
            // backup: no Santa within 48 blocks for 5 minutes
            boolean near = h.santa.level() == p.level() && h.santa.distanceTo(p) <= 48;
            h.lonelyTimer = near ? 0 : h.lonelyTimer + 1;
            if (h.awayTimer > 60 || h.lonelyTimer >= 6000) {   // 3 second grace period
                spawnNear(h, p);
                h.awayTimer = 0;
                h.lonelyTimer = 0;
            }
        }
    }

    private static boolean alive(SantaEntity santa) {
        return santa != null && !santa.isRemoved() && santa.isAlive();
    }

    private static void remove(Hunt h) {
        if (h.santa == null) return;
        h.santa.cleanup();
        h.santa.discard();
        h.santa = null;
    }

    private static void removeAll() {
        HUNTS.values().forEach(SantaMod::remove);
        HUNTS.clear();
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
        say(server, "The dragon is dead! The Santas are running away on their sleighs!");
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            Hunt h = HUNTS.computeIfAbsent(p.getUUID(), id -> new Hunt());
            spawnNear(h, p);   // bring him close so everyone sees him leave
            if (h.santa != null) h.santa.flee();
        }
        save(server);
    }

    /** Moves Santa (or creates him) behind a player, in that player's dimension. */
    private static void spawnNear(Hunt h, ServerPlayer p) {
        ServerLevel level = (ServerLevel) p.level();
        BlockPos spot = findSpot(p);
        float health = alive(h.santa) ? h.santa.getHealth() : -1;
        remove(h);
        SantaEntity santa = SANTA.create(level, EntitySpawnReason.MOB_SUMMONED);
        if (santa == null) return;
        santa.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0, 0);
        santa.powerUp(deaths);
        if (health > 0) santa.setHealth(health);
        santa.target = p;
        level.addFreshEntity(santa);
        h.santa = santa;
    }

    /** A spot 16 to 24 blocks away, behind the player or to the back left or right. */
    private static BlockPos findSpot(ServerPlayer p) {
        ServerLevel level = (ServerLevel) p.level();
        BlockPos center = p.blockPosition();
        for (int i = 0; i < 24; i++) {
            double a = Math.toRadians(p.getYRot() + 180 + Math.random() * 140 - 70);
            double r = 16 + Math.random() * 8;
            BlockPos base = center.offset((int) Math.round(-Math.sin(a) * r), 0, (int) Math.round(Math.cos(a) * r));
            for (int dy = 8; dy >= -12; dy--) {
                BlockPos pos = base.above(dy);
                if (level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()
                        && !level.getBlockState(pos.below()).isAir()
                        && level.getFluidState(pos.below()).isEmpty()) return pos;
            }
        }
        double behind = Math.toRadians(p.getYRot() + 180);
        BlockPos fallback = center.offset((int) Math.round(-Math.sin(behind) * 20), 0,
                (int) Math.round(Math.cos(behind) * 20));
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
        HUNTS.clear();
        try (InputStream in = Files.newInputStream(file(s))) {
            p.load(in);
        } catch (IOException ignored) { }
        active = Boolean.parseBoolean(p.getProperty("active"));
        paused = Boolean.parseBoolean(p.getProperty("paused"));
        finished = Boolean.parseBoolean(p.getProperty("finished"));
        deaths = Integer.parseInt(p.getProperty("deaths", "0"));
    }
}
