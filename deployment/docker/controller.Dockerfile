# AETHER controller. Build after ./gradlew dist: docker build -f deployment/docker/controller.Dockerfile -t aether-controller build/dist
FROM eclipse-temurin:25-jre-noble AS unpack
COPY aether-controller-*.tar.gz /tmp/
RUN mkdir -p /opt/aether/controller && tar -xzf /tmp/aether-controller-*.tar.gz -C /opt/aether/controller --strip-components=1 --no-same-owner \
    && cd /opt/aether/controller && rm -rf ./*.sh systemd config

FROM eclipse-temurin:25-jre-noble
COPY --from=unpack /opt/aether /opt/aether
RUN ln -s controller/dashboard /opt/aether/dashboard && ln -s controller/modules /opt/aether/modules \
    && ln -s /opt/aether/controller/cli/bin/aether /usr/local/bin/aether \
    && groupadd --gid 10001 aether && useradd --uid 10001 --gid aether --home-dir /var/lib/aether-controller --no-create-home --shell /usr/sbin/nologin aether \
    && install -d -m 0700 -o aether -g aether /var/lib/aether-controller
ENV AETHER_CONTROLLER_HTTP__BIND=0.0.0.0
USER aether
VOLUME /var/lib/aether-controller
EXPOSE 7400 7420
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s CMD ["/opt/aether/controller/bin/aether-controller", "--health"]
ENTRYPOINT ["/opt/aether/controller/bin/aether-controller"]
