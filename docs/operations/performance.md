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
| Requests in all | about 21 a second | about 63 a second |

### Flows in the simulation

`PeakTrafficSimulation` runs four groups of users at once:

| Group | Rate in the busiest hour | What each does |
|---|---|---|
| Customers browsing | 3.3 new sessions a second | Opens the location list, views one location after 2 to 5 seconds and its public menu, and reads its reviews half the time after another 3 to 10 seconds |
| Guests ordering | 75% of orders (0.17 a second) | Opens the location list and a menu, builds a cart for 20 to 60 seconds, then checks the cart and places a pickup order paid in cash at the counter |
| Loyalty members ordering | 25% of orders (0.06 a second) | Signs in, reads their points and rewards, orders the same way, and reads their points history half the time |
| Staff screens | 60 open | Sign in once at the start of service and take the next location in turn, then every 30 seconds reload the profile, menu categories, printers and the location's order list. The first screen at each location accepts a new order when one is waiting, and any answer but success counts as an error. Half the seeded locations accept orders by themselves (the default since KAN-306) and half wait for staff, so both paths are loaded |

Orders are paid in cash so no card payment leaves the test; card payments are Stripe's calls and
are not load-tested here. Live order updates over server-sent events are deferred (KAN-107), so
kitchen screens follow new orders by reloading the order list, which the staff screens do. Points
are earned when a cash order is picked up, which the simulation does not do; members' reads of
their balance, rewards and history are loaded.

The real run waited until all go-live code had merged (the owner's decision), so the budgets below
are set from runs that include every flow.

## Budgets

`load-tests/src/test/resources/budgets.properties` holds them, one 95th and one 99th percentile
latency per request, plus:

- at most 1% of requests may fail;
- throughput must reach 90% of the rate the workload generates, so a server that falls behind
  fails the run.

The numbers in the file were set from the first full runs on the owner's Mac (below): at least
three times the slower of the two runs, never under 50 ms for the 95th percentile or 100 ms for
the 99th so that noise in one run does not fail it, and about twice for sign-in, whose time is
password hashing and varies little. They are confirmed on the production host once it exists.
They hold for the size planned for production, 2 GB and 2 CPUs, which is what `load-tests/run.sh`
uses unless told otherwise; a run at the 512 MB, one-CPU default in `deploy/compose.yaml` is slower
and may miss them.

### Measured on Dec 24, 2026

Both runs were on the owner's Mac (Apple Silicon, Docker Desktop with 10 CPUs and 16 GB) on the
code merged that day (`d832ce2e`), with the application limited to 2 GB and 2 CPUs, a two-minute
ramp-up and ten steady minutes. PostgreSQL ran under emulation, so database time reads higher than
it will on the x86 production host.

| | Busiest hour | 3 times the busiest hour |
|---|---|---|
| Requests answered | 14,557 | 43,501 |
| Requests failed | 0 | 0 |
| Throughput (floor: 90% of the workload's rate) | 19.15 a second (floor 17.30) | 56.42 a second (floor 51.91) |
| All requests, 95th / 99th percentile | 15 / 59 ms | 10 / 35 ms |
| Slowest request | 915 ms | 418 ms |
| Container memory, peak (limit 2 GB) | 643 MiB | 724 MiB |
| Container CPU, peak (limit 2 CPUs) | 79% of one CPU | 128% of one CPU |
| Database connections busy, peak | 2 of 10 open | 4 of 10 open |
| Requests that timed out waiting for a connection | 0 | 0 |
| Application restarts | 0 | 0 |

Latency per request, 95th / 99th percentile in milliseconds over the whole run, ramp-up included:

| Request | Busiest hour | 3 times the busiest hour | Budget |
|---|---|---|---|
| list locations | 16 / 20 | 11 / 14 | 50 / 100 |
| view location | 12 / 18 | 8 / 11 | 50 / 100 |
| view menu | 7 / 13 | 6 / 9 | 50 / 100 |
| list reviews | 14 / 20 | 10 / 13 | 50 / 100 |
| sign in | 370 / 677 | 351 / 371 | 800 / 1500 |
| my profile | 13 / 28 | 11 / 16 | 50 / 100 |
| list menu categories | 8 / 13 | 7 / 10 | 50 / 100 |
| list printers | 8 / 13 | 6 / 10 | 50 / 100 |
| list orders | 9 / 15 | 8 / 11 | 50 / 100 |
| read order | 9 / 12 | 6 / 10 | 50 / 100 |
| accept order | 31 / 196 | 21 / 30 | 100 / 600 |
| check cart | 19 / 28 | 15 / 27 | 75 / 150 |
| place order | 47 / 114 | 39 / 49 | 150 / 350 |
| my loyalty | 6 / 11 | 8 / 11 | 50 / 100 |
| my rewards | 9 / 12 | 7 / 13 | 50 / 100 |
| my points history | 11 / 13 | 6 / 12 | 50 / 100 |

Every budget that was in the file before these runs was met in both. The busiest hour reads
slower than three times it on most requests most likely because the application is still warming up
(the JVM compiling its code) for a larger share of the lighter run; with few samples the 99th
percentile is close to the slowest single request (67 orders accepted and 96 sign-ins in the
busiest hour).

## Running a load test

`load-tests/run.sh` does everything in one command:

1. builds the application image from the repository's `Dockerfile` (or uses `APP_IMAGE`);
2. starts it with `deploy/compose.yaml`, so it runs exactly as deployed (`load-tests/compose.yaml`
   changes only the rate limits that count per address or per user, see below);
3. creates a throwaway tenant, owner and 50 customers with `load-tests/seed-tenant.sql`, then
   through the API (`SeedSimulation`) 20 locations open around the clock and taking cash pickup
   orders, each with six menu categories of four priced items, and a loyalty program at every
   location that every customer joins;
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

### On the staging host (Linux)

The production-size check (KAN-194) runs the same script on a Linux x86 host like production's.
On the staging host it starts its own throwaway application and database, as project
`dishpatch-load-test` on its own network, and never touches the staging stack
(`dishpatch-staging`), its database or its port. Only with the owner's go-ahead: the run keeps
about two CPUs busy for 14 minutes, so staging answers more slowly meanwhile.

Before the run, on the host:

```bash
nproc                                   # at least 6: 2 for the app, the rest for PostgreSQL, Gatling and staging
free -g                                 # at least 6 GB available
java -version                           # JDK 21; Maven comes from the repository's wrapper
ss -ltn | grep -c ':18080 '             # 0: the port the test app will use is free
docker network ls -q --filter name=dishpatch-load-test | wc -l   # 0: no run left over
ip route | grep -c '172.31.251.'        # 0: the test network's range is free
grep '^APP_IMAGE=' /opt/dishpatch/deploy/.env   # the digest staging runs, to test the same image
```

Pause deploys so a merge can't redeploy staging in the middle of the run: `sudo ./svc.sh stop` in
the runner's directory (start it again at the end).

The run, from a clone of the repository at the commit staging runs:

```bash
cd ~/dishpatch
git fetch -q origin && git checkout --detach <commit staging runs>
APP_PORT=18080 APP_IMAGE=ghcr.io/junkerilabs/dishpatch@sha256:<digest> load-tests/run.sh
echo "exit $?"
```

`APP_IMAGE` tests the image staging already runs instead of building one on the host. The size is
the production one by default (2 GB, 2 CPUs).

It passes when it exits 0: every budget met, no failed request beyond the error budget, the
throughput floor reached and no restart. Copy `load-tests/target/load-test/resource-use.md` and the
summary of the Gatling report there (requests, failures, throughput, 95th and 99th percentiles) into
the measurements above and the [verification report](../verification/verification-report.md).

Afterwards:

```bash
docker ps -aq --filter label=com.docker.compose.project=dishpatch-load-test | wc -l      # 0
docker volume ls -q --filter label=com.docker.compose.project=dishpatch-load-test | wc -l # 0
ls load-tests/.env.run 2> /dev/null | wc -l                                             # 0: the run's secrets are gone
```

The script removes its containers, volumes and generated secrets itself, also when it fails. If it
was killed before it could, `docker compose -p dishpatch-load-test down -v --remove-orphans` and
`rm -f load-tests/.env.run` finish the job. Delete `load-tests/target` once the report is copied,
and start the deploy runner again: `sudo ./svc.sh start`.

### Options

| Setting | Default | What it changes |
|---|---|---|
| `LOAD_FACTOR` | `1` | Multiple of the busiest hour |
| `APP_IMAGE` | built from the `Dockerfile` | Test an image that already exists |
| `APP_PORT` | `8080` | Local port the application listens on |
| `APP_MEMORY_LIMIT` | `2g` | The application's memory limit; production may grow to `2g` |
| `APP_CPUS` | `2` | The application's CPU limit (production and staging set `2`; `deploy/compose.yaml` defaults to `1`) |
| `CUSTOMERS` | `50` | Customer accounts seeded for the loyalty members who order |
| `KEEP_RUNNING=1` | off | Leave the containers up afterwards to look at them |
| `-DsteadyStateSeconds=` | `600` | Time held at full load |
| `-DrampUpSeconds=` | `120` | Time to reach full load |
| `-Dlocations=`, `-DpeakOrdersPerHour=`, `-DviewsPerOrder=`, `-DscreensPerLocation=` | the model above | One assumption at a time |
| `-DmemberOrderShare=` | `0.25` | Share of orders placed by signed-in loyalty members |

Some rate limits are raised for the run only (`load-tests/compose.yaml`): sign-in, the whole-API
limits, the cart check and order placement. Every simulated visitor, guest and screen comes from
the one load-generator address, and every screen signs in as the one seeded owner, where real ones
come from their own addresses and staff accounts. Every other limit keeps its production value.

## The report

Each run leaves `load-tests/target/load-test/`:

- the Gatling report (`index.html`): latency percentiles, error rate and throughput per request,
  and each budget met or missed;
- `resource-use.md`: peak container memory against its limit, CPU against its limit,
  database connections busy out of the pool, how many requests timed out waiting for a connection
  (from the application's log), and how many times the application restarted. A restart fails the
  run: it means the container was killed for memory or crashed;
- `samples.csv`: the raw samples behind it.

The script exits non-zero when a budget is missed, so it can gate a pipeline. On the staging host
it runs the same way, beside staging ([on the staging host](#on-the-staging-host-linux)).

## Things learned so far

- A burst of sign-ins starves the half-CPU container. When 60 screens signed in within 20 seconds,
  password hashing used all the CPU, requests held database connections longer, the pool of 10
  ran out, and every endpoint answered 500 until the burst passed. Screens signing in over two
  minutes did not do this. That trial seeded the owner's password at bcrypt cost 10; the seed now
  uses the application's cost of 12, four times the work per sign-in, so the real run checks the
  shift-start case at its true cost.
- In a short trial with five locations, the container's memory reached about 460 MiB of its 512 MiB
  limit. The full and three-times runs watch it closely.
- Dec 24, 2026, with all four groups (ordering, loyalty and order lists added) on the code merged
  that day, in the sandbox used to build the test, with a two-minute ramp and two steady minutes:
  - At the 512 MB limit, with the image's own memory flags, all 4,375 requests were answered and
    the throughput floor was met, but memory peaked at 507 of 512 MiB, with nothing to spare. An
    earlier try with a 30-second ramp, on an image built without those flags, was killed by the
    kernel for memory in the second minute (`dmesg`: memory cgroup out of memory, about 508 MB
    resident), and every request in flight failed.
  - At a 2 GB limit the same workload peaked at about 600 MiB, with 4,382 of 4,383 requests
    answered and the throughput floor met.
  - The heap is 35% of the limit, so most of that memory is outside the heap (class metadata,
    compiled code, threads). Production may grow to 2 GB with 512 MB reserved, which covers it; a
    host left at the 512 MB default in `deploy/compose.yaml` sits at the edge. The full runs on the
    owner's Mac confirmed it at production size: 643 MiB at the busiest hour and 724 MiB at three
    times it.
- In those short sandbox runs at half a CPU most of the earlier, provisional latency budgets were
  missed, ramp-up included.
- At 2 GB and 2 CPUs (the full runs above) three times the busiest hour used about a third of the
  memory limit, under two thirds of the CPU limit and at most 4 of the pool's 10 database
  connections, with no failed request, so the size planned for production has room beyond the
  headroom the model asks for.
