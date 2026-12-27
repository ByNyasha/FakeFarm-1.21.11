package fakefarm;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.*;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.Item;
import net.minecraft.state.property.Properties;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.passive.IronGolemEntity;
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
    private static final double FLOOR = 3.0;

    private static class Cube { MagmaCubeEntity e; boolean big; int age, dead; double x, y, z, vy; }
    private static class Drop { ItemEntity e; double x, y, z; }

    private final Map<BlockPos, BlockState> farm = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> old = new HashMap<>();
    private final List<Cube> cubes = new ArrayList<>();
    private final List<Drop> drops = new ArrayList<>();
    private final Random random = new Random();
    private ClientWorld world;
    private BlockPos base;
    private IronGolemEntity golem;
    private Direction forward;
    private int nextId = -500000, ticks, cream, kills;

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
                openChest(player);
                play(Vec3d.ofCenter(pos), SoundEvents.BLOCK_CHEST_OPEN);
            }
            if (state.isOf(Blocks.PALE_OAK_SLAB) && hand == Hand.MAIN_HAND) openDamager(player);
            if (state.isOf(Blocks.JIGSAW) && hand == Hand.MAIN_HAND) {
                if (pos.getY() == base.getY() + 2) {
                    openDamager(player);
                } else {
                    BlockState next = state.cycle(Properties.ORIENTATION);
                    farm.put(pos.toImmutable(), next);
                    place(pos.toImmutable(), next);
                    player.sendMessage(Text.literal("§aПрогрузчик чанков 3x3 активен (визуально)"), true);
                    play(Vec3d.ofCenter(pos), SoundEvents.BLOCK_END_PORTAL_FRAME_FILL);
                }
            }
            return ActionResult.FAIL;
        });

        AttackBlockCallback.EVENT.register((player, w, hand, pos, dir) ->
                w.isClient() && farm.containsKey(pos) ? ActionResult.FAIL : ActionResult.PASS);

        AttackEntityCallback.EVENT.register((player, w, hand, target, hit) -> {
            if (!w.isClient()) return ActionResult.PASS;
            if (target == golem) return ActionResult.FAIL;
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

    private void openChest(PlayerEntity player) {
        SimpleInventory inv = new SimpleInventory(54);
        int left = cream;
        for (int i = 0; i < 54 && left > 0; i++) {
            int n = Math.min(64, left);
            inv.setStack(i, new ItemStack(Items.MAGMA_CREAM, n));
            left -= n;
        }
        MinecraftClient.getInstance().setScreen(new FakeChestScreen(
                GenericContainerScreenHandler.createGeneric9x6(-100, player.getInventory(), inv),
                player.getInventory(), "Фейковый сундук"));
    }

    private void openDamager(PlayerEntity player) {
        SimpleInventory inv = new SimpleInventory(27);
        inv.setStack(11, named(Items.NETHERITE_SWORD, "§cМеч дамагера"));
        inv.setStack(13, named(Items.EXPERIENCE_BOTTLE, "§aОпыт: " + kills * 4));
        inv.setStack(15, named(Items.GOLD_INGOT, "§6Монеты: " + kills * 150));
        MinecraftClient.getInstance().setScreen(new FakeChestScreen(
                GenericContainerScreenHandler.createGeneric9x3(-101, player.getInventory(), inv),
                player.getInventory(), "Дамагер"));
    }

    private ItemStack named(Item item, String name) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponentTypes.CUSTOM_NAME, Text.literal(name));
        return stack;
    }

    private static class FakeChestScreen extends GenericContainerScreen {
        FakeChestScreen(GenericContainerScreenHandler handler, PlayerInventory inv, String title) {
            super(handler, inv, Text.literal(title));
        }

        @Override
        protected void onMouseClick(Slot slot, int slotId, int button, SlotActionType type) {
        }

        @Override
        public void close() {
            client.setScreen(null);
        }
    }

    private void build(ClientWorld w, BlockPos start, Direction facing) {
        world = w;
        Direction right = facing.rotateYClockwise();
        forward = facing;
        base = start.offset(facing, 12);
        Direction front = facing.getOpposite();
        for (int y = 0; y <= 9; y++) {
            for (int u = 0; u < 10; u++) {
                for (int v = 0; v < 24; v++) {
                    int x = u - 4, z = v - 11;
                    boolean wall = u == 0 || u == 9 || v == 0 || v == 23;
                    boolean isFront = v == 0;
                    boolean corner = (u == 0 || u == 9) && (v == 0 || v == 23);
                    boolean center = Math.abs(x) <= 1 && Math.abs(z) <= 1;
                    boolean cross = (x == 0 && Math.abs(z) <= 3) || (z == 0 && Math.abs(x) <= 3);
                    BlockState s = Blocks.AIR.getDefaultState();
                    if (y == 9) s = Blocks.CRYING_OBSIDIAN.getDefaultState();
                    else if (wall) {
                        boolean door = isFront && ((x == 3 && (y == 3 || y == 4))
                                || (x == 0 && y <= 1));
                        if (!door) s = Blocks.CRYING_OBSIDIAN.getDefaultState();
                    } else if (y == 0 && center) s = Blocks.CHEST.getDefaultState().with(ChestBlock.FACING, front);
                    else if (y == 1 && center) s = Blocks.HOPPER.getDefaultState();
                    else if (y == 2) s = (x == 0 && z == 0 ? Blocks.JIGSAW
                            : cross ? Blocks.HOPPER
                            : Math.floorMod(x, 2) == 0 && Math.floorMod(z, 2) == 0 ? Blocks.JIGSAW
                            : Blocks.PACKED_ICE).getDefaultState();
                    else if (y == 3 && Math.abs(x) + Math.abs(z) <= 1) s = Blocks.PALE_OAK_SLAB.getDefaultState();
                    else if (y >= 4 && y <= 8 && Math.abs(x) + Math.abs(z) == 1) s = Blocks.IRON_BARS.getDefaultState();
                    else if (y == 7 && ((Math.abs(x) == Math.abs(z) && (x == 0 || Math.abs(x) == 2))
                            || (x == 0 && Math.abs(z) == 6)))
                        s = Blocks.SPAWNER.getDefaultState();
                    else if (y == 8 && (u == 1 || u == 8) && v % 5 == 1) s = Blocks.SHROOMLIGHT.getDefaultState();
                    if (y == 4 && wall && !isFront && (x == 0 || z == 0)) s = Blocks.JIGSAW.getDefaultState();
                    BlockPos p = base.offset(right, x).offset(facing, z).up(y);
                    old.put(p, w.getBlockState(p));
                    farm.put(p, s);
                    place(p, s);
                }
            }
        }
        for (int step = 1; step <= 3; step++) {
            for (int y = 0; y <= 3 - step; y++) {
                BlockPos p = base.offset(right, 3).offset(facing, -11 - step).up(y);
                BlockState s = Blocks.CRYING_OBSIDIAN.getDefaultState();
                old.put(p, w.getBlockState(p));
                farm.put(p, s);
                place(p, s);
            }
        }

        golem = new IronGolemEntity(EntityType.IRON_GOLEM, w);
        golem.setId(nextId--);
        golem.refreshPositionAndAngles(base.getX() + 0.5, base.getY() + 3.5, base.getZ() + 0.5,
                front.getPositiveHorizontalDegrees(), 0);
        w.addEntity(golem);
        play(Vec3d.ofCenter(base), SoundEvents.BLOCK_END_PORTAL_FRAME_FILL);
    }

    private boolean isDamager(BlockPos p) {
        return p.getY() == base.getY() + 2 && farm.get(p).isOf(Blocks.JIGSAW);
    }

    private boolean nearDamager(Cube c) {
        for (BlockPos p : farm.keySet()) {
            if (isDamager(p) && Math.abs(c.x - p.getX() - 0.5) <= 1.5
                    && Math.abs(c.z - p.getZ() - 0.5) <= 1.5) return true;
        }
        return false;
    }

    private void place(BlockPos p, BlockState s) {
        world.setBlockState(p, s, 18);
        if (world.getBlockEntity(p) instanceof MobSpawnerBlockEntity be) {
            be.setEntityType(EntityType.MAGMA_CUBE, world.getRandom());
        }
    }

    private void remove() {
        old.forEach((p, s) -> world.setBlockState(p, s, 18));
        world.removeEntity(golem.getId(), Entity.RemovalReason.DISCARDED);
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
        kills = 0;
    }

    private Cube addCube(double x, double y, double z, boolean big) {
        Cube c = new Cube();
        c.big = big;
        c.x = x;
        c.y = y;
        c.z = z;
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
        kills++;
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

        golem.setVelocity(Vec3d.ZERO);
        golem.setPosition(base.getX() + 0.5, base.getY() + 3.5, base.getZ() + 0.5);

        if (ticks % 8 == 0) {
            for (BlockPos p : farm.keySet()) {
                if (isDamager(p) && random.nextInt(4) == 0) {
                    world.addParticleClient(ParticleTypes.CRIT,
                            p.getX() + 0.5, p.getY() + 1.2, p.getZ() + 0.5, 0, 0.1, 0);
                }
            }
        }

        if (ticks % 10 == 0) {
            farm.forEach((p, s) -> {
                if (!world.getBlockState(p).isOf(s.getBlock())) place(p, s);
            });
        }

        double cx = base.getX() + 0.5, cz = base.getZ() + 0.5, floor = base.getY() + FLOOR;
        if (ticks % SPAWN_DELAY == 0 && cubes.stream().filter(c -> c.big).count() < MAX_CUBES) {
            int[][] spots = {{0, 0}, {2, 2}, {2, -2}, {-2, 2}, {-2, -2}, {0, 6}, {0, -6}};
            int[] s = spots[random.nextInt(spots.length)];
            Direction right = forward.rotateYClockwise();
            addCube(cx + right.getOffsetX() * s[0] + forward.getOffsetX() * s[1], base.getY() + 4.8,
                    cz + right.getOffsetZ() * s[0] + forward.getOffsetZ() * s[1], true);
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
            c.y = Math.max(floor, c.y + c.vy);
            c.x += (cx - c.x) * 0.06;
            c.z += (cz - c.z) * 0.06;
            c.e.setPosition(c.x, c.y, c.z);
        }

        if (ticks % 12 == 0) {
            boolean hit = false;
            for (Cube c : new ArrayList<>(cubes)) {
                if (c.dead > 0 || c.age < 6) continue;
                if (c.y > floor + 1 || !nearDamager(c)) continue;
                world.addParticleClient(ParticleTypes.SWEEP_ATTACK, c.x, c.y + 0.5, c.z, 0, 0, 0);
                c.e.animateDamage(0);
                if (c.big) split(c); else kill(c);
                hit = true;
            }
            if (hit) {
                play(new Vec3d(cx, floor, cz), SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP);
            }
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