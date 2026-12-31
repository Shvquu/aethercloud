package cloud.aether.cloudflare;

/** A domain at Cloudflare. {@code account} is the {@link Account} whose token can reach it. */
record Zone(String account, String id, String name, String status, String plan) {
}
