package dodo.dodosmpplugin.feature;

import com.mojang.authlib.GameProfile;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.shop.ShopData;
import io.netty.channel.ChannelFutureListener;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

import java.util.UUID;

public final class ShopTests {
    @GameTest
    public void adminMoneyCommandsValidateAmountsAndPreserveProgress(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();
        var data = ShopFeature.data(server);
        UUID offline = UUID.randomUUID();
        String add = "dodosmpplugin settings add money " + offline + " ";
        String remove = "dodosmpplugin settings remove money " + offline + " ";
        boolean enabled = DodoConfig.getInstance().isEnabled(ShopFeature.ID);
        try {
            DodoConfig.getInstance().setEnabled(ShopFeature.ID, false);
            data.activeTick(offline);
            test.assertTrue(dispatcher.execute(add + "100", source) == 1, "Admin can credit offline UUID while shop is disabled");
            test.assertTrue(dispatcher.execute(remove + "30", source) == 1, "Admin can remove coins");
            test.assertTrue(data.get(offline).coins() == 70 && data.get(offline).ticks() == 1,
                    "Balance changes preserve unfinished playtime");
            test.assertTrue(dispatcher.execute(remove + "71", source) == 0, "Overdraft rejected");
            test.assertTrue(dispatcher.execute(add + Long.MAX_VALUE, source) == 0, "Overflow rejected");
            for (String command : java.util.List.of(add + "0", add + "-1", remove + "0", remove + "-1", add + "1.5",
                    add + "9223372036854775808")) {
                boolean rejected = false;
                try { dispatcher.execute(command, source); }
                catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { rejected = true; }
                test.assertTrue(rejected, "Invalid amount rejected: " + command);
            }
            for (String command : java.util.List.of(add + "1", remove + "1")) {
                boolean denied = false;
                try { dispatcher.execute(command, source.withPermission(net.minecraft.server.permissions.PermissionSet.NO_PERMISSIONS)); }
                catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { denied = true; }
                test.assertTrue(denied, "Non-admins cannot change balances");
            }
            test.assertTrue(dispatcher.execute("dodosmpplugin settings add money MissingShopUser 5", source) == 0,
                    "Unknown offline name does not create an account with the wrong UUID");
            test.assertTrue(data.get(offline).coins() == 70, "Rejected commands leave balance unchanged");
            var saved = ShopData.TYPE.codec().encodeStart(com.mojang.serialization.JsonOps.INSTANCE, data).getOrThrow();
            var loaded = ShopData.TYPE.codec().parse(com.mojang.serialization.JsonOps.INSTANCE, saved).getOrThrow();
            test.assertTrue(loaded.get(offline).equals(data.get(offline)), "Admin changes survive save codec");
            test.assertTrue(dispatcher.execute(remove + "70", source) == 1 && data.get(offline).coins() == 0,
                    "Removing exact balance reaches zero");
            test.assertTrue(dispatcher.execute(add + Long.MAX_VALUE, source) == 1, "Maximum valid balance supported");
            test.assertTrue(dispatcher.execute(add + "1", source) == 0 && data.get(offline).coins() == Long.MAX_VALUE,
                    "Adding past maximum cannot wrap balance");
            var player = test.makeMockServerPlayerInLevel();
            try {
                String name = player.getGameProfile().name();
                long before = data.get(player.getUUID()).coins();
                test.assertTrue(dispatcher.execute("dodosmpplugin settings add money " + name + " 7", source) == 1,
                        "Online player can be targeted by name");
                test.assertTrue(data.get(player.getUUID()).coins() == before + 7, "Name resolves to actual player UUID");
                test.assertTrue(dispatcher.execute("dodosmpplugin settings remove money " + name + " 7", source) == 1,
                        "Online balance can be debited by name");
            } finally {
                server.getPlayerList().remove(player);
            }
        } finally {
            DodoConfig.getInstance().setEnabled(ShopFeature.ID, enabled);
        }
        test.succeed();
    }

    @GameTest
    public void xpSpongesAndColoredRenamePurchases(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean before = config.isEnabled(ShopFeature.ID);
        var level = test.getLevel();
        var profile = new GameProfile(UUID.randomUUID(), "ShopProducts");
        var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) { }
        };
        new ServerGamePacketListenerImpl(level.getServer(), connection, player, CommonListenerCookie.createInitial(profile, false));
        var dispatcher = level.getServer().getCommands().getDispatcher();
        var source = player.createCommandSourceStack();
        var data = ShopFeature.data(level.getServer());
        try {
            config.setEnabled(ShopFeature.ID, true);
            data.credit(player.getUUID(), 100);
            test.assertTrue(dispatcher.execute("shop buy experience_bottle", source) == 1, "XP bottles can be bought through command");
            test.assertTrue(player.getInventory().getItem(0).is(Items.EXPERIENCE_BOTTLE)
                    && player.getInventory().getItem(0).getCount() == ShopFeature.XP_COUNT, "Purchase grants full XP bottle pack");
            test.assertTrue(data.get(player.getUUID()).coins() == 100 - ShopFeature.XP_PRICE, "XP price charged exactly");
            test.assertTrue(dispatcher.execute("shop buy sponge", source) == 1, "Sponge can be bought through command");
            test.assertTrue(player.getInventory().getItem(1).is(Items.SPONGE)
                    && player.getInventory().getItem(1).getCount() == 1, "Purchase grants one dry sponge");
            long balance = data.get(player.getUUID()).coins();
            test.assertTrue(balance == 100 - ShopFeature.XP_PRICE - ShopFeature.SPONGE_PRICE, "Sponge price charged exactly");
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++)
                player.getInventory().setItem(slot, new ItemStack(Items.STONE, 64));
            test.assertTrue(dispatcher.execute("shop buy experience_bottle", source) == 0
                    && dispatcher.execute("shop buy sponge", source) == 0, "Physical purchases reject full inventory");
            test.assertTrue(data.get(player.getUUID()).coins() == balance, "Rejected full-inventory purchases cost nothing");
            ItemStack held = ShopFeature.elytra(System.currentTimeMillis());
            held.set(DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Old name"));
            var customData = held.get(DataComponents.CUSTOM_DATA);
            var lore = held.get(DataComponents.LORE);
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, held);
            test.assertTrue(dispatcher.execute("shop buy rename &bJää &6Mõõk&r!", source) == 1, "Rename works even with full inventory");
            var name = held.get(DataComponents.CUSTOM_NAME);
            test.assertTrue(name.getString().equals("Jää Mõõk!"), "Codes become formatting, spaces and Unicode preserved");
            test.assertTrue(name.getSiblings().get(0).getStyle().getColor().getValue() == net.minecraft.ChatFormatting.AQUA.getColor()
                    && name.getSiblings().get(1).getStyle().getColor().getValue() == net.minecraft.ChatFormatting.GOLD.getColor(),
                    "Multiple named segments use requested colors");
            test.assertTrue(name.getSiblings().get(2).getStyle().getColor() == null, "Reset removes preceding color");
            test.assertTrue(held == player.getMainHandItem() && held.getCount() == 1
                    && held.get(DataComponents.CUSTOM_DATA).equals(customData) && held.get(DataComponents.LORE).equals(lore)
                    && held.has(DataComponents.UNBREAKABLE), "Rename changes only name, preserving expiry and item components");
            balance -= ShopFeature.RENAME_PRICE;
            test.assertTrue(data.get(player.getUUID()).coins() == balance, "Rename costs exact price");
            for (String invalid : java.util.List.of("&a&r", "x".repeat(51), " ", "line\nline", "§aBad")) {
                test.assertTrue(ShopFeature.rename(player, invalid) == 0, "Invalid name rejected");
                test.assertTrue(held.get(DataComponents.CUSTOM_NAME).equals(name), "Failed rename preserves original name");
            }
            test.assertTrue(dispatcher.execute("shop buy rename", source) == 0, "Missing name shows usage without charge");
            test.assertTrue(dispatcher.execute("shop buy sponge extra", source) == 0, "Names on physical purchases rejected");
            test.assertTrue(data.get(player.getUUID()).coins() == balance, "Invalid operations never charge");
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            test.assertTrue(ShopFeature.rename(player, "&aEmpty hand") == 0, "Empty hand cannot be renamed");
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, held);
            config.setEnabled(ShopFeature.ID, false);
            test.assertTrue(dispatcher.execute("shop buy sponge", source) == 0
                    && dispatcher.execute("shop buy experience_bottle", source) == 0
                    && dispatcher.execute("shop buy rename &aBlocked", source) == 0, "Feature toggle gates all new purchases");
            test.assertTrue(data.get(player.getUUID()).coins() == balance, "Disabled purchases cost nothing");
            config.setEnabled(ShopFeature.ID, true);
            data.spend(player.getUUID(), balance);
            test.assertTrue(dispatcher.execute("shop buy rename &aNo money", source) == 0
                    && held.get(DataComponents.CUSTOM_NAME).equals(name), "Insufficient funds preserve item name");
            player.getInventory().clearContent();
            test.assertTrue(dispatcher.execute("shop buy sponge", source) == 0
                    && dispatcher.execute("shop buy experience_bottle", source) == 0, "Insufficient funds reject new items");
            test.assertTrue(player.getInventory().isEmpty(), "Failed purchases grant no items");
            test.assertTrue(ShopFeature.coloredName("&A" + "x".repeat(50)).getString().length() == 50,
                    "Uppercase color and exactly fifty visible characters accepted");
            test.assertTrue(ShopFeature.coloredName("Tom & Jerry").getString().equals("Tom & Jerry"), "Literal ampersands preserved");
        } finally {
            config.setEnabled(ShopFeature.ID, before);
        }
        test.succeed();
    }

    @GameTest
    public void configurablePricesApplyImmediatelyAndPersist(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        var level = test.getLevel();
        var dispatcher = server.getCommands().getDispatcher();
        var messages = new java.util.ArrayList<String>();
        var source = server.createCommandSourceStack().withSource(new net.minecraft.commands.CommandSource() {
            @Override public void sendSystemMessage(net.minecraft.network.chat.Component message) { messages.add(message.getString()); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        });
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(ShopFeature.ID);
        var original = new java.util.LinkedHashMap<String, Integer>();
        ShopFeature.products().forEach(item -> original.put(item, config.getNumericSetting(ShopFeature.priceKey(item), ShopFeature.defaultPrice(item))));
        var profile = new GameProfile(UUID.randomUUID(), "ShopPrices");
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
                if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket chat)
                    messages.add(chat.content().getString());
            }
        };
        new ServerGamePacketListenerImpl(server, connection, player, CommonListenerCookie.createInitial(profile, false));
        var playerSource = player.createCommandSourceStack();
        var data = ShopFeature.data(server);
        String set = "dodosmpplugin settings set shop price ";
        try {
            config.setEnabled(ShopFeature.ID, false);
            int value = 20;
            for (String item : ShopFeature.products()) {
                test.assertTrue(dispatcher.execute(set + item + " " + value, source) == 1, "Admin can set price while shop is disabled");
                test.assertTrue(ShopFeature.price(item) == value, "Configured price applies immediately for " + item);
                value++;
            }
            for (String command : java.util.List.of(set + "sponge 0", set + "sponge -1", set + "sponge 1.5", set + "sponge 2147483648")) {
                boolean rejected = false;
                try { dispatcher.execute(command, source); }
                catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { rejected = true; }
                test.assertTrue(rejected, "Invalid price rejected: " + command);
            }
            test.assertTrue(dispatcher.execute(set + "unknown 5", source) == 0, "Unknown products rejected");
            test.assertTrue(dispatcher.execute("dodosmpplugin settings set shop_price_sponge true", source) == 0,
                    "Numeric prices cannot be edited as booleans");
            for (String command : java.util.List.of(set + "sponge 5", "dodosmpplugin settings list shop")) {
                boolean denied = false;
                try { dispatcher.execute(command, source.withPermission(net.minecraft.server.permissions.PermissionSet.NO_PERMISSIONS)); }
                catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { denied = true; }
                test.assertTrue(denied, "Non-admins cannot use price administration");
            }
            test.assertTrue(dispatcher.execute("dodosmpplugin settings list shop", source) == 1, "Admin can list prices while shop disabled");
            test.assertTrue(dispatcher.execute("dodosmpplugin settings list shop price sponge", source) == 1, "Can inspect individual price");
            test.assertTrue(ShopFeature.price("sponge") == 23, "Rejected edits leave price unchanged");
            DodoConfig loaded = DodoConfig.load();
            test.assertTrue(loaded.getNumericSetting(ShopFeature.priceKey("sponge"), -1) == 23, "Command saves prices to disk");
            loaded.setEnabled(ShopFeature.ID, true);
            data.credit(player.getUUID(), 1000);
            for (String item : ShopFeature.products()) {
                player.getInventory().clearContent();
                if (item.equals("rename")) player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_SWORD));
                long before = data.get(player.getUUID()).coins();
                test.assertTrue(dispatcher.execute("shop buy " + item + (item.equals("rename") ? " &aNew name" : ""), playerSource) == 1,
                        "Configured product can be purchased: " + item);
                test.assertTrue(data.get(player.getUUID()).coins() == before - ShopFeature.price(item), "Purchase uses configured price for " + item);
            }
            messages.clear();
            test.assertTrue(dispatcher.execute("shop prices", playerSource) == 1, "Players can list current prices");
            test.assertTrue(messages.stream().anyMatch(text -> text.contains("sponge: 23 coins")), "Player price list uses current price");
            messages.clear();
            dispatcher.execute("shop", playerSource);
            test.assertTrue(messages.stream().anyMatch(text -> text.contains("shulker_box: 20 coins") && text.contains("16 XP bottles / 22 coins")
                    && text.contains("rename: 24 coins")), "Shop menu shows actual configured prices and bundle size");
            test.assertTrue(dispatcher.execute(set + "sponge 1", source) == 1 && ShopFeature.price("sponge") == 1, "Minimum price accepted");
            test.assertTrue(dispatcher.execute(set + "sponge 2147483647", source) == 1, "Maximum price accepted");
            long before = data.get(player.getUUID()).coins();
            player.getInventory().clearContent();
            test.assertTrue(dispatcher.execute("shop buy sponge", playerSource) == 0
                    && data.get(player.getUUID()).coins() == before, "Unaffordable changed price does not charge or grant item");
        } finally {
            var current = DodoConfig.getInstance();
            original.forEach((item, price) -> current.setNumericSetting(ShopFeature.priceKey(item), price));
            current.setEnabled(ShopFeature.ID, enabled);
            current.save();
        }
        test.succeed();
    }

    @GameTest
    public void rewardsAfkPaymentsAndPersistence(GameTestHelper test) {
        var data = new ShopData();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        for (int tick = 0; tick < ShopData.REWARD_TICKS - 1; tick++) data.activeTick(a);
        test.assertTrue(data.get(a).coins() == 0, "No reward before five minutes");
        var account = ShopData.Account.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE,
                ShopData.Account.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, data.get(a)).getOrThrow()).getOrThrow();
        test.assertTrue(account.ticks() == 5999 && account.player().equals(a), "Partial progress and UUID survive save codec");
        test.assertTrue(data.activeTick(a) && data.get(a).coins() == 1 && data.get(a).ticks() == 0, "Exactly one coin per interval");
        test.assertFalse(data.transfer(a, b, 2), "Overdraft rejected");
        test.assertFalse(data.transfer(a, a, 1), "Self payment rejected");
        test.assertFalse(data.transfer(a, b, -1), "Negative payment rejected");
        test.assertTrue(data.transfer(a, b, 1), "Payment succeeds");
        test.assertTrue(data.get(a).coins() == 0 && data.get(b).coins() == 1, "Transfer conserves coins");
        var saved = ShopData.TYPE.codec().encodeStart(com.mojang.serialization.JsonOps.INSTANCE, data).getOrThrow();
        var loaded = ShopData.TYPE.codec().parse(com.mojang.serialization.JsonOps.INSTANCE, saved).getOrThrow();
        test.assertTrue(loaded.get(a).equals(data.get(a)) && loaded.get(b).equals(data.get(b)), "All balances survive world save round trip");
        test.assertFalse(data.spend(a, 1), "Purchase cannot overdraw");
        var activity = new ShopFeature.Activity();
        test.assertFalse(activity.tick(Input.EMPTY, 20, 10), "Joining while idle does not start rewards");
        activity.action();
        for (int i = 0; i < ShopFeature.AFK_TICKS; i++) test.assertTrue(activity.tick(Input.EMPTY, 20, 10), "Active grace before AFK");
        test.assertFalse(activity.tick(Input.EMPTY, 20, 10), "AFK stops rewards");
        test.assertTrue(activity.tick(Input.EMPTY, 21, 10), "Looking resumes rewards");
        var held = new Input(true, false, false, false, false, false, false);
        for (int i = 0; i < ShopFeature.AFK_TICKS; i++) activity.tick(held, 21, 10);
        test.assertFalse(activity.tick(held, 21, 10), "Indefinitely held key does not bypass AFK");
        test.succeed();
    }

    @GameTest
    public void purchaseToggleAndExpiryAcrossCopies(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean before = config.isEnabled(ShopFeature.ID);
        var level = test.getLevel();
        var profile = new GameProfile(UUID.randomUUID(), "ShopTest");
        var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) { }
        };
        new ServerGamePacketListenerImpl(level.getServer(), connection, player, CommonListenerCookie.createInitial(profile, false));
        try {
            config.setEnabled(ShopFeature.ID, true);
            var data = ShopFeature.data(level.getServer());
            for (int i = 0; i < ShopFeature.ELYTRA_PRICE * ShopData.REWARD_TICKS; i++) data.activeTick(player.getUUID());
            test.assertTrue(ShopFeature.buy(player, "unknown") == 0, "Unknown products rejected");
            test.assertTrue(data.get(player.getUUID()).coins() == ShopFeature.ELYTRA_PRICE, "Rejected purchase costs nothing");
            config.setEnabled(ShopFeature.ID, false);
            test.assertTrue(ShopFeature.buy(player, "elytra") == 0, "Disabled shop rejects purchase");
            config.setEnabled(ShopFeature.ID, true);
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) player.getInventory().setItem(slot, new ItemStack(Items.STONE, 64));
            test.assertTrue(ShopFeature.buy(player, "elytra") == 0, "Full inventory rejects purchase without charging");
            test.assertTrue(data.get(player.getUUID()).coins() == ShopFeature.ELYTRA_PRICE, "Full inventory costs nothing");
            player.getInventory().clearContent();
            test.assertTrue(ShopFeature.buy(player, "elytra") == 1, "Elytra can be bought");
            test.assertTrue(data.get(player.getUUID()).coins() == 0, "Purchase charges exact price");
            ItemStack purchased = player.getInventory().getItem(0);
            test.assertTrue(purchased.is(Items.ELYTRA) && purchased.has(DataComponents.UNBREAKABLE), "Purchased elytra does not lose durability");
            long deadline = purchased.get(DataComponents.CUSTOM_DATA).copyTag().getLongOr(ShopFeature.EXPIRY, 0);
            test.assertTrue(deadline > System.currentTimeMillis() + ShopFeature.ELYTRA_LIFETIME - 10000, "Deadline is 24 real hours from purchase");
            purchased.hurtAndBreak(100, level, player, item -> { });
            test.assertTrue(purchased.getDamageValue() == 0, "Actual damage cannot wear purchased elytra");
            var ops = level.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
            var stored = ItemStack.CODEC.encodeStart(ops, purchased).getOrThrow();
            ItemStack restored = ItemStack.CODEC.parse(ops, stored).getOrThrow();
            test.assertTrue(restored.get(DataComponents.CUSTOM_DATA).copyTag().getLongOr(ShopFeature.EXPIRY, 0) == deadline,
                    "Item serialization preserves original expiry");
            ItemStack box = new ItemStack(Items.SHULKER_BOX);
            box.set(DataComponents.CONTAINER, net.minecraft.world.item.component.ItemContainerContents.fromItems(java.util.List.of(restored)));
            ItemStack nested = box.get(DataComponents.CONTAINER).copyOne();
            test.assertTrue(nested.get(DataComponents.CUSTOM_DATA).copyTag().getLongOr(ShopFeature.EXPIRY, 0) == deadline,
                    "Shulker storage and copying preserve expiry");
            ItemStack copy = nested.copy();
            var tag = copy.get(DataComponents.CUSTOM_DATA).copyTag();
            tag.putLong(ShopFeature.EXPIRY, System.currentTimeMillis() - 1);
            copy.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            config.setEnabled(ShopFeature.ID, false);
            test.assertTrue(copy.isEmpty() && copy.getCount() == 0, "Expired copy disappears even with shop disabled");
            test.assertFalse(purchased.isEmpty(), "Unexpired original remains");
            test.assertFalse(new ItemStack(Items.ELYTRA).isEmpty(), "Normal elytra is untouched");
            ItemStack old = ShopFeature.elytra(System.currentTimeMillis() - ShopFeature.ELYTRA_LIFETIME - 1);
            test.assertTrue(old.isEmpty(), "Expiry works without online timer state");
            var dispatcher = level.getServer().getCommands().getDispatcher();
            var source = player.createCommandSourceStack();
            config.setEnabled(ShopFeature.ID, true);
            test.assertTrue(dispatcher.execute("shop balance", source) == 1, "Registered balance command works");
            test.assertTrue(dispatcher.execute("shop", source) == 1, "Root shop lists products");
            test.assertTrue(dispatcher.execute("shop buy shulker_box", source) == 0, "Command rejects insufficient balance");
            for (int i = 0; i < ShopFeature.SHULKER_PRICE * ShopData.REWARD_TICKS; i++) data.activeTick(player.getUUID());
            test.assertTrue(dispatcher.execute("shop buy shulker_box", source) == 1, "Registered command buys shulker box");
            test.assertTrue(player.getInventory().getItem(1).is(Items.SHULKER_BOX), "Bought shulker reaches inventory");
            test.succeed();
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        } finally {
            config.setEnabled(ShopFeature.ID, before);
        }
    }
}
