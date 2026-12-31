package cloud.aether.e2e.permissions;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.proxy.Player;

/** Stands in for a permissions plugin such as LuckPerms: the player Bea may see notifications. */
public final class PermissionsPlugin {
    @Subscribe
    public void onSetup(PermissionsSetupEvent event) {
        if (event.getSubject() instanceof Player player && player.getUsername().equals("Bea")) {
            event.setProvider(subject -> permission -> permission.equals("aether.notify") ? Tristate.TRUE : Tristate.UNDEFINED);
        }
    }
}
