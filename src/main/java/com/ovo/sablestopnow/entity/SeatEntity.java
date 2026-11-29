package com.ovo.sablestopnow.entity;

import com.ovo.sablestopnow.SablestopNow;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * **座位实体**：极简、不可见、零速度；只负责把乘客摆在座位上。
 *
 * <p>为什么要一个实体：Minecraft 的骑乘是 {@code Entity#startRiding(Entity)}，
 * 方块/方块实体当不了载具（Create 的坐垫也是这么做的）。
 *
 * <p>为什么它能跟着 Sable 的动态结构走：Sable 的
 * {@code entities_stick_sublevels} mixin 会记录每个实体的 plot 位置，并在每 tick
 * 用子结构的 {@code logicalPose} 把它摆回世界坐标 —— 只要实体的位置落在结构范围内，
 * 它就自动"粘"在结构上，不需要我们自己写跟随。
 */
public class SeatEntity extends Entity {

    /** 所有实体类型的注册表。 */
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, SablestopNow.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<SeatEntity>> TYPE =
            ENTITIES.register("seat", () -> EntityType.Builder
                    .<SeatEntity>of(SeatEntity::new, MobCategory.MISC)
                    .sized(0.05f, 0.05f)
                    .noSummon()
                    .build("seat"));

    public SeatEntity(final EntityType<?> type, final Level level) {
        super(type, level);
        this.noPhysics = true;
        setInvisible(true);
    }

    public static void register(final IEventBus bus) {
        ENTITIES.register(bus);
    }

    @Override
    protected void defineSynchedData(final SynchedEntityData.Builder builder) {
    }

    @Override
    protected void readAdditionalSaveData(final CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(final CompoundTag tag) {
    }

    @Override
    public void tick() {
        super.tick();
        setDeltaMovement(Vec3.ZERO);
        // 没人坐、又过了一小会儿 ⇒ 自己消失（避免结构上残留一堆空座位）
        if (!level().isClientSide && getPassengers().isEmpty() && tickCount > 40) {
            discard();
        }
    }

    @Override
    public void setDeltaMovement(final Vec3 movement) {
        super.setDeltaMovement(Vec3.ZERO);
    }

    @Override
    protected void positionRider(final Entity passenger, final MoveFunction move) {
        move.accept(passenger, getX(), getY() + 0.35, getZ());
    }

    @Override
    public void onPassengerTurned(final Entity passenger) {
        // 座位不限制扭头（玩家可以自由环顾）
    }

    @Override
    protected boolean canRide(final Entity passenger) {
        return true;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean hurt(final DamageSource source, final float amount) {
        return false;
    }
}
