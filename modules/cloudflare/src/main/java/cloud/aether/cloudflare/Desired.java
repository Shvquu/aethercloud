package cloud.aether.cloudflare;

import java.util.List;

/**
 * Records a policy wants right now.
 *
 * @param hold true if there is nothing healthy and the existing records stay as they are
 */
record Desired(List<DnsRecord> records, boolean hold, List<String> notes) {
}
