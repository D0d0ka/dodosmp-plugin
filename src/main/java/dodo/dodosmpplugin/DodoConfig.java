package dodo.dodosmpplugin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Config laaditakse serveri käivitumisel failist config/dodosmp.json.
 * Failita loob vaikimisi config kõigi feature'itega lubatuna.
 */
public class DodoConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH =
            FabricLoader.getInstance().getConfigDir().resolve("dodosmp.json");

    private static DodoConfig instance;

    private Map<String, Boolean> features = new LinkedHashMap<>();
    private Map<String, Boolean> settings = new LinkedHashMap<>();
    @SerializedName("numeric_settings")
    private Map<String, Integer> numericSettings = new LinkedHashMap<>();
    @SerializedName("anticheat_alert_receivers")
    private Map<String, String> antiCheatAlertReceivers = new LinkedHashMap<>();
    @SerializedName("anticheat_ignored_players")
    private Map<String, String> antiCheatIgnoredPlayers = new LinkedHashMap<>();
    @SerializedName("anti_xray_blocks")
    private Map<String, String> antiXrayBlocks = defaultAntiXrayBlocks();
    private List<String> rules = new ArrayList<>();
    @SerializedName("join_message")
    private String joinMessage = "";

    /** Tagastab singleton-instants, laadib vajadusel failist. */
    public static DodoConfig getInstance() {
        if (instance == null) {
            instance = load();
        }
        return instance;
    }

    /** Kas feature on lubatud. Kui config'is kirjet pole, on vaikimisi true. */
    public boolean isEnabled(String featureId) {
        return features.getOrDefault(featureId, true);
    }

    /** Seab feature'i lubatuse ja salvestab koheselt faili. */
    public void setEnabled(String featureId, boolean enabled) {
        features.put(featureId, enabled);
    }

    /** Loeb kõik feature id-d ja nende olekud. */
    public Map<String, Boolean> getFeatures() {
        return Collections.unmodifiableMap(features);
    }

    public boolean getSetting(String key, boolean defaultValue) {
        return settings.getOrDefault(key, defaultValue);
    }

    public void setSetting(String key, boolean value) {
        settings.put(key, value);
    }

    public Map<String, Boolean> getSettings() {
        return Collections.unmodifiableMap(settings);
    }

    public int getNumericSetting(String key, int defaultValue) {
        Integer value = numericSettings.get(key);
        return value == null ? defaultValue : value;
    }

    public void setNumericSetting(String key, int value) { numericSettings.put(key, value); }

    public Map<String, String> getAntiCheatAlertReceivers() {
        return Collections.unmodifiableMap(antiCheatAlertReceivers);
    }

    public void addAntiCheatAlertReceiver(String identity, String name) { antiCheatAlertReceivers.put(identity, name); }

    public boolean removeAntiCheatAlertReceiver(String identityOrName) {
        return antiCheatAlertReceivers.entrySet().removeIf(entry -> entry.getKey().equalsIgnoreCase(identityOrName)
                || entry.getValue() != null && entry.getValue().equalsIgnoreCase(identityOrName));
    }

    public boolean receivesAntiCheatAlerts(UUID uuid, String name) {
        return antiCheatAlertReceivers.containsKey(uuid.toString())
                || antiCheatAlertReceivers.containsKey("name:" + name.toLowerCase(java.util.Locale.ROOT));
    }

    public boolean resolveAntiCheatAlertReceiver(UUID uuid, String name) {
        boolean pending = antiCheatAlertReceivers.remove("name:" + name.toLowerCase(java.util.Locale.ROOT)) != null;
        if (!pending && (!antiCheatAlertReceivers.containsKey(uuid.toString())
                || name.equals(antiCheatAlertReceivers.get(uuid.toString())))) return false;
        antiCheatAlertReceivers.put(uuid.toString(), name);
        return true;
    }

    public Map<String, String> getAntiCheatIgnoredPlayers() {
        return Collections.unmodifiableMap(antiCheatIgnoredPlayers);
    }

    public void addAntiCheatIgnoredPlayer(String identity, String name) { antiCheatIgnoredPlayers.put(identity, name); }

    public boolean removeAntiCheatIgnoredPlayer(String identityOrName) {
        return antiCheatIgnoredPlayers.entrySet().removeIf(entry -> entry.getKey().equalsIgnoreCase(identityOrName)
                || entry.getValue() != null && entry.getValue().equalsIgnoreCase(identityOrName));
    }

    public boolean isAntiCheatIgnored(UUID uuid, String name) {
        return antiCheatIgnoredPlayers.containsKey(uuid.toString())
                || antiCheatIgnoredPlayers.containsKey("name:" + name.toLowerCase(java.util.Locale.ROOT));
    }

    public boolean resolveAntiCheatIgnoredPlayer(UUID uuid, String name) {
        boolean pending = antiCheatIgnoredPlayers.remove("name:" + name.toLowerCase(java.util.Locale.ROOT)) != null;
        if (!pending && (!antiCheatIgnoredPlayers.containsKey(uuid.toString())
                || name.equals(antiCheatIgnoredPlayers.get(uuid.toString())))) return false;
        antiCheatIgnoredPlayers.put(uuid.toString(), name);
        return true;
    }

    public static Map<String, String> defaultAntiXrayBlocks() {
        Map<String, String> blocks = new LinkedHashMap<>();
        blocks.put("minecraft:overworld", "minecraft:stone");
        blocks.put("minecraft:the_nether", "minecraft:netherrack");
        blocks.put("minecraft:the_end", "minecraft:end_stone");
        return blocks;
    }

    public String getAntiXrayBlock(String dimension) {
        String configured = antiXrayBlocks.get(dimension);
        return configured != null ? configured : defaultAntiXrayBlocks().getOrDefault(dimension, "minecraft:stone");
    }

    public void setAntiXrayBlock(String dimension, String block) { antiXrayBlocks.put(dimension, block); }

    public Map<String, String> getAntiXrayBlocks() {
        Map<String, String> blocks = defaultAntiXrayBlocks();
        blocks.putAll(antiXrayBlocks);
        return Collections.unmodifiableMap(blocks);
    }

    public List<String> getRules() {
        return Collections.unmodifiableList(rules);
    }

    /** Lisab reegli ja tagastab selle 1-põhise numbri. */
    public int addRule(String rule) {
        rules.add(rule);
        return rules.size();
    }

    public boolean removeRule(int number) {
        if (number < 1 || number > rules.size()) return false;
        rules.remove(number - 1);
        return true;
    }

    public String getJoinMessage() {
        return joinMessage;
    }

    public void setJoinMessage(String message) {
        joinMessage = message;
    }

    /** Loab või loob config faili. */
    public static DodoConfig load() {
        if (Files.exists(CONFIG_PATH)) {
            try (Reader reader = Files.newBufferedReader(CONFIG_PATH)) {
                DodoConfig loaded = GSON.fromJson(reader, DodoConfig.class);
                if (loaded != null) {
                    if (loaded.features == null) loaded.features = new LinkedHashMap<>();
                    if (loaded.settings == null) loaded.settings = new LinkedHashMap<>();
                    if (loaded.numericSettings == null) loaded.numericSettings = new LinkedHashMap<>();
                    if (loaded.antiCheatAlertReceivers == null) loaded.antiCheatAlertReceivers = new LinkedHashMap<>();
                    if (loaded.antiCheatIgnoredPlayers == null) loaded.antiCheatIgnoredPlayers = new LinkedHashMap<>();
                    if (loaded.antiXrayBlocks == null) loaded.antiXrayBlocks = defaultAntiXrayBlocks();
                    if (loaded.rules == null) loaded.rules = new ArrayList<>();
                    if (loaded.joinMessage == null) loaded.joinMessage = "";
                    instance = loaded;
                    return loaded;
                }
            } catch (IOException e) {
                DodosmpPlugin.LOGGER.error("[DodoSMP] Config'i laadimine ebaõnnestus: {}", e.getMessage());
            }
        }
        // Loo vaikimisi config (kõik feature'id on lubatud, kirjeid pole veel)
        instance = new DodoConfig();
        instance.save();
        return instance;
    }

    /** Salvestab config faili. */
    public void save() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            try (Writer writer = Files.newBufferedWriter(CONFIG_PATH)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException e) {
            DodosmpPlugin.LOGGER.error("[DodoSMP] Config'i salvestamine ebaõnnestus: {}", e.getMessage());
        }
    }
}
