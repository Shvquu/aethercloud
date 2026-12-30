package cloud.aether.api.model;

/**
 * Settings of the whole network.
 *
 * @param eulaAccepted the operator accepts the Minecraft EULA (https://aka.ms/MinecraftEULA); servers cannot start without it
 */
public record NetworkSettings(String name, boolean eulaAccepted, int statsIntervalSeconds) {
    public NetworkSettings {
        name = name == null || name.isBlank() ? "AETHER" : name;
        statsIntervalSeconds = statsIntervalSeconds == 0 ? 5 : statsIntervalSeconds;
    }
}
