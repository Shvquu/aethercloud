# AETHER node agent with Java 21 and 25. Build after ./gradlew dist: docker build -f deployment/docker/node.Dockerfile -t aether-node build/dist
FROM eclipse-temurin:21-jre-noble AS java21

FROM eclipse-temurin:25-jre-noble AS unpack
COPY aether-node-*.tar.gz /tmp/
RUN mkdir -p /opt/aether/node && tar -xzf /tmp/aether-node-*.tar.gz -C /opt/aether/node --strip-components=1 --no-same-owner \
    && cd /opt/aether/node && rm -rf ./*.sh systemd config

FROM eclipse-temurin:25-jre-noble
COPY --from=java21 /opt/java/openjdk /opt/java/21
COPY --from=unpack /opt/aether /opt/aether
COPY node-entrypoint.sh /usr/local/bin/aether-node-entrypoint
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends screen > /dev/null && rm -rf /var/lib/apt/lists/*
RUN ln -s node/plugins /opt/aether/plugins && chmod 0755 /usr/local/bin/aether-node-entrypoint \
    && groupadd --gid 10001 aether && useradd --uid 10001 --gid aether --home-dir /var/lib/aether-node --no-create-home --shell /usr/sbin/nologin aether \
    && install -d -m 0700 -o aether -g aether /var/lib/aether-node
# The servers run inside of this container and end with it, so the agent stops them properly first.
ENV AETHER_NODE_STOP_SERVERS_ON_SHUTDOWN=true
USER aether
VOLUME /var/lib/aether-node
ENTRYPOINT ["/usr/local/bin/aether-node-entrypoint"]
