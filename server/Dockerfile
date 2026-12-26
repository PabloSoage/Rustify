# server/Dockerfile: Rustify in a browser, from a container (docs serie-4.x/28 §6).
#
#   docker build -t rustify https://github.com/PabloSoage/Rustify.git#main:server
#   docker run -d --name rustify -p 8484:8484 -v rustify:/data rustify
#   then open http://localhost:8484: the first visit creates the account (name and password)
#
# It takes the latest release's program, or the one in VERSION (5.10.0b); nothing is compiled. The
# release workflow builds the same image from its own files, with SOURCE=dist. amd64 and arm64.
ARG SOURCE=release

FROM alpine:3.23 AS release
ARG TARGETARCH
ARG VERSION=
RUN set -eu; \
    case "${TARGETARCH:-$(uname -m)}" in \
      amd64|x86_64) arch=x86_64 ;; \
      arm64|aarch64) arch=aarch64 ;; \
      *) echo "No build for ${TARGETARCH:-$(uname -m)}" >&2; exit 1 ;; \
    esac; \
    api=https://api.github.com/repos/PabloSoage/Rustify/releases; \
    if [ -n "$VERSION" ]; then api="$api/tags/v${VERSION%b}-beta"; else api="$api/latest"; fi; \
    wget -qO /release.json "$api"; \
    url="$(grep -o "https://[^\"]*rustify-server-[^\"]*-linux-$arch\.tar\.gz" /release.json | head -n 1)"; \
    [ -n "$url" ] || { echo "That release has no server for $arch" >&2; exit 1; }; \
    mkdir -p /files; wget -qO- "$url" | tar -xz -C /files --strip-components=1

FROM alpine:3.23 AS dist
ARG TARGETARCH
COPY dist/${TARGETARCH}/rustify-server /files/rustify-server
COPY dist/web/ /files/web/

FROM ${SOURCE} AS files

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
