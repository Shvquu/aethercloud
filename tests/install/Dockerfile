# A machine with systemd for run.sh.
ARG BASE=ubuntu:24.04
FROM ${BASE}
# Certificates of a proxy between this machine and the internet, if there are any.
COPY certificates/ /usr/local/share/ca-certificates/
RUN apt-get update -qq \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq systemd systemd-sysv ca-certificates procps curl jq sudo unzip > /dev/null \
    && update-ca-certificates > /dev/null
CMD ["/sbin/init"]
