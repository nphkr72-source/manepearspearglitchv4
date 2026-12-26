package com.ghostspear;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The Ghost Spear: a diamond spear with custom data, used with Lunge III.
 *
 * Lunge once: a frozen mannequin copy of you is left behind and the SERVER keeps your body there
 * (your movement packets are ignored), so mobs, bots, commands and other mods only ever see the frozen body.
 * The player entity is not sent to anyone else at all (no body, armor or held items), and you walk around freely.
 *
 * Lunge again, or hit something with the spear charge attack: the server catches up to where you really
 * are, the clone is removed and ghost mode ends. A charge-attack hit deals huge damage, more the further you
 * are from your frozen body.
 *
 * Lunge is detected through data/minecraft/enchantment/lunge.json, which runs data/ghostspear/function/lunge_hook.
 */
public final class GhostSpear {
    private static final String ITEM_TAG = "ghostspear_item";
    private static final int MARKER_AMP = 120;    // amplifier the lunge function uses as a one-tick signal
    private static final double REACH = 4.5;      // charge attack reach, measured from where you really are
    private static final int MIN_CHARGE_TICKS = 10;

    private static final class Ghost {
        final String dim, tag;
        final int bx, bz;
        final double fx, fy, fz; // where the server thinks you are (the frozen body)
        Ghost(String dim, String tag, double fx, double fy, double fz) {
            this.dim = dim; this.tag = tag;
            this.fx = fx; this.fy = fy; this.fz = fz;
            this.bx = (int) Math.floor(fx); this.bz = (int) Math.floor(fz);
        }
    }

    /** Where the real player is, taken from the movement packets the server ignores. */
    private static final class Real {
        double x, y, z;
        float yRot, xRot;
        Real(double x, double y, double z, float yRot, float xRot) {
            this.x = x; this.y = y; this.z = z; this.yRot = yRot; this.xRot = xRot;
        }
    }

    private static final class PendingKill {
        final String dim, tag;
        final int bx, bz;
        int ticks = 3;
        PendingKill(String dim, String tag, int bx, int bz) { this.dim = dim; this.tag = tag; this.bx = bx; this.bz = bz; }
    }

    private static final Map<UUID, Ghost> GHOSTS = new HashMap<>();
    private static final Map<UUID, Real> REAL = new HashMap<>();
    private static final List<PendingKill> KILLS = new ArrayList<>();

    private GhostSpear() {}

    // ---------------------------------------------------------------- item

    public static ItemStack create() {
        ItemStack s = new ItemStack(Items.DIAMOND_SPEAR);
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(ITEM_TAG, true);
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Ghost Spear").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Needs Lunge III."),
                Component.literal("Lunge: leave a frozen body and roam unseen."),
                Component.literal("Lunge again: the server catches up, back to normal."),
                Component.literal("Charge attack hit: snap back and one-shot."))));
        return s;
    }

    public static boolean isGhostSpear(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().contains(ITEM_TAG);
    }

    // ---------------------------------------------------------------- setup

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(GhostSpear::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            GHOSTS.clear();
            REAL.clear();
            KILLS.clear();
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("ghostspear")
                        .requires(src -> src.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            ItemStack s = create();
                            if (!player.getInventory().add(s)) player.drop(s, false);
                            return 1;
                        })));
    }

    /** True while this player is in ghost mode (used by the mixin that hides the player from everyone else). */
    public static boolean isGhost(UUID id) {
        return GHOSTS.containsKey(id);
    }

    /** Makes the server re-check which players should see this player entity. */
    private static void refreshTracking(ServerPlayer p) {
        ((ServerLevel) p.level()).getChunkSource().move(p);
    }

    private static int lungeLevel(ServerLevel level, ItemStack stack) {
        return level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .get(Enchantments.LUNGE)
                .map(h -> EnchantmentHelper.getItemEnchantmentLevel(h, stack))
                .orElse(0);
    }

    private static void run(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static boolean isClone(Entity e) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath().equals("mannequin");
    }

    private static void burst(ServerLevel level, ParticleOptions type, double x, double y, double z, int count, double spread) {
        level.sendParticles(type, x, y, z, count, spread, spread, spread, 0.05);
    }

    // ---------------------------------------------------------------- movement packets (called from the mixin)

    /** Returns true if the packet was swallowed because this player is in ghost mode. */
    public static boolean interceptMove(ServerPlayer p, ServerboundMovePlayerPacket packet) {
        Real r = REAL.get(p.getUUID());
        if (r == null) return false;
        if (packet.hasPosition()) {
            double x = packet.getX(r.x), y = packet.getY(r.y), z = packet.getZ(r.z);
            if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
                r.x = x; r.y = y; r.z = z;
            }
        }
        if (packet.hasRotation()) {
            r.yRot = packet.getYRot(r.yRot);
            r.xRot = packet.getXRot(r.xRot);
            // keep the server-side facing in sync so a second lunge goes where you really look
            p.setYRot(r.yRot);
            p.setXRot(r.xRot);
        }
        return true;
    }

    // ---------------------------------------------------------------- tick

    private static void tick(MinecraftServer server) {
        // delayed clone removal (needs the clone's chunk loaded first)
        Iterator<PendingKill> kit = KILLS.iterator();
        while (kit.hasNext()) {
            PendingKill k = kit.next();
            if (--k.ticks <= 0) {
                run(server, "execute in " + k.dim + " run kill @e[type=minecraft:mannequin,tag=" + k.tag + "]");
                run(server, "execute in " + k.dim + " run forceload remove " + k.bx + " " + k.bz);
                kit.remove();
            }
        }

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            UUID id = p.getUUID();
            ServerLevel sl = (ServerLevel) p.level();

            // Vanilla Lunge fired (see lunge_hook.mcfunction)?
            MobEffectInstance marker = p.getEffect(MobEffects.LUCK);
            if (marker != null && marker.getAmplifier() == MARKER_AMP) {
                p.removeEffect(MobEffects.LUCK);
                onLunge(server, sl, p);
            }

            Ghost g = GHOSTS.get(id);
            if (g != null) checkStrike(server, sl, p, g);
        }

        // ghosts whose player left or died
        List<UUID> gone = new ArrayList<>();
        for (UUID id : GHOSTS.keySet()) {
            ServerPlayer pl = server.getPlayerList().getPlayer(id);
            if (pl == null || !pl.isAlive()) gone.add(id);
        }
        for (UUID id : gone) endGhost(server, id, server.getPlayerList().getPlayer(id), false);
    }

    // ---------------------------------------------------------------- ghost mode

    private static void onLunge(MinecraftServer server, ServerLevel sl, ServerPlayer p) {
        ItemStack stack = p.getMainHandItem();
        if (!isGhostSpear(stack) || lungeLevel(sl, stack) < 3) return;
        if (GHOSTS.containsKey(p.getUUID())) {
            endGhost(server, p.getUUID(), p, true);
        } else {
            startGhost(server, sl, p);
        }
    }

    private static void startGhost(MinecraftServer server, ServerLevel sl, ServerPlayer p) {
        UUID id = p.getUUID();
        Vec3 o = p.position(); // the server keeps the body here from now on
        String dim = sl.dimension().identifier().toString();
        String tag = "ghostspear_clone_" + id;
        String name = p.getName().getString();

        // Frozen copy of the player's body (a mannequin with the player's skin and gear).
        run(server, String.format(Locale.ROOT,
                "execute in %s run summon minecraft:mannequin %.3f %.3f %.3f "
                        + "{profile:\"%s\",immovable:1b,Invulnerable:1b,hide_description:1b,"
                        + "Tags:[\"ghostspear_clone\",\"%s\"],Rotation:[%.1ff,0.0f]}",
                dim, o.x, o.y, o.z, name, tag, p.getYRot()));
        for (String slot : new String[]{"armor.head", "armor.chest", "armor.legs", "armor.feet",
                "weapon.mainhand", "weapon.offhand"}) {
            run(server, "execute in " + dim + " as @e[type=minecraft:mannequin,tag=" + tag
                    + ",limit=1] run item replace entity @s " + slot + " from entity " + id + " " + slot);
        }

        Ghost g = new Ghost(dim, tag, o.x, o.y, o.z);
        GHOSTS.put(id, g);
        REAL.put(id, new Real(o.x, o.y, o.z, p.getYRot(), p.getXRot()));
        refreshTracking(p); // everyone else's client forgets this player entirely (no body, armor or items)
        burst(sl, ParticleTypes.SOUL, o.x, o.y + 1.0, o.z, 25, 0.4);
        p.displayClientMessage(Component.literal("Ghost mode: ON"), true);
    }

    /** Ends ghost mode. With catchUp the server position jumps to where the player really is. */
    private static void endGhost(MinecraftServer server, UUID id, ServerPlayer p, boolean catchUp) {
        Ghost g = GHOSTS.remove(id);
        Real r = REAL.remove(id); // from now on movement packets are handled normally again
        if (g == null) return;
        if (p != null) {
            if (catchUp && r != null) {
                String dim = ((ServerLevel) p.level()).dimension().identifier().toString();
                run(server, String.format(Locale.ROOT, "execute in %s run tp %s %.4f %.4f %.4f %.2f %.2f",
                        dim, id, r.x, r.y, r.z, r.yRot, r.xRot));
                p.resetFallDistance();
            }
            refreshTracking(p); // everyone else sees the player entity again
            p.displayClientMessage(Component.literal("Ghost mode: OFF"), true);
            burst((ServerLevel) p.level(), ParticleTypes.SOUL, p.getX(), p.getY() + 1.0, p.getZ(), 25, 0.4);
        }
        // load the clone's chunk first, then kill it a few ticks later
        run(server, "execute in " + g.dim + " run forceload add " + g.bx + " " + g.bz);
        KILLS.add(new PendingKill(g.dim, g.tag, g.bx, g.bz));
    }

    // ---------------------------------------------------------------- charge attack

    private static void checkStrike(MinecraftServer server, ServerLevel sl, ServerPlayer p, Ghost g) {
        Real r = REAL.get(p.getUUID());
        if (r == null) return;
        if (!p.isUsingItem() || !isGhostSpear(p.getUseItem()) || p.getTicksUsingItem() < MIN_CHARGE_TICKS) return;

        // the vanilla charge hit uses the frozen body's position, so we look from where you really are
        double yaw = Math.toRadians(r.yRot);
        double pitch = Math.toRadians(r.xRot);
        Vec3 look = new Vec3(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        Vec3 eye = new Vec3(r.x, r.y + p.getEyeHeight(), r.z);
        Vec3 end = eye.add(look.scale(REACH));

        LivingEntity victim = null;
        double best = Double.MAX_VALUE;
        AABB box = new AABB(eye, end).inflate(1.5);
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != p && e.isAlive() && !isClone(e))) {
            AABB bb = e.getBoundingBox().inflate(0.3);
            Optional<Vec3> hit = bb.clip(eye, end);
            if (hit.isPresent() || bb.contains(eye)) {
                double d = hit.map(eye::distanceTo).orElse(0.0);
                if (d < best) {
                    best = d;
                    victim = e;
                }
            }
        }
        if (victim == null) return;

        // the further you are from your frozen body, the harder the hit
        double dx = r.x - g.fx, dy = r.y - g.fy, dz = r.z - g.fz;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float damage = (float) (200.0 + dist * 20.0);

        endGhost(server, p.getUUID(), p, true); // the server catches up first
        victim.invulnerableTime = 0;
        victim.hurtServer(sl, sl.damageSources().playerAttack(p), damage);
        sl.sendParticles(ParticleTypes.SONIC_BOOM, victim.getX(), victim.getY() + victim.getBbHeight() / 2.0,
                victim.getZ(), 1, 0, 0, 0, 0);
        p.displayClientMessage(Component.literal(String.format(Locale.ROOT,
                "Ghost strike! %.0f blocks from your body, %.0f damage", dist, damage)), true);
    }
}
