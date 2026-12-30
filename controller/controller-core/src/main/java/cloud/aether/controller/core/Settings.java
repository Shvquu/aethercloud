package cloud.aether.controller.core;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.Permissions;
import cloud.aether.common.AetherException;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.SettingsRepository;
import cloud.aether.controller.database.SettingsRepository.Setting;

import java.util.Map;

/** Network-wide settings, stored in the database. Secrets are encrypted with the controller's master key. */
public final class Settings {
    /**
     * @param eulaAccepted the operator accepts the Minecraft EULA (https://aka.ms/MinecraftEULA); servers cannot start without it
     */
    public record Network(String name, boolean eulaAccepted, int statsIntervalSeconds) {
        public Network {
            name = name == null || name.isBlank() ? "AETHER" : name;
            statsIntervalSeconds = statsIntervalSeconds == 0 ? 5 : statsIntervalSeconds;
        }
    }

    private static final String NETWORK = "network";
    private static final String FORWARDING_SECRET = "velocity.forwarding-secret";

    private final SettingsRepository repository;
    private final SecretBox secrets;
    private final EventBus events;

    public Settings(SettingsRepository repository, SecretBox secrets, EventBus events) {
        this.repository = repository;
        this.secrets = secrets;
        this.events = events;
    }

    public Network network() {
        return repository.find(NETWORK).map(s -> Json.read(s.value(), Network.class)).orElseGet(() -> new Network(null, false, 0));
    }

    public Network updateNetwork(Network network) {
        if (network.name().length() > 64) {
            throw AetherException.invalid("name must not be longer than 64 characters");
        }
        if (network.statsIntervalSeconds() < 2 || network.statsIntervalSeconds() > 10) {
            throw AetherException.invalid("statsIntervalSeconds must be between 2 and 10");
        }
        repository.save(NETWORK, new Setting(Json.write(network), false));
        events.publish(EventTypes.CONFIGURATION_CHANGED, Permissions.SYSTEM_READ, Map.of("kind", "settings", "name", NETWORK));
        return network;
    }

    /** Shared secret of Velocity's modern forwarding; backend servers reject players who bypass the proxies. */
    public String forwardingSecret() {
        var stored = repository.find(FORWARDING_SECRET).orElseGet(() ->
            repository.saveIfAbsent(FORWARDING_SECRET, new Setting(secrets.encrypt(FORWARDING_SECRET, Hashing.randomSecret(32)), true)));
        return secrets.decrypt(FORWARDING_SECRET, stored.value());
    }
}
