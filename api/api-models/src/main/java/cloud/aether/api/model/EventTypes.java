package cloud.aether.api.model;

/** Names of the events on the WebSocket API. Payloads are described in API.md. */
public final class EventTypes {
    public static final String NODE_CONNECTED = "NodeConnected";
    public static final String NODE_DISCONNECTED = "NodeDisconnected";
    public static final String ROOT_CHANGED = "RootChanged";
    public static final String SERVER_CREATED = "ServerCreated";
    public static final String SERVER_STARTED = "ServerStarted";
    public static final String SERVER_STOPPED = "ServerStopped";
    public static final String SERVER_CRASHED = "ServerCrashed";
    public static final String SERVER_DELETED = "ServerDeleted";
    public static final String INSTANCE_STATE_CHANGED = "InstanceStateChanged";
    public static final String PLAYER_CONNECTED = "PlayerConnected";
    public static final String PLAYER_DISCONNECTED = "PlayerDisconnected";
    public static final String PLAYER_SWITCHED = "PlayerSwitchedServer";
    public static final String PROXY_STATUS_CHANGED = "ProxyStatusChanged";
    public static final String RESOURCE_USAGE_CHANGED = "ResourceUsageChanged";
    public static final String CONFIGURATION_CHANGED = "CloudConfigurationChanged";
    public static final String ALERT_OPENED = "AlertOpened";
    public static final String ALERT_RESOLVED = "AlertResolved";
    public static final String BACKUP_CHANGED = "BackupChanged";
    public static final String BACKUP_DELETED = "BackupDeleted";
    public static final String CONSOLE_LINES = "ConsoleLines";

    private EventTypes() {
    }
}
