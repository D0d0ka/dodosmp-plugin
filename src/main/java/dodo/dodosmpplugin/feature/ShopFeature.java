package dodo.dodosmpplugin.feature;

import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.shop.ShopData;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.Commands;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ShopFeature implements DodoFeature {
    public static final String ID = "shop";
    public static final String EXPIRY = "dodosmp_shop_expires_at";
    public static final long ELYTRA_LIFETIME = 24 * 60 * 60 * 1000L;
    public static final int SHULKER_PRICE = 12, ELYTRA_PRICE = 48;
    public static final int XP_PRICE = 2, XP_COUNT = 16, SPONGE_PRICE = 6, RENAME_PRICE = 5;
    private static final List<String> PRODUCTS = List.of("shulker_box", "elytra", "experience_bottle", "sponge", "rename");
    public static final int AFK_TICKS = 60 * 20;
    private static final Map<UUID, Activity> ACTIVITY = new HashMap<>();

    /** Input changes count; passive movement and an indefinitely held key do not reset AFK. */
    public static final class Activity {
        private int idle = AFK_TICKS;
        private Input input = Input.EMPTY;
        private float yaw, pitch;
        private boolean sampled;
        public void action() { idle = 0; }
        public boolean tick(Input next, float nextYaw, float nextPitch) {
            if (sampled && (!next.equals(input) || nextYaw != yaw || nextPitch != pitch)) action();
            sampled = true;
            input = next; yaw = nextYaw; pitch = nextPitch;
            if (idle >= AFK_TICKS) return false;
            idle++;
            return true;
        }
    }
    @Override public String getId() { return ID; }
    public static List<String> products() { return PRODUCTS; }
    public static String priceKey(String item) { return "shop_price_" + item; }
    public static int defaultPrice(String item) {
        return switch (item) {
            case "shulker_box" -> SHULKER_PRICE;
            case "elytra" -> ELYTRA_PRICE;
            case "experience_bottle" -> XP_PRICE;
            case "sponge" -> SPONGE_PRICE;
            case "rename" -> RENAME_PRICE;
            default -> throw new IllegalArgumentException("Unknown shop product: " + item);
        };
    }
    public static int price(String item) {
        int fallback = defaultPrice(item);
        int configured = DodoConfig.getInstance().getNumericSetting(priceKey(item), fallback);
        return configured >= 1 ? configured : fallback;
    }
    public static Component priceList() {
        StringBuilder text = new StringBuilder("=== Shop Prices ===\n");
        for (String item : PRODUCTS) {
            text.append(item).append(": ").append(price(item)).append(" coins");
            if (item.equals("experience_bottle")) text.append(" / ").append(XP_COUNT).append(" XP bottles");
            else if (item.equals("rename")) text.append(" / rename");
            else text.append(" / 1 item");
            text.append("\n");
        }
        return Component.literal(text.toString().stripTrailing());
    }
    public static boolean enabled() { return DodoConfig.getInstance().isEnabled(ID); }
    public static ShopData data(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(ShopData.TYPE);
    }
    public static void action(ServerPlayer player) {
        if (enabled()) ACTIVITY.computeIfAbsent(player.getUUID(), id -> new Activity()).action();
    }
    @Override public void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> ACTIVITY.clear());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ACTIVITY.clear());
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> ACTIVITY.remove(handler.player.getUUID()));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            boolean rewards = enabled();
            if (!rewards) ACTIVITY.clear();
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                var activity = rewards ? ACTIVITY.computeIfAbsent(player.getUUID(), id -> new Activity()) : null;
                if (rewards && activity.tick(player.getLastClientInput(), player.getYRot(), player.getXRot())
                        && player.isAlive() && !player.isSpectator()
                        && data(server).activeTick(player.getUUID())) {
                    player.sendSystemMessage(Component.literal("[Shop] +1 coin (5 active minutes). Balance: "
                            + data(server).get(player.getUUID()).coins()));
                }
                // Force expiration and a client inventory update even when the expired item was equipped.
                boolean expired = false;
                for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                    ItemStack stack = player.getInventory().getItem(slot);
                    if (stack.isEmpty() && stack != ItemStack.EMPTY) {
                        player.getInventory().setItem(slot, ItemStack.EMPTY);
                        expired = true;
                    }
                }
                if (expired) player.containerMenu.broadcastChanges();
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> dispatcher.register(
                Commands.literal("shop")
                        .requires(source -> source.isPlayer())
                        .executes(ctx -> show(ctx.getSource().getPlayerOrException()))
                        .then(Commands.literal("prices").executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            if (!available(player)) return 0;
                            player.sendSystemMessage(priceList());
                            return 1;
                        }))
                        .then(Commands.literal("balance").executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            if (!available(player)) return 0;
                            player.sendSystemMessage(Component.literal("[Shop] Balance: " + data(ctx.getSource().getServer())
                                    .get(player.getUUID()).coins() + " coins."));
                            return 1;
                        }))
                        .then(Commands.literal("pay").then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("amount", LongArgumentType.longArg(1)).executes(ctx -> {
                                    ServerPlayer from = ctx.getSource().getPlayerOrException();
                                    if (!available(from)) return 0;
                                    ServerPlayer to = EntityArgument.getPlayer(ctx, "player");
                                    long amount = LongArgumentType.getLong(ctx, "amount");
                                    if (!data(ctx.getSource().getServer()).transfer(from.getUUID(), to.getUUID(), amount)) {
                                        from.sendSystemMessage(Component.literal("[Shop] Payment failed: check your balance and recipient (you cannot pay yourself)."));
                                        return 0;
                                    }
                                    from.sendSystemMessage(Component.literal("[Shop] Sent " + amount + " coins to " + to.getName().getString() + "."));
                                    to.sendSystemMessage(Component.literal("[Shop] " + from.getName().getString() + " sent you " + amount + " coins."));
                                    return 1;
                                }))))
                        .then(Commands.literal("buy").then(Commands.argument("item", StringArgumentType.word())
                                .suggests((ctx, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(PRODUCTS, builder))
                                .executes(ctx -> buy(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "item")))
                                .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    if (!StringArgumentType.getString(ctx, "item").equals("rename")) {
                                        player.sendSystemMessage(Component.literal("[Shop] A name can only be supplied when buying rename."));
                                        return 0;
                                    }
                                    return rename(player, StringArgumentType.getString(ctx, "name"));
                                }))))));
    }
    private static boolean available(ServerPlayer player) {
        if (enabled()) return true;
        player.sendSystemMessage(Component.literal("[Shop] The shop is disabled."));
        return false;
    }
    private static int show(ServerPlayer player) {
        if (!available(player)) return 0;
        player.sendSystemMessage(Component.literal("[Shop] 1 coin / 5 active minutes; AFK timeout: 60 seconds.\n"
                + "/shop balance | /shop pay <player> <amount> | /shop buy <item>\n"
                + "shulker_box: " + price("shulker_box") + " coins; elytra: " + price("elytra")
                + " coins (unbreakable, expires 24 hours after purchase, including offline time).\n"
                + "experience_bottle: " + XP_COUNT + " XP bottles / " + price("experience_bottle") + " coins; sponge: 1 sponge / " + price("sponge") + " coins.\n"
                + "rename: " + price("rename") + " coins; /shop buy rename <name> renames the main-hand item/stack.\n"
                + "Colors: &0–&9, &a–&f; &r resets the color. Example: /shop buy rename &bIce Sword"));
        return 1;
    }
    public static ItemStack elytra(long now) {
        ItemStack stack = new ItemStack(Items.ELYTRA);
        long expires = now + ELYTRA_LIFETIME;
        CompoundTag tag = new CompoundTag();
        tag.putLong(EXPIRY, expires);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        stack.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Expires: " + Instant.ofEpochMilli(expires) + " (UTC)"))));
        return stack;
    }
    public static int buy(ServerPlayer player, String item) {
        if (!available(player)) return 0;
        if (item.equals("rename")) {
            player.sendSystemMessage(Component.literal("[Shop] Hold an item in your main hand and use /shop buy rename <name>. Example: /shop buy rename &bIce Sword"));
            return 0;
        }
        if (!PRODUCTS.contains(item)) {
            player.sendSystemMessage(Component.literal("[Shop] Unknown item. Available: " + String.join(", ", PRODUCTS)));
            return 0;
        }
        if (player.getInventory().getFreeSlot() < 0) {
            player.sendSystemMessage(Component.literal("[Shop] Make room for one free inventory slot."));
            return 0;
        }
        int price = price(item);
        if (!data(player.level().getServer()).spend(player.getUUID(), price)) {
            player.sendSystemMessage(Component.literal("[Shop] You do not have enough coins. Price: " + price));
            return 0;
        }
        ItemStack purchase = switch (item) {
            case "elytra" -> elytra(System.currentTimeMillis());
            case "experience_bottle" -> new ItemStack(Items.EXPERIENCE_BOTTLE, XP_COUNT);
            case "sponge" -> new ItemStack(Items.SPONGE);
            default -> new ItemStack(Items.SHULKER_BOX);
        };
        player.getInventory().add(purchase);
        player.containerMenu.broadcastChanges();
        player.sendSystemMessage(Component.literal("[Shop] Purchased: " + item + " (" + price + " coins)."));
        return 1;
    }

    /** Plain text plus the sixteen legacy color codes; no JSON, events or obfuscated text. */
    public static Component coloredName(String input) {
        String text = input.strip();
        if (text.isEmpty() || text.length() > 256 || text.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '§')) return null;
        MutableComponent name = Component.empty();
        Style style = Style.EMPTY.withItalic(false);
        StringBuilder part = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '&' && i + 1 < text.length()) {
                ChatFormatting color = ChatFormatting.getByCode(Character.toLowerCase(text.charAt(i + 1)));
                if (color != null && (color.isColor() || color == ChatFormatting.RESET)) {
                    if (!part.isEmpty()) { name.append(Component.literal(part.toString()).setStyle(style)); part.setLength(0); }
                    style = Style.EMPTY.withItalic(false);
                    if (color.isColor()) style = style.withColor(color);
                    i++;
                    continue;
                }
            }
            part.append(text.charAt(i));
        }
        if (!part.isEmpty()) name.append(Component.literal(part.toString()).setStyle(style));
        String visible = name.getString();
        return visible.isBlank() || visible.codePointCount(0, visible.length()) > 50 ? null : name;
    }

    public static int rename(ServerPlayer player, String input) {
        if (!available(player)) return 0;
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) {
            player.sendSystemMessage(Component.literal("[Shop] Hold the item you want to rename in your main hand."));
            return 0;
        }
        Component name = coloredName(input);
        if (name == null) {
            player.sendSystemMessage(Component.literal("[Shop] Names must contain 1–50 visible characters. Colors: &0–&9, &a–&f; reset: &r."));
            return 0;
        }
        int price = price("rename");
        if (!data(player.level().getServer()).spend(player.getUUID(), price)) {
            player.sendSystemMessage(Component.literal("[Shop] You do not have enough coins. Price: " + price));
            return 0;
        }
        held.set(DataComponents.CUSTOM_NAME, name);
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        player.sendSystemMessage(Component.literal("[Shop] Item renamed (" + price + " coins): ").append(name));
        return 1;
    }
}
