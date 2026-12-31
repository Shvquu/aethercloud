/**
 * Players, servers and groups of the network for code that runs inside of it: plugins on servers and proxies, and modules of the controller.
 *
 * <p>Every call goes to the controller and returns at once with a future. It fails with a {@link cloud.aether.common.AetherException}, whose
 * {@link cloud.aether.common.AetherException#code() code} tells why:
 *
 * <ul>
 * <li>{@code FORBIDDEN}: the group of the plugin's server lacks the permission, see {@link cloud.aether.api.model.GroupSpec#pluginPermissions()}
 * <li>{@code NOT_FOUND}: there is no such player, server or group
 * <li>{@code INVALID_REQUEST}, {@code CONFLICT}: the change is not possible; the message says why
 * <li>{@code NODE_UNAVAILABLE}, {@code TIMEOUT}: the controller cannot be reached at the moment
 * <li>{@code UNSUPPORTED}: the node agent, the controller or the plugin of the player's proxy is older than this version
 * </ul>
 *
 * <p>Futures complete on a thread that may block, never on the main thread of a server. Do not wait for one with {@code join()} on the main
 * thread: the server stands still until the answer is there.
 *
 * <p>A player is named by UUID or name, a server by id or name.
 */
package cloud.aether.api;
