package santahunt;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

public class SantaEntity extends PathfinderMob {
    // Blocks per tick. Each is about 90% of what a player does.
    private static final double RUN = 0.253;        // sprinting
    private static final double SWIM = 0.099;       // swimming
    private static final double SPRINT_SWIM = 0.176; // when the player sprint swims
    private static final double LAVA_SWIM = 0.036;  // wading through lava
    private static final double BOAT_SPEED = 0.4;   // boat drag takes 10%, leaving 0.36

    ServerPlayer target;
    private Path path;
    private int attackCooldown, mineTicks, placeCooldown, clutchTicks, fleeTicks;
    private BlockPos mining, water;
    private Entity boat, clutchBoat, sleigh;
    private boolean clutchRolled, clutchWorks, shielded;
    private int staggerTicks;
    private double pillarY = Double.NaN;

    public SantaEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
        setDropChance(EquipmentSlot.MAINHAND, 0);
        setCustomName(Component.literal("Santa"));
        setCustomNameVisible(true);
    }

    static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 40)      // 20 hearts
                .add(Attributes.ATTACK_DAMAGE, 3)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.FOLLOW_RANGE, 100);
    }

    /** A little more damage and armour for every death, with a cap. */
    void powerUp(int deaths) {
        int n = Math.min(deaths, 10);
        getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(3 + n * 0.75);
        getAttribute(Attributes.ARMOR).setBaseValue(n * 1.5);
    }

    void setFrozen(boolean frozen) {
        setNoAi(frozen);
        shielded = frozen;
    }

    void flee() {
        cleanup();
        setFrozen(false);
        shielded = true;
        setNoGravity(true);
        sleigh = spawn("spruce_boat", position().add(0, 1, 0));
        if (sleigh != null) {
            sleigh.setNoGravity(true);
            startRiding(sleigh);
        }
        fleeTicks = 300;
    }

    /** Removes anything Santa placed or spawned. */
    void cleanup() {
        stopRiding();
        if (boat != null) boat.discard();
        if (clutchBoat != null) clutchBoat.discard();
        if (sleigh != null) sleigh.discard();
        if (water != null && level().getBlockState(water).is(Blocks.WATER))
            level().setBlockAndUpdate(water, Blocks.AIR.defaultBlockState());
        boat = clutchBoat = sleigh = null;
        water = null;
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        if (shielded || !super.hurtServer(level, source, amount)) return false;
        if (source.getEntity() != null) {   // hit by someone: let the knockback happen
            staggerTicks = 10;
            pillarY = Double.NaN;
        }
        return true;
    }

    @Override public boolean shouldBeSaved() { return false; }
    @Override public boolean removeWhenFarAway(double distance) { return false; }
    @Override public boolean canUsePortal(boolean ignorePassenger) { return false; }

    @Override
    protected void customServerAiStep(ServerLevel level) {
        setAirSupply(getMaxAirSupply());
        if (attackCooldown > 0) attackCooldown--;
        if (placeCooldown > 0) placeCooldown--;
        if (clutchTicks > 0 && --clutchTicks == 0) removeClutch();

        if (fleeTicks > 0) { flyAway(level); return; }
        if (target == null || !target.isAlive() || target.level() != level) return;

        getLookControl().setLookAt(target, 30, 30);
        if (distanceTo(target) < 2.8 && attackCooldown == 0 && hasLineOfSight(target)) {
            swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            doHurtTarget(level, target);
            attackCooldown = 20;
        }
        if (useBoat(level)) return;
        if (clutch(level)) return;
        if (staggerTicks > 0) {
            staggerTicks--;
            return;
        }
        move(level);
    }

    private void move(ServerLevel level) {
        double dy = target.getY() - getY();
        double flat = Math.hypot(target.getX() - getX(), target.getZ() - getZ());

        if (!Double.isNaN(pillarY)) { finishPillar(level); return; }

        if (tickCount % 10 == 0) path = getNavigation().createPath(target, 0);
        Vec3 goal = target.position();
        boolean walkable = path != null && path.canReach() && !path.isDone();
        if (walkable) {
            BlockPos next = path.getNextNodePos();
            goal = Vec3.atBottomCenterOf(next);
            if (position().distanceToSqr(goal) < 0.5) path.advance();
        } else if (dy > 1.5 && flat < 5 && onGround()) {
            startPillar(level);
            return;
        } else if (dy < -2 && flat < 3 && onGround()) {
            mine(level, blockPosition().below());
            return;
        }

        Vec3 d = new Vec3(goal.x - getX(), 0, goal.z - getZ());
        if (d.lengthSqr() < 0.04) return;
        d = d.normalize();
        BlockPos ahead = BlockPos.containing(getX() + d.x * 0.8, getY() + 0.1, getZ() + d.z * 0.8);

        if (!walkable) {
            // tunnel through anything in the way
            if (solid(level, ahead.above())) { mine(level, ahead.above()); return; }
            if (solid(level, ahead) && (dy < 0.5 || solid(level, ahead.above(2)))) { mine(level, ahead); return; }
            // bridge over gaps
            // but never over water or lava: he swims those like a player
            if (onGround() && !isInWater() && !isInLava() && dy > -3 && !solid(level, ahead.below())
                    && !solid(level, ahead.below(2)) && !solid(level, ahead.below(3))
                    && !fluidBelow(level, ahead)) place(level, ahead.below());
        }

        double y = getDeltaMovement().y;
        // soul sand and honey slow him by about as much as they slow a player
        double speed = RUN * 0.454 / (1 - 0.546 * getBlockSpeedFactor());
        boolean wet = !isInLava() && (isInWater()
                || !onGround() && !level.getFluidState(blockPosition().below()).isEmpty());
        setPose(wet ? Pose.SWIMMING : Pose.STANDING);   // swimming arm strokes
        if (isInLava()) {
            speed = LAVA_SWIM;
            y = horizontalCollision ? 0.3 : dy > -1 ? 0.05 : -0.04;
        } else if (wet) {
            speed = target.isSwimming() ? SPRINT_SWIM : SWIM;
            // stay chest deep instead of skimming along the surface
            boolean deep = !level.getFluidState(BlockPos.containing(getX(), getY() + 1.0, getZ())).isEmpty();
            y = horizontalCollision ? 0.3 : deep && dy > -1 ? 0.04 : -0.08;
        } else if (onGround() && (horizontalCollision || goal.y > getY() + 0.6)) {
            y = 0.42;
        }
        setDeltaMovement(d.x * speed, y, d.z * speed);
        setYRot((float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90));
    }

    private boolean fluidBelow(ServerLevel level, BlockPos pos) {
        for (int i = 1; i <= 8; i++) {
            if (!level.getFluidState(pos.below(i)).isEmpty()) return true;
        }
        return false;
    }

    private void startPillar(ServerLevel level) {
        BlockPos head = blockPosition().above(2);
        if (solid(level, head)) { mine(level, head); return; }
        pillarY = blockPosition().getY();
        setDeltaMovement(0, 0.42, 0);
    }

    private void finishPillar(ServerLevel level) {
        if (getY() >= pillarY + 1.0) {
            place(level, BlockPos.containing(getX(), pillarY, getZ()));
            pillarY = Double.NaN;
        } else if (onGround() && getDeltaMovement().y <= 0) {
            pillarY = Double.NaN;   // jump failed, try again
        }
    }

    private boolean solid(ServerLevel level, BlockPos pos) {
        return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }

    private void place(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (placeCooldown > 0 || !(state.isAir() || !state.getFluidState().isEmpty())) return;
        level.setBlockAndUpdate(pos, Blocks.SNOW_BLOCK.defaultBlockState());
        swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        placeCooldown = 4;
    }

    private void mine(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        float hardness = state.getDestroySpeed(level, pos);
        if (state.isAir() || hardness < 0) return;   // bedrock etc.
        if (!pos.equals(mining)) { mining = pos; mineTicks = 0; }
        int needed = (int) Math.min(100, 5 + hardness * 6);
        if (++mineTicks % 5 == 0) swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        level.destroyBlockProgress(getId(), pos, mineTicks * 10 / needed);
        if (mineTicks >= needed) {
            level.destroyBlockProgress(getId(), pos, -1);
            level.destroyBlock(pos, true, this);
            mining = null;
        }
    }

    /** Water bucket MLG in the Overworld, boat clutch in the Nether and End. */
    private boolean clutch(ServerLevel level) {
        if (onGround() || isInWater() || isInLava()) { clutchRolled = false; return false; }
        if (fallDistance < 4 || getDeltaMovement().y >= 0) return false;
        int reach = (int) Math.ceil(-getDeltaMovement().y) + 2;
        BlockPos feet = blockPosition();
        for (int i = 0; i <= reach; i++) {
            BlockPos ground = feet.below(i);
            if (!solid(level, ground)) continue;
            if (fallDistance + i < 10) return false;   // shorter falls hurt him
            if (!clutchRolled) {
                clutchRolled = true;
                clutchWorks = random.nextFloat() < 0.6f;   // he can miss!
            }
            if (!clutchWorks) return false;
            removeClutch();
            BlockPos spot = ground.above();
            if (level.dimension() == Level.OVERWORLD) {
                setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
                if (level.getBlockState(spot).isAir()) {
                    level.setBlockAndUpdate(spot, Blocks.WATER.defaultBlockState());
                    water = spot;
                }
            } else {
                setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.OAK_BOAT));
                clutchBoat = spawn("oak_boat", Vec3.atBottomCenterOf(spot));
            }
            fallDistance = 0;
            setDeltaMovement(0, Math.max(getDeltaMovement().y, -0.5), 0);
            swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            clutchTicks = 30;
            return true;
        }
        return false;
    }

    private void removeClutch() {
        if (water != null && level().getBlockState(water).is(Blocks.WATER))
            level().setBlockAndUpdate(water, Blocks.AIR.defaultBlockState());
        if (clutchBoat != null) clutchBoat.discard();
        water = null;
        clutchBoat = null;
        setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
    }

    /** Takes a boat only when the player is in one. */
    private boolean useBoat(ServerLevel level) {
        Entity ride = target.getVehicle();
        boolean targetBoating = ride != null && ride.getType().toString().matches(".*(boat|raft).*");
        boolean wanted = targetBoating && distanceTo(target) > 3;   // only if the player boats
        boolean onWater = !level.getFluidState(blockPosition()).isEmpty()
                && level.getBlockState(blockPosition()).is(Blocks.WATER)
                || boat != null && level.getBlockState(boat.blockPosition().below()).is(Blocks.WATER)
                || boat != null && level.getBlockState(boat.blockPosition()).is(Blocks.WATER);

        if (boat != null && (boat.isRemoved() || getVehicle() != boat || !wanted || !onWater)) {
            stopRiding();
            boat.discard();
            boat = null;
        }
        if (boat == null) {
            if (!wanted || !level.getBlockState(blockPosition()).is(Blocks.WATER)) return false;
            boat = spawn("oak_boat", position().add(0, 0.5, 0));
            if (boat == null) return false;
            startRiding(boat);
        }
        Vec3 d = new Vec3(target.getX() - boat.getX(), 0, target.getZ() - boat.getZ()).normalize();
        boat.setDeltaMovement(d.x * BOAT_SPEED, boat.getDeltaMovement().y, d.z * BOAT_SPEED);
        boat.setYRot((float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90));
        return true;
    }

    private void flyAway(ServerLevel level) {
        // Move the sleigh by position, so boat physics and friction can't stop it
        Entity ride = sleigh != null && !sleigh.isRemoved() && getVehicle() == sleigh ? sleigh : this;
        ride.setDeltaMovement(0, 0, 0);
        ride.setPos(ride.getX() + 0.4, ride.getY() + 0.3, ride.getZ() + 0.2);
        if (ride == this && sleigh != null && !sleigh.isRemoved()) {
            sleigh.setDeltaMovement(0, 0, 0);
            sleigh.setPos(getX(), getY() - 0.4, getZ());
        }
        level.sendParticles(ParticleTypes.SNOWFLAKE, getX(), getY(), getZ(), 8, 0.5, 0.3, 0.5, 0.02);
        if (fleeTicks % 8 == 0)
            level.playSound(null, blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.HOSTILE, 3f, 1.5f);
        if (--fleeTicks == 0) {
            cleanup();
            discard();
        }
    }

    private Entity spawn(String vanillaId, Vec3 at) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(vanillaId));
        Entity e = type.create(level(), EntitySpawnReason.MOB_SUMMONED);
        if (e == null) return null;
        e.snapTo(at.x, at.y, at.z, getYRot(), 0);
        level().addFreshEntity(e);
        return e;
    }
}
