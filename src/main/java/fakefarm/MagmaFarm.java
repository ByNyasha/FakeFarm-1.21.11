package fakefarm;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.*;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.mob.MagmaCubeEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.*;

public class MagmaFarm {
    private static final int MAX_CUBES = 6;
    private static final int SPAWN_DELAY = 30;
    private static final double FLOOR = 2.6;

    private static class Cube { MagmaCubeEntity e; boolean big; int age, dead; double vy; }
    private static class Drop { ItemEntity e; double x, y, z; }

    private final Map<BlockPos, BlockState> farm = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> old = new HashMap<>();
    private final List<Cube> cubes = new ArrayList<>();
    private final List<Drop> drops = new ArrayList<>();
    private final Random random = new Random();
    private ClientWorld world;
    private BlockPos base;
    private int nextId = -500000, ticks, cream;

    void register() {
        UseBlockCallback.EVENT.register((player, w, hand, hit) -> {
            if (!w.isClient()) return ActionResult.PASS;
            boolean rod = hand == Hand.MAIN_HAND && player.getStackInHand(hand).isOf(Items.BLAZE_ROD);
            BlockPos pos = hit.getBlockPos();
            if (rod && player.isSneaking()) {
                if (base == null) build((ClientWorld) w, pos.up(), player.getHorizontalFacing());
                else remove();
                return ActionResult.FAIL;
            }
            BlockState state = farm.get(pos);
            if (state == null) return ActionResult.PASS;
            if (state.isOf(Blocks.CHEST)) {
                player.sendMessage(Text.literal("§6В сундуках: " + cream + " магма-крема (визуально)"), true);
                play(Vec3d.ofCenter(pos), SoundEvents.BLOCK_CHEST_OPEN);
            }
            return ActionResult.FAIL;
        });

        AttackBlockCallback.EVENT.register((player, w, hand, pos, dir) ->
                w.isClient() && farm.containsKey(pos) ? ActionResult.FAIL : ActionResult.PASS);

        AttackEntityCallback.EVENT.register((player, w, hand, target, hit) -> {
            if (!w.isClient()) return ActionResult.PASS;
            for (Cube c : new ArrayList<>(cubes)) {
                if (c.e != target) continue;
                if (c.dead == 0) {
                    if (c.big) split(c); else kill(c);
                }
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void build(ClientWorld w, BlockPos start, Direction facing) {
        world = w;
        base = start.offset(facing, 4);
        Direction front = facing.getOpposite();
        for (int y = 0; y <= 9; y++) {
            for (int x = -4; x <= 4; x++) {
                for (int z = -4; z <= 4; z++) {
                    boolean wall = Math.abs(x) == 4 || Math.abs(z) == 4;
                    boolean isFront = x * front.getOffsetX() + z * front.getOffsetZ() == 4;
                    boolean center = Math.abs(x) <= 1 && Math.abs(z) <= 1;
                    BlockState s = Blocks.AIR.getDefaultState();
                    if (y == 9) s = Blocks.CRYING_OBSIDIAN.getDefaultState();
                    else if (wall) {
                        if (!isFront || Math.abs(x) == Math.abs(z)) s = Blocks.CRYING_OBSIDIAN.getDefaultState();
                        else if (y >= 2) s = Blocks.GLASS.getDefaultState();
                    } else if (y == 0 && center) s = Blocks.CHEST.getDefaultState().with(ChestBlock.FACING, front);
                    else if (y == 1 && center) s = Blocks.HOPPER.getDefaultState();
                    else if (y == 2) s = (center ? Blocks.STONECUTTER : Blocks.PACKED_ICE).getDefaultState();
                    else if (y == 7 && Math.abs(x) == Math.abs(z) && (x == 0 || Math.abs(x) == 2))
                        s = Blocks.SPAWNER.getDefaultState();
                    else if (y == 8 && Math.abs(x) == 3 && Math.abs(z) == 3) s = Blocks.SHROOMLIGHT.getDefaultState();
                    BlockPos p = base.add(x, y, z);
                    old.put(p, w.getBlockState(p));
                    farm.put(p, s);
                    place(p, s);
                }
            }
        }
        play(Vec3d.ofCenter(base), SoundEvents.BLOCK_END_PORTAL_FRAME_FILL);
    }

    private void place(BlockPos p, BlockState s) {
        world.setBlockState(p, s, 18);
        if (world.getBlockEntity(p) instanceof MobSpawnerBlockEntity be)
            be.setEntityType(EntityType.MAGMA_CUBE, world.getRandom());
    }

    private void remove() {
        old.forEach((p, s) -> world.setBlockState(p, s, 18));
        cubes.forEach(c -> world.removeEntity(c.e.getId(), Entity.RemovalReason.DISCARDED));
        drops.forEach(d -> world.removeEntity(d.e.getId(), Entity.RemovalReason.DISCARDED));
        clear();
    }

    private void clear() {
        farm.clear();
        old.clear();
        cubes.clear();
        drops.clear();
        base = null;
        cream = 0;
    }

    private Cube addCube(double x, double y, double z, boolean big) {
        Cube c = new Cube();
        c.big = big;
        c.e = new MagmaCubeEntity(EntityType.MAGMA_CUBE, world);
        c.e.setId(nextId--);
        c.e.setSize(big ? 4 : 2, true);
        c.e.refreshPositionAndAngles(x, y, z, random.nextInt(360), 0);
        world.addEntity(c.e);
        cubes.add(c);
        return c;
    }

    private void split(Cube c) {
        Vec3d at = c.e.getEntityPos();
        world.removeEntity(c.e.getId(), Entity.RemovalReason.DISCARDED);
        cubes.remove(c);
        for (int i = 0; i < 3; i++) {
            double a = i * Math.PI * 2 / 3;
            addCube(at.x + Math.cos(a) * 0.8, at.y, at.z + Math.sin(a) * 0.8, false).vy = 0.25;
        }
        play(at, SoundEvents.ENTITY_MAGMA_CUBE_SQUISH);
    }

    private void kill(Cube c) {
        c.dead = 1;
        c.e.setHealth(0);
        c.e.animateDamage(0);
        play(c.e.getEntityPos(), SoundEvents.ENTITY_MAGMA_CUBE_DEATH_SMALL);
        Drop d = new Drop();
        d.x = c.e.getX();
        d.y = base.getY() + FLOOR + 0.4;
        d.z = c.e.getZ();
        d.e = new ItemEntity(world, d.x, d.y, d.z, new ItemStack(Items.MAGMA_CREAM, 1 + random.nextInt(3)));
        d.e.setId(nextId--);
        d.e.setNoGravity(true);
        world.addEntity(d.e);
        drops.add(d);
    }

    private void tick(MinecraftClient client) {
        if (base == null) return;
        if (client.world != world) { clear(); return; }
        if (client.isPaused()) return;
        ticks++;
        if (ticks % 10 == 0) {
            farm.forEach((p, s) -> {
                if (!world.getBlockState(p).isOf(s.getBlock())) place(p, s);
            });
        }
        double cx = base.getX() + 0.5, cz = base.getZ() + 0.5, floor = base.getY() + FLOOR;
        if (ticks % SPAWN_DELAY == 0 && cubes.stream().filter(c -> c.big).count() < MAX_CUBES) {
            int[][] spots = {{0, 0}, {2, 2}, {2, -2}, {-2, 2}, {-2, -2}};
            int[] s = spots[random.nextInt(spots.length)];
            addCube(cx + s[0], base.getY() + 4.8, cz + s[1], true);
        }
        for (Cube c : new ArrayList<>(cubes)) {
            if (c.dead > 0) {
                if (++c.dead > 20) {
                    world.removeEntity(c.e.getId(), Entity.RemovalReason.KILLED);
                    cubes.remove(c);
                }
                continue;
            }
            c.age++;
            c.vy -= 0.04;
            double y = Math.max(floor, c.e.getY() + c.vy);
            double x = c.e.getX() + (cx - c.e.getX()) * 0.06;
            double z = c.e.getZ() + (cz - c.e.getZ()) * 0.06;
            c.e.setPosition(x, y, z);
            if (y > floor) continue;
            c.vy = 0;
            boolean onDamager = Math.abs(x - cx) < 1.3 && Math.abs(z - cz) < 1.3;
            if (c.big && onDamager) {
                world.addParticleClient(ParticleTypes.SWEEP_ATTACK, x, y + 0.5, z, 0, 0, 0);
                split(c);
            } else if (!c.big && c.age > 12) kill(c);
        }
        for (Iterator<Drop> it = drops.iterator(); it.hasNext(); ) {
            Drop d = it.next();
            d.x += (cx - d.x) * 0.15;
            d.z += (cz - d.z) * 0.15;
            d.y -= 0.06;
            d.e.setVelocity(Vec3d.ZERO);
            d.e.setPosition(d.x, d.y, d.z);
            if (d.y <= base.getY() + 0.7) {
                cream += d.e.getStack().getCount();
                play(d.e.getEntityPos(), SoundEvents.ENTITY_ITEM_PICKUP);
                world.removeEntity(d.e.getId(), Entity.RemovalReason.DISCARDED);
                it.remove();
            }
        }
    }

    private void play(Vec3d p, SoundEvent sound) {
        world.playSoundClient(p.x, p.y, p.z, sound, SoundCategory.BLOCKS, 0.6f, 1f, false);
    }
}
