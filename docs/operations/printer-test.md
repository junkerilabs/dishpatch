# Testing with real printers

This is how to check that real cloud printers connect to the broker, report their status and print.
Run it before go-live, and again after any change to printing. It uses the local development stack,
so it needs no staging host. Until staging runs the broker, it runs on the owner's Mac Studio
(owner's decision, Dec 21); any machine with Docker Desktop works the same way.

During the test, the local broker accepts plain MQTT on port 1883 from the local network, so the
printers can reach it. It never faces the internet, holds no production data and goes back to
localhost-only when the test ends. Production keeps TLS on port 8883.

`scripts/printer-test.sh` does the API part: it makes a test restaurant, adds each printer by its
CPU id, sends each one a test page and prints how each job ended.

## What you need

- The [prerequisites](../../README.md#prerequisites): JDK 21 and Docker Desktop.
- Each printer's CPU id, from its self-test page or the printer's setup tool (the printer's manual
  says how to print the self-test page).
- The printers and the computer on the same local network.

## 1. Set up `.env`

1. Check that Docker Desktop is running: `docker info`.
2. Get the latest code: `git checkout main && git pull`.
3. `cp .env.example .env` if there is no `.env` yet, then:
   - give every `change-me` value a new password;
   - replace each `replace-with-openssl-rand-base64-48-…` value with its own
     `openssl rand -base64 48`;
   - set `SECRETS_KEYSET` to a key set made as
     [secret encryption](secret-encryption.md#make-a-key-set) shows, without quotes;
   - set `PRINTING_ENABLED=true`;
   - set `MQTT_BIND_ADDRESS=0.0.0.0`, so printers on the network can reach the broker;
   - set `MQTT_PRINTER_ACCOUNTS` to one `CPUID:password` pair per printer, separated by spaces.
     Make each password with `openssl rand -hex 16`;
   - set `TURNSTILE_ENABLED=false` for the test. The script signs up its test owner, and sign-up
     asks for a bot check that a script cannot pass. Set it back to `true` afterwards.

## 2. Start the stack

```bash
docker compose up -d --wait
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

Wait for `Started DishpatchApplication`.

When macOS asks whether Docker may accept incoming network connections, allow it.

## 3. Point the printers at the broker

1. Find the computer's address on the network. On macOS, `route get default | grep interface`
   names the interface (for example `en0`), then `ipconfig getifaddr en0` prints the address. On
   Linux, `hostname -I`.
2. On each printer, set the MQTT server to that address, port 1883, user name its CPU id and the
   password from `MQTT_PRINTER_ACCOUNTS`.
3. Check that each printer signs in and sends heartbeats:

   ```bash
   docker compose logs -f mosquitto
   ```

   Each CPU id appears as a new client. Heartbeats arrive about every 30 seconds. To watch them with
   the worker login the broker container already has, so no password goes into shell history:

   ```bash
   docker compose exec mosquitto sh -c \
     'mosquitto_sub -h localhost -u "$MQTT_WORKER_USERNAME" -P "$MQTT_WORKER_PASSWORD" -t heartbeat -v'
   ```

## 4. Print a test page on each printer

From the repository root, with the application running:

```bash
scripts/printer-test.sh CPUID1 CPUID2
```

Each run makes a new owner with a random password, a new test location and new printer records, so
it can be repeated. For each printer it shows:

- **The status line.** A connected printer shows `"online":true`, any problems such as
  `OUT_OF_PAPER` or `COVER_OPEN`, and its connection (`ETHERNET`, `WIFI` or `CELLULAR`).
  `"online":false` means no heartbeat has arrived yet; check step 3.
- **The test page request.** `HTTP 202` means the job was accepted. Any other code stops the script.

Each printer should print a test page. The script then waits for every job to end (up to 120
seconds; set `WAIT_SECONDS` to change it) and prints one row per printer:

| Outcome | Meaning |
| --- | --- |
| `PRINTED` | The printer printed the page. This is the pass. |
| `RECEIVED_NOT_PRINTED` | The printer got the job but did not confirm printing it, for example with no paper. |
| `TIMED_OUT` | The printer dropped the job because its deadline passed. |
| `DISCARDED` | The printer dropped the job because it had seen the ticket id before. |
| `NOT_RECEIVED` | No printer confirmed the job after every attempt: check its MQTT settings and step 3. |

To report the result, send each printer's status line, whether paper came out and the final table.
Never include passwords or tokens.

## 5. Check TLS on each printer

Production brokers accept printers only over TLS on port 8883 (KAN-205). HSPOS's "Cloud Printer
MQTT Communication Protocol" (V1.0, Oct 7, 2026), which covers the HS-830 series, says the printer
supports TLS and turns it on in the same setup tool as the broker address. It doesn't say which
TLS versions and ciphers the printer uses, or whether it checks the broker's certificate. This
check answers those for each printer model, on the local stack, with throwaway certificates.

1. **Certificates.** Find this computer's address as in section 3, then make a test CA and four broker
   certificates for it: `scripts/printer-tls-certs.sh make 192.168.1.20` (your address). They go
   under `target/printer-tls`, which Git ignores, and stay on this computer.
2. **Broker with TLS.** In `.env`, set `MQTT_BIND_ADDRESS=127.0.0.1`, so plain 1883 stays on this
   computer for the application. Then start the broker with its TLS listener, published on the
   network: `docker compose -f docker-compose.yml -f docker-compose.printer-tls.yaml up -d --wait`.
3. **The printer.** In the setup tool, turn TLS on, set the port to 8883 and keep the address from
   section 3. If the tool has a place for a CA certificate, load the test CA,
   `target/printer-tls/ca/ca.pem`, so the printer trusts the `good` certificate. Note any place to
   load a client certificate or key, and take a screenshot of its TLS settings. If the tool has no
   CA field and the printer refuses `good` in step 4, note that: it means the printer checks
   certificates against its own list of public CAs, which this local test can't satisfy.
4. **Signs in over TLS?** `docker compose logs -f mosquitto` shows `New connection from ... on port
   8883` and then the CPU id as a new client. Then run section 4 (`scripts/printer-test.sh`): a
   `PRINTED` test page, the status line (`"online":true`, paper and cover problems) and a clean cut
   mean printing, status and the cutter all work over TLS.
5. **Does it check the certificate?** For each of `unknown-ca`, `wrong-name` and `expired`, run
   `scripts/printer-tls-certs.sh use unknown-ca` (and so on), `docker compose restart mosquitto`,
   restart the printer and watch the log for a minute. A printer that checks certificates is
   refused or gives up; one that signs in anyway would also sign in to an impostor broker.
   Finish with `use good` and a restart.
6. **TLS version and cipher.** Stop the broker (`docker compose stop mosquitto`) and listen with
   OpenSSL instead:
   `openssl s_server -accept 8883 -cert target/printer-tls/active/fullchain.pem -key target/printer-tls/active/privkey.pem`.
   Restart the printer. When it connects, OpenSSL prints `Shared ciphers:` (what the printer
   offers) and the protocol and cipher it agreed. Run it again with `-tls1_3`, then with `-tls1_2`,
   to see which versions the printer can use. Press Ctrl-C and `docker compose start mosquitto`
   afterwards.
7. **Firmware.** Note the firmware version from the printer's self-test page.

Report one row per printer model and firmware, without passwords or keys:

| Model | Firmware | Signs in over TLS | TLS versions and agreed cipher | Refuses unknown CA / wrong name / expired | CA, client certificate or key fields in the tool | Status, printing and cutter over TLS |
| --- | --- | --- | --- | --- | --- | --- |

Afterwards, start the broker without the TLS file (`docker compose up -d`) and delete the test
certificates with `rm -r target/printer-tls`.

## 6. Afterwards

Take the broker back off the network: set `MQTT_BIND_ADDRESS=127.0.0.1` and
`TURNSTILE_ENABLED=true` in `.env`, then run `docker compose up -d`. `docker compose down` stops
everything; add `-v` to delete the local data, test restaurant included.
