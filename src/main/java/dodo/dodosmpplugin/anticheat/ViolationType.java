package dodo.dodosmpplugin.anticheat;

/** Stable setting IDs; weights are policy, not proof of which client is installed. */
public enum ViolationType {
    FASTPLACE("fastplace", 2), FASTBREAK("fastbreak", 3), REACH("reach", 5), WALL("wall", 5),
    COMBAT("combat", 2), SPEED("speed", 4), FLY("fly", 4), GROUND("ground", 2),
    ROTATION("rotation", 2), ABILITIES("abilities", 4), INVENTORY("inventory", 3),
    VEHICLE("vehicle", 3), PACKETS("packets", 2), INVALID_PACKET("invalid_packet", 4);

    private final String id;
    private final int defaultWeight;
    ViolationType(String id, int defaultWeight) { this.id = id; this.defaultWeight = defaultWeight; }
    public String id() { return id; }
    public int defaultWeight() { return defaultWeight; }
    public String settingKey() { return "anticheat_weight_" + id; }
}
