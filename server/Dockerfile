# server/Dockerfile: Rustify in a browser, from a container (docs serie-4.x/28 §6).
#
#   docker run -d --name rustify -p 8484:8484 -v rustify:/data ghcr.io/pablosoage/rustify-server
#   then open http://localhost:8484: the first visit creates the account (name and password)
#
# To build it: docker build -t rustify https://github.com/PabloSoage/Rustify.git#main:server
# It takes the latest release's program, or the one in VERSION (5.10.0); nothing is compiled. amd64 and arm64.
FROM alpine:3.23 AS files
ARG TARGETARCH
ARG VERSION=
RUN set -eu; \
    case "${TARGETARCH:-$(uname -m)}" in \
      amd64|x86_64) arch=x86_64 ;; \
      arm64|aarch64) arch=aarch64 ;; \
      *) echo "No build for ${TARGETARCH:-$(uname -m)}" >&2; exit 1 ;; \
    esac; \
    repo=PabloSoage/Rustify; \
    if [ -n "$VERSION" ]; then \
      tag="${VERSION%b}-beta"; \
      url="https://github.com/$repo/releases/download/v$tag/rustify-server-$tag-linux-$arch.tar.gz"; \
    else \
      wget -qO /release.json "https://api.github.com/repos/$repo/releases/latest"; \
      url="$(grep -o "https://[^\"]*rustify-server-[^\"]*-linux-$arch\.tar\.gz" /release.json | head -n 1)"; \
    fi; \
    [ -n "$url" ] || { echo "That release has no server for $arch" >&2; exit 1; }; \
    mkdir -p /files; wget -qO- "$url" | tar -xz -C /files --strip-components=1

FROM alpine:3.23
RUN adduser -S -D -H -u 10001 -h /data rustify && mkdir /data && chown rustify /data
COPY --from=files /files/rustify-server /usr/local/bin/rustify-server
COPY --from=files /files/web/ /web/
# 0.0.0.0 inside the container: what reaches it is decided by the port mapping (docs 28 §5).
ENV RUSTIFY_BIND=0.0.0.0:8484 \
    RUSTIFY_DATA_DIR=/data \
    RUSTIFY_WEB_ROOT=/web
VOLUME ["/data"]
EXPOSE 8484
USER rustify
ENTRYPOINT ["/usr/local/bin/rustify-server"]
