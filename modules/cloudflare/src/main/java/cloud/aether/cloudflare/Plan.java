package cloud.aether.cloudflare;

import java.util.List;

/**
 * What has to happen so that DNS matches a policy.
 *
 * @param conflicts records of somebody else that are in the way; nothing is created next to them
 * @param notes     things an administrator should know, such as proxies that can't be published
 */
record Plan(List<Change> changes, List<String> conflicts, List<String> notes) {
}
