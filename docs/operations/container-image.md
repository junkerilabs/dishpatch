# Container image

One image serves every deployment. It is built from the [`Dockerfile`](../../Dockerfile) at the
repository root and checked in CI on every pull request by the "Build and scan container image"
job.

## What the image is

| Property | Choice |
|---|---|
| Build | Multi-stage: the Maven wrapper packages the jar on Eclipse Temurin 21 (JDK), then Spring Boot's layer tools split it into dependency, loader and application layers |
| Runtime base | `gcr.io/distroless/java21-debian13:nonroot`: a Java 21 runtime with no shell or package manager |
| User | `65532` (distroless `nonroot`); the image needs no root privileges or Linux capabilities |
| Filesystem | Only `/tmp` is written to, so the root filesystem can be read-only |
| Port | `8080` (`SERVER_PORT` overrides it) |
| JVM memory | `-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError`, set through `JAVA_TOOL_OPTIONS` so a host can override it |

Base images are pinned by digest. Dependabot proposes digest updates, and each one goes through
the same build and scan as any other pull request.

## Configuration

The image holds no configuration of its own beyond safe defaults. Everything environment-specific
comes from environment variables, for example `DATABASE_URL`, `DATABASE_USERNAME` and
`DATABASE_PASSWORD` for the application's login, and `DATABASE_MIGRATION_USERNAME` and
`DATABASE_MIGRATION_PASSWORD` for the schema owner that runs the migrations. The setting that chooses the API role, the worker role or both in one process
comes with the runtime role split (KAN-174); the image does not change for it.

## Stopping

The entrypoint runs Java directly, so the JVM receives the container's stop signal. It stops
accepting connections and gives in-flight requests up to `SHUTDOWN_TIMEOUT` (30s by default) to
finish, then gives running background tasks up to `SHUTDOWN_TIMEOUT` again. Give the container a
stop timeout above twice that (`docker stop -t 75`, or `stop_grace_period` in Compose), because
Docker kills the process after 10 seconds by default.

## Running it like production

```sh
docker run --rm -p 8080:8080 \
  --read-only --tmpfs /tmp:rw,noexec,nosuid,size=64m \
  --memory 512m --memory-swap 512m --cpus 0.5 \
  --cap-drop ALL --security-opt no-new-privileges \
  -e DATABASE_URL -e DATABASE_USERNAME -e DATABASE_PASSWORD \
  -e DATABASE_MIGRATION_USERNAME -e DATABASE_MIGRATION_PASSWORD \
  dishpatch:local
```

Checked on a 512 MB, half-CPU container: the JVM picks the serial collector and a heap of about
310 MB, starts in under 20 seconds and stays around 240 MB of memory after 3,000 requests.

## Maven cache in CI

The build stage starts from an empty Maven home unless a `maven-home` build context is passed. CI
passes the runner's restored Maven cache (`--build-context maven-home=$HOME/.m2`), so the image
job reads dependencies and the Maven distribution from the same cache as the build job instead of
downloading them from Maven Central on every run. A build without the context, such as a local
`docker build .`, downloads as before. The image is the same either way.

## Reproducible builds

The jar's entry timestamps come from `project.build.outputTimestamp` in `pom.xml`, the base images
are pinned by digest, and the build sets `SOURCE_DATE_EPOCH` to the commit time with
`rewrite-timestamp=true`. Two builds of the same commit with no cache give the same image digest:

```sh
SOURCE_DATE_EPOCH="$(git log -1 --format=%ct)" \
  docker buildx build --output type=docker,name=dishpatch:local,rewrite-timestamp=true .
```

## Vulnerability scanning

CI builds the image as an OCI layout in the workspace and scans it with Trivy, run from its own
image pinned by digest. A high or critical vulnerability that has a fixed version available fails
the build. Every finding, whatever its severity, is kept in the `trivy-image-report` artifact of the
run (see `security-scanning.md`). Vulnerabilities with no fix yet
do not block a pull request, because nothing in the pull request can address them; base image
updates pick up fixes as they are released.

The Debian 13 distroless base was chosen over the Debian 12 one after a scan: the Debian 12 Java
image shipped an older Java 21 update and one critical and twelve high vulnerabilities with fixes
available, while the Debian 13 image had none.

Pushing the image to the registry and deploying it belong to the deploy pipeline (KAN-197).
