# Performance: workload model, budgets and load tests

There is no production traffic yet, so performance targets come from a workload model of the
expected restaurant traffic (KAN-166) and are checked by repeatable load tests (KAN-194). The
peak, three-times-peak and soak runs and their fixes are KAN-195.

## Workload model

The owner approved these launch numbers on Dec 21, 2026. Change them here and in
`load-tests/src/test/java/dev/manish/dishpatch/load/Workload.java` together.

| Assumption | Value |
|---|---|
| Restaurant locations on the platform | 20 |
| Orders per location in the busiest hour | 40 |
| Menu views for every order placed | 15 |
| Staff screens open per location during service (kitchen, counter, manager) | 3 |
| Headroom the system must handle | 3 times the busiest hour |

What that means for the API in the busiest hour:

| Flow | Busiest hour | 3 times the busiest hour |
|---|---|---|
| Orders placed | 800 an hour (0.22 a second) | 2,400 an hour (0.67 a second) |
| Customers browsing (one menu view each) | 3.3 new sessions a second | 10 a second |
| Staff screens open | 60 | 180 |
| Requests in all, today's endpoints | about 14 a second | about 43 a second |

A browsing session opens the location list, views one location after 2 to 5 seconds, and reads
its reviews half the time after another 3 to 10 seconds. A staff screen signs in once at the start
of service and then reloads its data every 30 seconds.

### Flows still to add

The model covers every key flow, but only the endpoints that exist can be loaded. Each story adds
its flow to `PeakTrafficSimulation` when its endpoint is built:

| Flow | Rate in the busiest hour | Added by |
|---|---|---|
| Public menu, in place of the location view | one per browsing session | the public menu story |
| Order placement (guest and signed in) | 0.22 a second | KAN-97 |
| Order list on staff screens, in place of today's screen reload | one per screen per reload | KAN-97 |
| Live order updates: one open connection per staff screen and per waiting customer | 60 screens plus about 40 customers | the live updates story |
| Loyalty: points balance on the account page and points earned with each paid order | with each signed-in order | the loyalty stories (Phase 7) |

The real run waits until all go-live code and the loyalty program have merged, so the budgets below
are set from a run that includes these flows.

## Budgets

`load-tests/src/test/resources/budgets.properties` holds them, one 95th and one 99th percentile
latency per request, plus:

- at most 1% of requests may fail;
- throughput must reach 90% of the rate the workload generates, so a server that falls behind
  fails the run.

The numbers in the file today are provisional. They are replaced by measurements from the first
full run on the owner's Mac (below), with margin, and confirmed on the production host once it
exists. The container is limited to the deployed size either way (`APP_MEMORY_LIMIT` and
`APP_CPUS` in `deploy/compose.yaml`; at least one CPU, so the app starts within the health check's
window).

## Running a load test

`load-tests/run.sh` does everything in one command:

1. builds the application image from the repository's `Dockerfile` (or uses `APP_IMAGE`);
2. starts it with `deploy/compose.yaml`, so it runs exactly as deployed (`load-tests/compose.yaml`
   changes only the sign-in rate limit, see below);
3. creates a throwaway tenant and owner with `load-tests/seed-tenant.sql`, then 20 locations with
   opening hours and menu categories through the API (`SeedSimulation`);
4. applies the workload with Gatling (`PeakTrafficSimulation`) and checks the budgets, while
   sampling the container's memory and CPU (`docker stats`) and the database connections in use
   (`load-tests/connections.sql`) every few seconds;
5. writes the report and removes every container and volume it started.

Every secret in the run is generated for that run and deleted afterwards.

### On a Mac

Needs Docker Desktop and JDK 21; Maven comes from the repository's wrapper. In Docker Desktop,
give it at least 4 CPUs and 8 GB of memory (Settings, Resources) so the load generator never
competes with the application, and keep "Use Rosetta for x86_64/amd64 emulation on Apple Silicon"
on (Settings, General).

From the repository folder:

```bash
load-tests/run.sh                    # the busiest hour: 2 minutes ramp-up, 10 minutes steady
LOAD_FACTOR=3 load-tests/run.sh      # three times the busiest hour
```

On Apple Silicon the PostGIS image has no Arm build, so PostgreSQL runs under emulation and
database time reads higher than on the x86 production host. A run that meets the budgets on the
Mac will meet them there; a miss on database-heavy requests is checked again on the production
host before anything is changed.

### On Windows

The script is Bash: run it in WSL 2 with Docker Desktop's WSL integration on, from a clone inside
the WSL file system.

### Options

| Setting | Default | What it changes |
|---|---|---|
| `LOAD_FACTOR` | `1` | Multiple of the busiest hour |
| `APP_IMAGE` | built from the `Dockerfile` | Test an image that already exists |
| `APP_PORT` | `8080` | Local port the application listens on |
| `KEEP_RUNNING=1` | off | Leave the containers up afterwards to look at them |
| `-DsteadyStateSeconds=` | `600` | Time held at full load |
| `-DrampUpSeconds=` | `120` | Time to reach full load |
| `-Dlocations=`, `-DpeakOrdersPerHour=`, `-DviewsPerOrder=`, `-DscreensPerLocation=` | the model above | One assumption at a time |

The sign-in rate limit is raised for the run only (`load-tests/compose.yaml`): every simulated
screen signs in from the one load-generator address, where real screens sign in from their own
restaurants' addresses. Every other limit keeps its production value.

## The report

Each run leaves `load-tests/target/load-test/`:

- the Gatling report (`index.html`): latency percentiles, error rate and throughput per request,
  and each budget met or missed;
- `resource-use.md`: peak container memory against its 512 MiB limit, CPU against its half-CPU
  limit, database connections busy out of the pool, and how many requests timed out waiting for a
  connection (from the application's log);
- `samples.csv`: the raw samples behind it.

The script exits non-zero when a budget is missed, so it can gate a pipeline. Staging runs it the
same way once the staging host exists (KAN-196).

## Things learned so far

- A burst of sign-ins starves the half-CPU container. When 60 screens signed in within 20 seconds,
  password hashing used all the CPU, requests held database connections longer, the pool of 10
  ran out, and every endpoint answered 500 until the burst passed. Screens signing in over two
  minutes did not do this. That trial seeded the owner's password at bcrypt cost 10; the seed now
  uses the application's cost of 12, four times the work per sign-in, so the real run checks the
  shift-start case at its true cost.
- In a short trial with five locations, the container's memory reached about 460 MiB of its 512 MiB
  limit. The full and three-times runs watch it closely.
