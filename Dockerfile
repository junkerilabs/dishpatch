# syntax=docker/dockerfile:1
#
# Production image for the API and worker roles. Base images are pinned by digest so a rebuild
# from the same commit produces the same image; Dependabot proposes digest updates.

# Maven's home directory to start the build from. Empty by default; CI passes the runner's Maven
# cache with --build-context maven-home=$HOME/.m2 so dependencies aren't downloaded again.
FROM scratch AS maven-home

FROM eclipse-temurin:21.0.13.1_2-jdk-noble@sha256:a14f6874e06bff96fbb3eba067a30fdb3581cf6ec59e1666b0e32b8635242138 AS build
WORKDIR /workspace
# The Maven wrapper checks the SHA-256 of the .zip it downloads, but fetches the .tar.gz instead,
# which has another checksum, when unzip is missing, as it is from this base image (KAN-289).
# Only the build stage has it; nothing from it reaches the final image.
RUN apt-get update \
    && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY config/ config/
COPY src/main/ src/main/
# Tests and coverage run in the CI build job; this stage only packages the application.
# -Dproduction leaves out the Swagger UI (pom.xml, api-docs-ui profile), and the build stops if
# any of it is still in the extracted layers.
RUN --mount=type=cache,target=/root/.m2 \
    --mount=type=bind,from=maven-home,target=/maven-home \
    cp -a /maven-home/. /root/.m2/ \
    && sh ./mvnw -B -ntp -DskipTests -Dproduction package \
    && java -Djarmode=tools -jar target/dishpatch-*.jar extract --layers --launcher --destination /extracted \
    && if find /extracted -name '*swagger-ui*' -o -name 'springdoc-openapi-starter-webmvc-ui*' | grep -q .; then \
         echo "The production image must not carry the Swagger UI (KAN-289)" >&2; exit 1; \
       fi

FROM gcr.io/distroless/java21-debian13:nonroot@sha256:249e69f52732caa6fe4d316fbad209a624ca9652f9c3f61a0dfc91105bdee0e3
WORKDIR /app
# Layers ordered from least to most frequently changed, so a code change rebuilds only the last.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
# The distroless "nonroot" user (65532). The image writes only to /tmp, so the root filesystem
# can be mounted read-only with a tmpfs on /tmp.
USER 65532:65532
EXPOSE 8080
# Heap is a share of the container memory limit. The rest holds about 230 MB of class metadata,
# compiled code and symbols, plus the health check's own small JVM, on a 512 MB instance
# (docs/operations/container-image.md). Metaspace and the code cache are capped so the process
# stops with an OutOfMemoryError, and restarts, before the kernel kills it. Override with
# JAVA_TOOL_OPTIONS if a host needs otherwise.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=35 -XX:MaxMetaspaceSize=192m -XX:ReservedCodeCacheSize=64m -XX:+ExitOnOutOfMemoryError"
# Deployments run the prod profile: the application refuses to start without its database
# settings or with a weak password (docs/operations/environments.md).
ENV SPRING_PROFILES_ACTIVE=prod
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
