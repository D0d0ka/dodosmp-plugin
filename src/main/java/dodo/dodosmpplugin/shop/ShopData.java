package dodo.dodosmpplugin.shop;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Balances and unfinished reward intervals belong to this world, indexed by player UUID. */
public final class ShopData extends SavedData {
    public static final int REWARD_TICKS = 5 * 60 * 20;
    public record Account(UUID player, long coins, int ticks) {
        public static final Codec<Account> CODEC = RecordCodecBuilder.create(i -> i.group(
                UUIDUtil.CODEC.fieldOf("player").forGetter(Account::player),
                Codec.LONG.validate(value -> value >= 0 ? com.mojang.serialization.DataResult.success(value)
                        : com.mojang.serialization.DataResult.error(() -> "Negative shop balance")).fieldOf("coins").forGetter(Account::coins),
                Codec.intRange(0, REWARD_TICKS - 1).fieldOf("ticks").forGetter(Account::ticks)
        ).apply(i, Account::new));
    }
    public static final SavedDataType<ShopData> TYPE = new SavedDataType<>("dodosmp_shop", ShopData::new,
            Account.CODEC.listOf().xmap(saved -> {
                var data = new ShopData();
                saved.forEach(a -> data.accounts.put(a.player(), a));
                return data;
            }, data -> new ArrayList<>(data.accounts.values())), null);
    private final Map<UUID, Account> accounts = new LinkedHashMap<>();

    public Account get(UUID player) { return accounts.getOrDefault(player, new Account(player, 0, 0)); }
    private void put(Account account) { accounts.put(account.player(), account); setDirty(); }
    public boolean activeTick(UUID player) {
        Account a = get(player);
        boolean reward = a.ticks() + 1 == REWARD_TICKS;
        put(new Account(player, reward && a.coins() < Long.MAX_VALUE ? a.coins() + 1 : a.coins(),
                reward ? 0 : a.ticks() + 1));
        return reward;
    }
    public boolean spend(UUID player, long price) {
        Account a = get(player);
        if (price <= 0 || a.coins() < price) return false;
        put(new Account(player, a.coins() - price, a.ticks()));
        return true;
    }
    public boolean credit(UUID player, long amount) {
        Account a = get(player);
        if (amount <= 0 || a.coins() > Long.MAX_VALUE - amount) return false;
        put(new Account(player, a.coins() + amount, a.ticks()));
        return true;
    }
    public boolean transfer(UUID from, UUID to, long amount) {
        if (from.equals(to) || amount <= 0) return false;
        Account a = get(from), b = get(to);
        if (a.coins() < amount || b.coins() > Long.MAX_VALUE - amount) return false;
        put(new Account(from, a.coins() - amount, a.ticks()));
        put(new Account(to, b.coins() + amount, b.ticks()));
        return true;
    }
}
