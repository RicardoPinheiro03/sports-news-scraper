# Build from the root of the repo, because the build needs contracts/ too:
#   docker build -f normalizer/Dockerfile -t normalizer .

FROM eclipse-temurin:21-jdk AS build
# From the release page of sbt on GitHub. The checksum stops a changed download.
ARG SBT_VERSION=1.13.2
ARG SBT_SHA256=074d603e6ffded274e59d90e717de785c6912538b477e84f2443124eecb65025
RUN curl --fail --silent --show-error --location --output /tmp/sbt.tgz \
      "https://github.com/sbt/sbt/releases/download/v${SBT_VERSION}/sbt-${SBT_VERSION}.tgz" \
    && echo "${SBT_SHA256}  /tmp/sbt.tgz" | sha256sum --check \
    && tar --extract --gzip --file /tmp/sbt.tgz --directory /opt \
    && rm /tmp/sbt.tgz
WORKDIR /src/normalizer
# First only the build files: the libraries are downloaded again only when these change.
COPY normalizer/project project
COPY normalizer/build.sbt .
RUN /opt/sbt/bin/sbt update
COPY contracts /src/contracts
COPY normalizer/src src
RUN /opt/sbt/bin/sbt stage

FROM eclipse-temurin:21-jre
RUN useradd --no-create-home --shell /usr/sbin/nologin --uid 10001 normalizer
COPY --from=build /src/normalizer/target/universal/stage/lib /app/lib
USER 10001
EXPOSE 50051
# Many threads would otherwise each keep some unused memory.
ENV MALLOC_ARENA_MAX=2
HEALTHCHECK --interval=30s --timeout=10s --start-period=15s --retries=3 \
    CMD ["java", "-Xmx64m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp", "/app/lib/*", "sportsnews.normalizer.server.Main", "health"]
# No shell in between, so that Java itself gets SIGTERM and can finish its calls.
# The heap follows the memory limit of the container. The other half is for Java itself, the network
# and the health check. With 60, Linux ended the app under heavy load.
# Without memory, Java ends and Docker restarts it.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError", "-cp", "/app/lib/*", "sportsnews.normalizer.server.Main"]
