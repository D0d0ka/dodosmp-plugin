package dodo.dodosmpplugin.stasis;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** World-owned index locates unloaded hooks; the entities themselves use normal chunk NBT. */
public final class StasisData extends SavedData {
    public static final int KEEP = 0, REJOIN = 1, REEL = 2;

    public record Entry(UUID hook, UUID owner, ResourceKey<Level> dimension, Vec3 position, int release) {
        public static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.CODEC.fieldOf("hook").forGetter(Entry::hook),
                UUIDUtil.CODEC.fieldOf("owner").forGetter(Entry::owner),
                ResourceKey.codec(Registries.DIMENSION).fieldOf("dimension").forGetter(Entry::dimension),
                Vec3.CODEC.fieldOf("position").forGetter(Entry::position),
                Codec.intRange(0, 2).optionalFieldOf("release", KEEP).forGetter(Entry::release)
        ).apply(instance, Entry::new));

        public Entry releasing(int reason) { return new Entry(hook, owner, dimension, position, reason); }
    }

    public static final SavedDataType<StasisData> TYPE = new SavedDataType<>(
            "dodosmp_fishing_stasis", StasisData::new,
            Entry.CODEC.listOf().xmap(StasisData::new, data -> new ArrayList<>(data.entries.values())), null);
    private final Map<UUID, Entry> entries = new LinkedHashMap<>();

    public StasisData() { }
    private StasisData(List<Entry> saved) { saved.forEach(entry -> entries.put(entry.hook(), entry)); }
    public Entry get(UUID hook) { return entries.get(hook); }
    public List<Entry> entries() { return List.copyOf(entries.values()); }
    public void put(Entry entry) {
        if (!entry.equals(entries.put(entry.hook(), entry))) setDirty();
    }
    public void remove(UUID hook) { if (entries.remove(hook) != null) setDirty(); }
}
