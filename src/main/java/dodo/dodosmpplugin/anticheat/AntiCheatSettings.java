package dodo.dodosmpplugin.anticheat;

import dodo.dodosmpplugin.DodoConfig;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class AntiCheatSettings {
    public record NumberSetting(int defaultValue, int min, int max, String description) {
        public int value(DodoConfig config, String key) {
            return Math.clamp(config.getNumericSetting(key, defaultValue), min, max);
        }
    }
    public static final String PLACE_INTERVAL = "anticheat_place_interval_ms";
    public static final String PLACE_BURST = "anticheat_place_burst";
    public static final String WINDOW = "anticheat_warning_window_seconds";
    public static final String THRESHOLD = "anticheat_kick_threshold";
    public static final String WARNING_INTERVAL = "anticheat_warning_interval_ms";
    public static final Map<String, NumberSetting> NUMBERS;
    static {
        Map<String, NumberSetting> settings = new LinkedHashMap<>();
        settings.put(PLACE_INTERVAL, new NumberSetting(200, 50, 2000, "Paigutuseelarve ühe ploki taastumise aeg millisekundites"));
        settings.put(PLACE_BURST, new NumberSetting(PlacementCadence.DEFAULT_BURST, 1, 20, "Lubatud lühikese paigutuspuhangu suurus"));
        settings.put(WINDOW, new NumberSetting(30, 1, 300, "Hoiatuspunktide libisev ajavahemik sekundites"));
        settings.put(THRESHOLD, new NumberSetting(30, 1, 10000, "Kicki lävend: kaalutud hoiatuspunktid ajavahemikus"));
        settings.put(WARNING_INTERVAL, new NumberSetting(1000, 250, 10000, "Sama kontrolli kordushoiatuste minimaalne vahe millisekundites"));
        for (ViolationType type : ViolationType.values()) {
            settings.put(type.settingKey(), new NumberSetting(type.defaultWeight(), 0, 100, "Hoiatuse kaal: " + type.id() + " (0 = ei lisa punkte)"));
        }
        NUMBERS = Collections.unmodifiableMap(settings);
    }
    private AntiCheatSettings() {}
    public static int number(String key) { return NUMBERS.get(key).value(DodoConfig.getInstance(), key); }
    public static int weight(ViolationType type) { return number(type.settingKey()); }
}
