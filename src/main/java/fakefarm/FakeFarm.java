package fakefarm;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.*;

public class FakeFarm implements ClientModInitializer {
    private static final int MAX_MOBS = 4;
    private static final int SPAWN_DELAY = 60;
    private static final float MAX_HP = 40f;

    private static class Mob { EndermanEntity entity; BlockPos spawner; int dead, cooldown, stuck; boolean angry; Vec3d goal; }
    private static class Loot { ItemEntity entity; int age; }

    private final Map<BlockPos, BlockState> spawners = new HashMap<>();
    private final List<Mob> mobs = new ArrayList<>();
    private final List<Loot> loot = new ArrayList<>();
    private final Random random = new Random();
    private ClientWorld world;
    private int nextId = -1000;
    private int ticks, pearls, lastHit;
    private float fakeDamage, realHealth, shownHealth = -1;

    @Override
    public void onInitializeClient() {
        new MagmaFarm().register();
        UseBlockCallback.EVENT.register((player, w, hand, hit) -> {
            if (!w.isClient()) return ActionResult.PASS;
            BlockPos pos = hit.getBlockPos().toImmutable();
            boolean rod = hand == Hand.MAIN_HAND && player.getStackInHand(hand).isOf(Items.BLAZE_ROD);
            if (spawners.containsKey(pos)) {
                if (rod) remove((ClientWorld) w, pos);
                return ActionResult.FAIL;
            }
            if (rod && w.getBlockState(pos).isOf(Blocks.FURNACE)) {
                spawners.put(pos, w.getBlockState(pos));
                place((ClientWorld) w, pos);
                play((ClientWorld) w, pos.getX(), pos.getY(), pos.getZ(), SoundEvents.BLOCK_END_PORTAL_FRAME_FILL);
                player.swingHand(hand);
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });

        AttackBlockCallback.EVENT.register((player, w, hand, pos, dir) ->
                w.isClient() && spawners.containsKey(pos) ? ActionResult.FAIL : ActionResult.PASS);

        AttackEntityCallback.EVENT.register((player, w, hand, target, hit) -> {
            if (!w.isClient()) return ActionResult.PASS;
            for (Mob mob : mobs) {
                if (mob.entity == target) {
                    attack(player, (ClientWorld) w, mob);
                    return ActionResult.FAIL;
                }
            }
            for (Loot l : loot) if (l.entity == target) return ActionResult.FAIL;
            return ActionResult.PASS;
        });

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void attack(PlayerEntity player, ClientWorld w, Mob mob) {
        EndermanEntity e = mob.entity;
        if (e.getHealth() <= 0) return;

        double damage = 1;
        AttributeModifiersComponent mods = player.getMainHandStack()
                .getOrDefault(DataComponentTypes.ATTRIBUTE_MODIFIERS, AttributeModifiersComponent.DEFAULT);
        for (AttributeModifiersComponent.Entry entry : mods.modifiers()) {
            if (entry.attribute().equals(EntityAttributes.ATTACK_DAMAGE)) damage += entry.modifier().value();
        }
        float charge = player.getAttackCooldownProgress(0.5f);
        damage *= 0.2 + charge * charge * 0.8;
        player.resetLastAttackedTicks();
        anger(player, mob);

        e.setHealth(Math.max(0, e.getHealth() - (float) damage));
        e.animateDamage(0);
        label(e);
        play(w, e.getX(), e.getY(), e.getZ(),
                e.getHealth() > 0 ? SoundEvents.ENTITY_ENDERMAN_HURT : SoundEvents.ENTITY_ENDERMAN_DEATH);

        if (e.getHealth() <= 0) drop(w, e);
    }

    private void drop(ClientWorld w, Entity from) {
        Loot l = new Loot();
        l.entity = new ItemEntity(w, from.getX(), from.getY() + 1, from.getZ(),
                new ItemStack(Items.ENDER_PEARL, 1 + random.nextInt(3)));
        l.entity.setId(nextId--);
        l.entity.setVelocity(random.nextDouble() * 0.1 - 0.05, 0.2, random.nextDouble() * 0.1 - 0.05);
        w.addEntity(l.entity);
        loot.add(l);
    }

    private void tick(MinecraftClient client) {
        if (client.world != world) {
            world = client.world;
            spawners.clear();
            mobs.clear();
            loot.clear();
            pearls = 0;
            fakeDamage = 0;
            shownHealth = -1;
        }
        if (world == null || client.player == null || client.isPaused()) return;
        ticks++;

        for (BlockPos pos : spawners.keySet()) {
            if (!world.getBlockState(pos).isOf(Blocks.SPAWNER)) place(world, pos);
            long count = mobs.stream().filter(m -> m.spawner.equals(pos)).count();
            if (ticks % SPAWN_DELAY == 0 && count < MAX_MOBS
                    && client.player.squaredDistanceTo(pos.toCenterPos()) < 32 * 32) {
                spawn(pos);
            }
        }

        for (Iterator<Mob> it = mobs.iterator(); it.hasNext(); ) {
            Mob m = it.next();
            if (m.entity.isRemoved()) { it.remove(); continue; }
            if (m.entity.getHealth() <= 0) {
                if (++m.dead >= 20) {
                    world.removeEntity(m.entity.getId(), Entity.RemovalReason.KILLED);
                    it.remove();
                }
            } else {
                think(client.player, m);
            }
        }
        updateHearts(client.player);

        for (Iterator<Loot> it = loot.iterator(); it.hasNext(); ) {
            Loot l = it.next();
            if (l.entity.isRemoved()) { it.remove(); continue; }
            if (++l.age > 15 && client.player.squaredDistanceTo(l.entity) < 2.5) {
                pearls += l.entity.getStack().getCount();
                play(world, l.entity.getX(), l.entity.getY(), l.entity.getZ(), SoundEvents.ENTITY_ITEM_PICKUP);
                client.player.sendMessage(Text.literal("Эндер-жемчуг (визуально): " + pearls), true);
                world.removeEntity(l.entity.getId(), Entity.RemovalReason.DISCARDED);
                it.remove();
            }
        }
    }

    private void anger(PlayerEntity player, Mob m) {
        if (m.angry) return;
        m.angry = true;
        m.cooldown = 15;
        m.entity.setTarget(player);
        play(world, m.entity.getX(), m.entity.getY(), m.entity.getZ(), SoundEvents.ENTITY_ENDERMAN_STARE);
    }

    private void calm(Mob m) {
        m.angry = false;
        m.goal = null;
        m.entity.setTarget(null);
    }

    private boolean isStaring(PlayerEntity player, EndermanEntity e) {
        if (player.getEquippedStack(EquipmentSlot.HEAD).isOf(Items.CARVED_PUMPKIN)) return false;
        Vec3d to = e.getEyePos().subtract(player.getEyePos());
        double dist = to.length();
        return dist < 64 && player.getRotationVec(1f).dotProduct(to.normalize()) > 1 - 0.025 / dist
                && player.canSee(e);
    }

    private void think(PlayerEntity player, Mob m) {
        EndermanEntity e = m.entity;
        if (!m.angry && isStaring(player, e)) anger(player, m);
        if (m.cooldown > 0) m.cooldown--;

        double dist = e.distanceTo(player);
        if (m.angry && (dist > 40 || !player.isAlive())) calm(m);

        if (m.angry) {
            face(e, player.getEntityPos());
            if (dist > 1.8) {
                if (!walk(e, player.getEntityPos(), 0.25)) m.stuck++;
                if (m.stuck > 20 || dist > 12) teleport(m, player.getBlockPos());
            } else if (m.cooldown == 0 && player.canSee(e)) {
                hit(player, m);
            }
        } else {
            if (m.goal == null && random.nextInt(80) == 0) {
                m.goal = m.spawner.toBottomCenterPos().add(random.nextInt(11) - 5, 0, random.nextInt(11) - 5);
            }
            if (m.goal != null) {
                face(e, m.goal);
                double dx = m.goal.x - e.getX(), dz = m.goal.z - e.getZ();
                if (dx * dx + dz * dz < 0.25 || !walk(e, m.goal, 0.08)) m.goal = null;
            }
        }
    }

    private void face(EndermanEntity e, Vec3d at) {
        float yaw = (float) Math.toDegrees(Math.atan2(at.z - e.getZ(), at.x - e.getX())) - 90;
        e.setYaw(yaw);
        e.setBodyYaw(yaw);
        e.setHeadYaw(yaw);
    }

    private boolean fits(BlockPos p) {
        if (world.getBlockState(p.down()).getCollisionShape(world, p.down()).isEmpty()) return false;
        for (int i = 0; i < 3; i++) {
            BlockPos q = p.up(i);
            if (!world.getBlockState(q).getCollisionShape(world, q).isEmpty()
                    || !world.getFluidState(q).isEmpty()) return false;
        }
        return true;
    }

    private boolean walk(EndermanEntity e, Vec3d to, double speed) {
        Vec3d dir = new Vec3d(to.x - e.getX(), 0, to.z - e.getZ()).normalize().multiply(speed);
        double x = e.getX() + dir.x, z = e.getZ() + dir.z;
        for (int dy : new int[]{0, 1, -1, -2, -3}) {
            BlockPos p = BlockPos.ofFloored(x, e.getY() + 0.01 + dy, z);
            if (!fits(p)) continue;
            e.setPosition(x, p.getY(), z);
            e.limbAnimator.updateLimb((float) Math.min(1.5, speed * 8), 0.4f);
            return true;
        }
        return false;
    }

    private void teleport(Mob m, BlockPos near) {
        for (int i = 0; i < 16; i++) {
            BlockPos p = near.add(random.nextInt(7) - 3, random.nextInt(3) - 1, random.nextInt(7) - 3);
            if (p.getSquaredDistance(near) < 4 || !fits(p)) continue;
            m.entity.refreshPositionAndAngles(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, m.entity.getYaw(), 0);
            m.stuck = 0;
            play(world, p.getX(), p.getY(), p.getZ(), SoundEvents.ENTITY_ENDERMAN_TELEPORT);
            return;
        }
    }

    private void hit(PlayerEntity player, Mob m) {
        m.cooldown = 20;
        m.stuck = 0;
        lastHit = ticks;
        m.entity.swingHand(Hand.MAIN_HAND);
        fakeDamage += 4;
        player.animateDamage(0);
        play(world, player.getX(), player.getY(), player.getZ(), SoundEvents.ENTITY_PLAYER_HURT);
        if (realHealth - fakeDamage <= 1) {
            fakeDamage = 0;
            mobs.forEach(this::calm);
            player.sendMessage(Text.literal("§cЭндермен победил тебя (понарошку)"), true);
        }
    }

    private void updateHearts(PlayerEntity player) {
        float current = player.getHealth();
        if (current != shownHealth) realHealth = current;
        if (realHealth <= 0) { fakeDamage = 0; return; }
        if (fakeDamage > 0 && ticks - lastHit > 100 && ticks % 20 == 0) fakeDamage = Math.max(0, fakeDamage - 1);
        shownHealth = Math.max(1, realHealth - fakeDamage);
        if (current != shownHealth) player.setHealth(shownHealth);
    }

    private void spawn(BlockPos spawner) {
        for (int i = 0; i < 20; i++) {
            BlockPos p = spawner.add(random.nextInt(7) - 3, 0, random.nextInt(7) - 3);
            if (p.equals(spawner) || world.getBlockState(p.down()).getCollisionShape(world, p.down()).isEmpty()) continue;
            if (!world.getBlockState(p).isAir() || !world.getBlockState(p.up()).isAir()
                    || !world.getBlockState(p.up(2)).isAir()) continue;
            Mob m = new Mob();
            m.spawner = spawner;
            m.entity = new EndermanEntity(EntityType.ENDERMAN, world);
            m.entity.setId(nextId--);
            m.entity.refreshPositionAndAngles(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, 0, 0);
            m.entity.setHealth(MAX_HP);
            label(m.entity);
            world.addEntity(m.entity);
            mobs.add(m);
            play(world, p.getX(), p.getY(), p.getZ(), SoundEvents.ENTITY_ENDERMAN_TELEPORT);
            return;
        }
    }

    private void label(EndermanEntity e) {
        e.setCustomName(Text.literal("§c❤ " + (int) Math.ceil(e.getHealth()) + "/" + (int) MAX_HP));
        e.setCustomNameVisible(true);
    }

    private void place(ClientWorld w, BlockPos pos) {
        w.setBlockState(pos, Blocks.SPAWNER.getDefaultState(), 19);
        if (w.getBlockEntity(pos) instanceof MobSpawnerBlockEntity be) {
            be.setEntityType(EntityType.ENDERMAN, w.getRandom());
        }
    }

    private void remove(ClientWorld w, BlockPos pos) {
        w.setBlockState(pos, spawners.remove(pos), 19);
        for (Iterator<Mob> it = mobs.iterator(); it.hasNext(); ) {
            Mob m = it.next();
            if (!m.spawner.equals(pos)) continue;
            w.removeEntity(m.entity.getId(), Entity.RemovalReason.DISCARDED);
            it.remove();
        }
    }

    private void play(ClientWorld w, double x, double y, double z, SoundEvent sound) {
        w.playSoundClient(x, y, z, sound, SoundCategory.HOSTILE, 1f, 1f, false);
    }
}