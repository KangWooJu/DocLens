# Deploy DocLens to AWS

Manual runbook for three Lightsail VMs in Seoul (`ap-northeast-2`, one AZ `ap-northeast-2a`) running systemd units without Docker, one private S3 bucket and four IAM users. Whoever deploys provisions the AWS resources (account, bucket, VMs, static IPs, IAM users and keys) and keeps their own values in git-ignored files. Nothing deployment-specific is committed here.

| VM | Lightsail name | Size | Runs |
|---|---|---|---|
| VM1 | `doclens-collector` | 1 GB | `doclens-collector-api` (HTTPS 8000), `doclens-collector-worker` |
| VM2 | `doclens-scheduler` | 1 GB | `doclens-scheduler` (health on `127.0.0.1:8081`) |
| VM3 | `doclens-pipeline` | 2 GB | `doclens-pipeline` (HTTPS 8080), PostgreSQL 17 (TLS 5432) |

Private names used by every VM, certificate and URL: `collector.doclens.internal`, `scheduler.doclens.internal`, `pipeline.doclens.internal`, `pg.doclens.internal`.

## Files

| Path | Use |
|---|---|
| `local.env.example` | Non-secret placeholder names. Copy to `local.env` (git-ignored) |
| `iam/*.json` | IAM inline policies and the bucket policy (templates) |
| `env/*.env.example` | Service env files for `/etc/doclens/` (templates; secrets left empty) |
| `postgres/pg_hba.conf.template` | Whole `pg_hba.conf` (template) |
| `postgres/doclens.conf`, `postgres/bootstrap.sql` | PostgreSQL settings, databases, roles and schemas |
| `postgres/ops-ro-grant.sql` | Read-only operator role `doclens_ops_ro` for the maintenance CLI (idempotent) |
| `systemd/*.service` | Units for `/etc/systemd/system/` |
| `ssh/00-doclens.conf` | sshd drop-in for all three VMs |
| `ssh/99-doclens-tunnel.conf` | sshd `Match` block for the tunnel user, VM3 only |
| `tls/ca.cnf`, `tls/leaf.cnf` | OpenSSL profiles for the internal CA and the three server leaves |
| `check-log-secrets.sh` | Counts secret values found in the whole journal and the PostgreSQL logs (expect 0) |
| `drill-compare.sql` | Row counts, Flyway versions and publication number for the restore drill |

## Conventions

- **Where and who** precede every command: `PC` is the operator PC at the repository root of the commit being deployed; `VM1 ubuntu` is an SSH session as `ubuntu` (commands that need root use `sudo`; `sudo -u <user>` runs as that user); `admin` is your MFA admin identity (`--profile "$AWS_ADMIN_PROFILE"`).
- **Placeholders.** Templates contain only `${NAME}` placeholders listed in `local.env.example`. Fill every value (quote a value that contains spaces), check that none is empty, then render on the PC with an explicit variable list so nothing else is touched:

  ```bash
  # PC
  cp deploy/aws/local.env.example deploy/aws/local.env   # once, then fill it in
  grep -nE '^[A-Z0-9_]+=$' deploy/aws/local.env          # must print nothing before rendering
  set -a; . deploy/aws/local.env; set +a
  VARS=$(sed -n 's/^\([A-Z0-9_]*\)=.*/$\1/p' deploy/aws/local.env)
  render() { envsubst "$VARS" < "deploy/aws/$1"; }
  ```

  `tls/*.cnf` use OpenSSL's own `$ENV::LEAF` and are never rendered.
- **Secrets** (tokens, PG passwords, access keys) never go into the repository, `local.env` or shell history, and are never printed. Keep them in a password manager and type them into `/etc/doclens/*.env` on the VM with `sudoedit`. Use nano for that (`export SUDO_EDITOR=nano`, set in R3-3); vim keeps yanked text in `~/.viminfo` unless you `:set viminfo= noswapfile` first. Rendered and filled files live only in `~/doclens-ops/` (0700) on the PC.
- **TLS keys** stay where they are used: the CA key on the PC, each leaf key on its VM (generated there as root). Only CSRs and certificates travel ([Leaf certificate](#leaf-certificate)).
- **VM shells** read the non-secret values they need (bucket, private IPs, private CIDR) from `~/doclens-local.env` (copied in R3): `set -a; . ~/doclens-local.env; set +a`.
- **Release variables** on every VM: `SHA12=<first 12 characters of the commit>; R=/opt/doclens/releases/$SHA12`.
- **S3 as a service key** (VM1, VM3, only while `aws-cli` is installed for tests). The key stays in that subshell:

  ```bash
  s3as() { ( export AWS_ACCESS_KEY_ID="$(sudo sed -n 's/^DOCLENS_S3_ACCESS_KEY=//p' "$1")" \
      AWS_SECRET_ACCESS_KEY="$(sudo sed -n 's/^DOCLENS_S3_SECRET_KEY=//p' "$1")" AWS_DEFAULT_REGION=ap-northeast-2
    shift; aws --endpoint-url https://s3.ap-northeast-2.amazonaws.com s3api "$@" ); }
  ```

- **Started units** pass the hardened-unit check: 60 s after start, `systemctl is-active <unit>` is `active` and `systemctl show -p NRestarts --value <unit>` is `0`. Record `systemd-analyze security <unit> --no-pager | tail -1` in the operations log.

Cautions:

- Opening a port in the Lightsail firewall for debugging leaves ufw as the only filter on that port.
- Upload to S3 only with `aws s3api put-object --if-none-match '*'`. Never use `aws s3 cp`: above 8 MB it switches to multipart, which the bucket policy denies.
- Dropping and recreating a schema also drops its default privileges: re-run that schema's block of `bootstrap.sql`.
- After every deploy and after the first `collect-now`, check `scheduler.runs.last_error` for `transport CONNECT`: a TLS mistake (wrong CA, name mismatch) does not stop the scheduler, it retries forever.
- Units use `ProtectHome=tmpfs`, not `yes`: libpq looks for `~/.postgresql/postgresql.crt`, and an unreadable home (`yes`) makes every collector DB connection fail with `could not open certificate file ... Permission denied`.

## R0. Before creating anything (PC, you)

1. Confirm the region (Seoul), sizes (1 GB, 1 GB, 2 GB) and systemd.
2. Pricing Calculator for Seoul (Lightsail 1+1+2 GB and the 4 GB case, S3 5 GB, before credits and free trials). Over USD 40 per month: stop.
3. Account: paid plan, root MFA, a daily MFA admin identity. Record credit balance and whether a Lightsail free trial applies.
4. Local rehearsals, all required:
   - **VM2 memory**: in an `ubuntu:24.04` container with `openjdk-21-jre-headless`, `--memory=1g --cpus=2` and no swap, run the scheduler with the unit's JVM flags and a concurrent `collect-now` JVM with the R8 flags; record both `VmHWM` values, the container `memory.stat` `anon` peak and the lowest free memory. Over 850 MiB in total: try `-Xmx96m` for the command JVM and `-XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m` for both first.
   - **Database**: `bootstrap.sql` plus [Migrate](#migrate) (same arguments, `migrate.env` pool size 2) against a `pgvector/pgvector:0.8.7-pg17-trixie` container (the compose image) with the deploy commit's `pipeline.jar`, twice (the second run reports "up to date").
   - **TLS**: `collector api --ssl-certfile/--ssl-keyfile`, the pipeline SSL bundle, the scheduler SSL bundle (including one `collect-now` with the bundle set), and `verify-full` from psycopg and pgjdbc, with certificates from `tls/*.cnf`.
   - **Hardened units**: if a Linux host with systemd is at hand, start the four units there once and pass the hardened-unit check; otherwise the check happens on the VMs (R4 to R6).

Check: the estimate and the rehearsal results are recorded in your operations log.

## R1. Prepare the PC (PC)

Requires OpenSSL 3 or later (`openssl version`; macOS `/usr/bin/openssl` is LibreSSL and cannot read `leaf.cnf`), `envsubst` (gettext) and `jq`.

```bash
# PC
umask 077; mkdir -p ~/doclens-ops/{tls,render,release,backup,mcp}; chmod 700 ~/doclens-ops
REPO=$PWD
```

1. Internal CA (passphrase prompted; keep `ca.key` encrypted on the PC plus one offline copy). Leaf certificates are signed later from CSRs made on the VMs:

   ```bash
   # PC
   cd ~/doclens-ops/tls
   openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -aes256 -out ca.key
   openssl req -x509 -new -config "$REPO/deploy/aws/tls/ca.cnf" -key ca.key -days 1826 -sha256 -out ca.crt
   cd "$REPO"
   ```

   Check: `openssl x509 -in ~/doclens-ops/tls/ca.crt -noout -ext basicConstraints,keyUsage,nameConstraints` shows `CA:TRUE, pathlen:0`, `Certificate Sign, CRL Sign` and `Permitted: DNS:doclens.internal`. OpenSSL clients (libpq, curl, `openssl s_client`) enforce this constraint; Java's PKIX validation does not apply a trust anchor's own name constraints, so for the JVM services it adds no protection (checked with JDK 21.0.2 on 2026-12-01).

2. Tokens (`scheduler`, `operator`) and five PG passwords, never printed:

   ```bash
   # PC
   for c in scheduler operator; do
     (umask 077; python3 -c "import secrets,hashlib;t=secrets.token_urlsafe(32);print(t, hashlib.sha256(t.encode()).hexdigest())" > ~/doclens-ops/$c.token)
   done
   (umask 077; printf 'Authorization: Bearer %s\n' "$(cut -d' ' -f1 ~/doclens-ops/operator.token)" > ~/doclens-ops/operator.header)
   for r in doclens_migrator collector_app scheduler_app pipeline_app doclens_ops_ro; do (umask 077; openssl rand -hex 32 > ~/doclens-ops/$r.pw); done
   ```

   Move each value into your password manager through the clipboard, never with `cat`: `cut -d' ' -f1 ~/doclens-ops/scheduler.token | pbcopy` (raw token), paste, then `cut -d' ' -f2 … | pbcopy` (its SHA-256 hex), paste; `tr -d '\n' < ~/doclens-ops/collector_app.pw | pbcopy` for a password. Clear the clipboard with `pbcopy < /dev/null`, then delete the `.token` and `.pw` files (keep `operator.header`).

3. Tunnel key: `ssh-keygen -t ed25519 -f ~/.ssh/doclens-tunnel -C doclens-tunnel`.

4. Artifacts from a merged `dev` commit (clean tree):

   ```bash
   # PC
   SHA=<full commit sha>; SHA12=${SHA:0:12}
   git fetch && git switch --detach "$SHA"
   test -z "$(git status --porcelain)" && test "$(git rev-parse HEAD)" = "$SHA"
   ./gradlew :pipeline:bootJar :scheduler-server:bootJar :maintenance-cli:bootJar
   O=~/doclens-ops/release/$SHA12; mkdir -p "$O"
   cp pipeline/build/libs/pipeline.jar scheduler-server/build/libs/scheduler-server.jar maintenance-cli/build/libs/maintenance-cli.jar "$O"/
   git archive -o "$O/doclens-$SHA12-src.tar.gz" "$SHA" collector contracts deploy \
     scheduler-server/src/main/resources/db pipeline/src/main/resources/db
   git rev-parse HEAD > "$O/REVISION"
   (cd "$O" && shasum -a 256 pipeline.jar scheduler-server.jar maintenance-cli.jar "doclens-$SHA12-src.tar.gz" REVISION > SHA256SUMS)
   ```

   Check: `(cd "$O" && shasum -a 256 -c SHA256SUMS)`. Record the JRuby and AsciidoctorJ license files kept in the jar:

   ```bash
   # PC
   cd "$O"; for j in $(unzip -Z1 pipeline.jar 'BOOT-INF/lib/jruby*' 'BOOT-INF/lib/asciidoctorj*'); do
     echo "$j"; unzip -p pipeline.jar "$j" > n.jar; unzip -Z1 n.jar | grep -iE 'license|notice|copying'; done; rm -f n.jar; cd "$REPO"
   ```

5. Render the templates. Run this at R2-4, once `local.env` holds every value (static and private IPs come from R2-3):

   ```bash
   # PC
   grep -nE '^[A-Z0-9_]+=$' deploy/aws/local.env   # must print nothing
   for f in iam/collector.json iam/pipeline.json iam/backup.json iam/mcp.json iam/bucket-policy.json \
            postgres/pg_hba.conf.template env/collector.env.example env/scheduler.env.example \
            env/pipeline.env.example env/migrate.env.example env/ops.env.example; do
     b=$(basename "$f"); render "$f" > ~/doclens-ops/render/"${b%.example}"
   done
   mv ~/doclens-ops/render/pg_hba.conf.template ~/doclens-ops/render/pg_hba.conf
   grep -E '^(DOCLENS_S3_BUCKET|VM[123]_PRIVATE_IP|LIGHTSAIL_PRIVATE_CIDR)=' deploy/aws/local.env > ~/doclens-ops/render/vm.env
   ```

   Check: `grep -n '\${' ~/doclens-ops/render/*` prints nothing, `grep -c '=$' ~/doclens-ops/render/*.env` counts only the secret keys (and `0` for `vm.env`), and `for f in ~/doclens-ops/render/*.json; do jq empty "$f"; done` prints nothing.

## R2. AWS resources (PC, admin)

Order matters: static IPs exist before the IAM policies that name them.

1. **Budgets** (console): one monthly cost budget of USD 40, charge types Tax and Credit excluded, five email alerts: actual 30, 40, 60, 80 and forecast 40. No actions.
2. **S3** bucket in `ap-northeast-2`: Block Public Access on (account and bucket), SSE-S3 default, ACLs disabled, versioning off, no lifecycle.

   ```bash
   # PC (admin); only the bucket name is needed so far
   render iam/bucket-policy.json > ~/doclens-ops/render/bucket-policy.json
   aws s3api put-bucket-policy --profile "$AWS_ADMIN_PROFILE" --bucket "$DOCLENS_S3_BUCKET" \
     --policy file://$HOME/doclens-ops/render/bucket-policy.json
   ```

   Check: `get-bucket-policy`, `get-public-access-block` (four `true`), `get-bucket-versioning` (empty output), `get-bucket-encryption` (`AES256`) with the same profile and bucket.
3. **Lightsail**: register your ed25519 public key; create three Ubuntu 24.04 instances in `ap-northeast-2a` (names and sizes above); attach three static IPs; turn instance IPv6 off; check VPC peering is off; record private IPs and the private CIDR in `local.env`.

   ```bash
   # PC (admin), for each instance name
   aws lightsail set-ip-address-type --profile "$AWS_ADMIN_PROFILE" --region ap-northeast-2 \
     --instance-name doclens-collector --ip-address-type ipv4
   aws lightsail get-instances --profile "$AWS_ADMIN_PROFILE" --region ap-northeast-2 \
     --query 'instances[].[name,privateIpAddress,publicIpAddress,ipv6Addresses]'
   aws lightsail is-vpc-peered --profile "$AWS_ADMIN_PROFILE" --region ap-northeast-2   # false
   ```

   Firewall: replace the default rules (SSH and HTTP from anywhere) with IPv4 SSH from your IP only. If the host key has to be read with browser SSH (R3-1), do that first: browser SSH stops working once the firewall is narrowed.

   ```bash
   # PC (admin), for each instance name
   aws lightsail put-instance-public-ports --profile "$AWS_ADMIN_PROFILE" --region ap-northeast-2 \
     --instance-name doclens-collector --port-infos "fromPort=22,toPort=22,protocol=tcp,cidrs=$OPERATOR_IP/32"
   ```

   Check: `aws lightsail get-instance-port-states --instance-name <name> ...` lists only `22` with `$OPERATOR_IP/32`.

   When your public IP changes (home lines often get a new one), SSH times out at this firewall. Put the new IP into `OPERATOR_IP` in `local.env` (`curl -s https://checkip.amazonaws.com`) and run the same `put-instance-public-ports` command for each instance; it replaces the old rule.
4. **IAM**: first fill the remaining values into `local.env`, re-run the `set -a` and `VARS` lines from [Conventions](#conventions) and render everything (R1-5). Users `doclens-collector`, `doclens-pipeline`, `doclens-backup`, `doclens-mcp`, no console access, one inline policy each from `~/doclens-ops/render/<collector|pipeline|backup|mcp>.json`. Create each access key in the console; VM keys go straight into the env file on the VM (R4, R5), PC keys into `aws configure --profile doclens-backup` and `--profile doclens-mcp`.

   ```bash
   # PC (admin), for each of collector pipeline backup mcp
   aws iam create-user --profile "$AWS_ADMIN_PROFILE" --user-name doclens-collector
   aws iam put-user-policy --profile "$AWS_ADMIN_PROFILE" --user-name doclens-collector --policy-name doclens-collector-s3 \
     --policy-document file://$HOME/doclens-ops/render/collector.json
   ```

   Check: `aws iam get-user-policy --user-name doclens-collector --policy-name doclens-collector-s3 ...` shows the bucket and the VM1 static IP; no user has `s3:DeleteObject` or `iam:*`.

## R3. Every VM (VMn ubuntu)

1. Host key: compare the fingerprint of the first `ssh ubuntu@$VM1_STATIC_IP` with `aws lightsail get-instance-access-details --profile "$AWS_ADMIN_PROFILE" --region ap-northeast-2 --instance-name doclens-collector --protocol ssh --query accessDetails.hostKeys` (PC, admin). If it gives no fingerprint, read `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` in browser SSH before narrowing the firewall.
2. Copy files from the PC (only what each VM needs; no private keys):

   ```bash
   # PC
   O=~/doclens-ops/release/$SHA12; X=~/doclens-ops/render
   for ip in $VM1_STATIC_IP $VM2_STATIC_IP $VM3_STATIC_IP; do
     scp $X/vm.env ubuntu@$ip:doclens-local.env
     ssh ubuntu@$ip mkdir -p release
     scp "$O/doclens-$SHA12-src.tar.gz" "$O/REVISION" "$O/SHA256SUMS" ~/doclens-ops/tls/ca.crt ubuntu@$ip:release/
   done
   scp $X/collector.env ubuntu@$VM1_STATIC_IP:
   scp "$O/scheduler-server.jar" ubuntu@$VM2_STATIC_IP:release/
   scp $X/scheduler.env ubuntu@$VM2_STATIC_IP:
   scp "$O/pipeline.jar" "$O/maintenance-cli.jar" ubuntu@$VM3_STATIC_IP:release/
   scp $X/pg_hba.conf $X/pipeline.env $X/migrate.env $X/ops.env ~/.ssh/doclens-tunnel.pub ubuntu@$VM3_STATIC_IP:
   ```

3. Shell, packages and time:

   ```bash
   # VMn ubuntu
   chmod 600 ~/doclens-local.env; set -a; . ~/doclens-local.env; set +a; export SUDO_EDITOR=nano
   sudo apt update && sudo apt full-upgrade -y
   ```

   Check: `systemctl is-enabled unattended-upgrades` is `enabled`; `chronyc sources -v` shows a selected source.
4. Names, swap, users and directories (`SVC` is `collector`, `scheduler` or `pipeline` for VM1, VM2, VM3):

   ```bash
   # VMn ubuntu
   printf '%s\n' "$VM1_PRIVATE_IP collector.doclens.internal" "$VM2_PRIVATE_IP scheduler.doclens.internal" \
     "$VM3_PRIVATE_IP pipeline.doclens.internal pg.doclens.internal" > ~/doclens-hosts
   sudo tee -a /etc/hosts < ~/doclens-hosts >/dev/null
   # cloud-init rewrites /etc/hosts at boot when manage_etc_hosts is on: then add the lines to its template too
   if sudo grep -rqsE '^manage_etc_hosts:\s*(true|localhost)' /etc/cloud/cloud.cfg /etc/cloud/cloud.cfg.d/; then
     sudo tee -a /etc/cloud/templates/hosts.debian.tmpl < ~/doclens-hosts >/dev/null; fi
   rm ~/doclens-hosts
   sudo fallocate -l 1G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
   echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
   echo 'vm.swappiness=10' | sudo tee /etc/sysctl.d/90-doclens.conf && sudo sysctl --system
   SVC=collector
   sudo useradd --system --no-create-home --shell /usr/sbin/nologin doclens-$SVC
   sudo install -d -o root -g root -m 0755 /opt/doclens /opt/doclens/releases /var/lib/doclens /etc/doclens /etc/doclens/tls
   sudo install -d -o doclens-$SVC -g doclens-$SVC -m 0700 /var/lib/doclens/$SVC
   sudo install -o root -g root -m 0644 release/ca.crt /etc/doclens/tls/
   ```

   Check: `getent hosts pg.doclens.internal`, `swapon --show`, `sysctl vm.swappiness`.
5. Release (VM1 pattern shown; on VM2 add `|scheduler-server\.jar` and on VM3 `|pipeline\.jar|maintenance-cli\.jar` inside the parentheses and to the `install` line; never `--ignore-missing`):

   ```bash
   # VMn ubuntu
   SHA12=<sha12>; R=/opt/doclens/releases/$SHA12
   cd ~/release && grep -E ' (doclens-.*-src\.tar\.gz|REVISION)$' SHA256SUMS | sha256sum -c -
   sudo install -d -o root -g root -m 0755 "$R"
   sudo tar -xzf "doclens-$SHA12-src.tar.gz" -C "$R" --no-same-owner
   sudo install -o root -g root -m 0644 REVISION SHA256SUMS "$R"/
   cd
   ```

   Check: `cat "$R/REVISION"` is the full SHA; `sudo -u doclens-$SVC test -w "$R" && echo FAIL` prints nothing.
6. Leaf certificate: VM1 `collector`, VM3 `pipeline` (VM3 `pg` follows in R4-2), with [Leaf certificate](#leaf-certificate).
7. Firewall (deny private-CIDR SSH before allowing 22):

   ```bash
   # VMn ubuntu
   sudo ufw deny from "$LIGHTSAIL_PRIVATE_CIDR" to any port 22 proto tcp
   sudo ufw allow 22/tcp
   sudo ufw default deny incoming
   sudo ufw default allow outgoing
   # VM1 only
   sudo ufw allow from "$VM2_PRIVATE_IP" to any port 8000 proto tcp
   # VM3 only
   sudo ufw allow from "$VM2_PRIVATE_IP" to any port 8080 proto tcp
   sudo ufw allow from "$VM1_PRIVATE_IP" to any port 5432 proto tcp
   sudo ufw allow from "$VM2_PRIVATE_IP" to any port 5432 proto tcp
   sudo ufw enable
   ```

   Check: `sudo ufw status numbered` lists the deny rule above `22/tcp`.
8. sshd (the `00-` prefix makes these values win over `50-cloud-init.conf`):

   ```bash
   # VMn ubuntu
   sudo install -o root -g root -m 0644 "$R/deploy/aws/ssh/00-doclens.conf" /etc/ssh/sshd_config.d/00-doclens.conf
   sudo sshd -t && sudo systemctl reload ssh
   ```

   Check: `sudo sshd -T -C user=ubuntu,host=pc,addr=203.0.113.1 | grep -E '^(permitrootlogin|passwordauthentication|kbdinteractiveauthentication|allowtcpforwarding|allowagentforwarding|allowstreamlocalforwarding|x11forwarding|permittunnel) '` shows `no` for all eight, and `authenticationmethods` is `publickey`; a new `ssh ubuntu@...` works before you close the old session.

## Leaf certificate

The key is made on its VM as root and never leaves it; the PC signs the CSR. `n` is `collector` (VM1), `pipeline` or `pg` (VM3); `ip` is that VM's static IP.

```bash
# VMn ubuntu
n=collector
sudo sh -c "umask 077; openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out /etc/doclens/tls/$n.key"
[ "$n" = pg ] && sudo chgrp postgres /etc/doclens/tls/pg.key && sudo chmod 0640 /etc/doclens/tls/pg.key
sudo env LEAF=$n.doclens.internal openssl req -new -config "$R/deploy/aws/tls/leaf.cnf" -key /etc/doclens/tls/$n.key > ~/$n.csr
```

```bash
# PC
n=collector; ip=$VM1_STATIC_IP; cd ~/doclens-ops/tls
scp ubuntu@$ip:$n.csr . && openssl req -in $n.csr -noout -verify -subject   # verify OK, subject=CN=<n>.doclens.internal
LEAF=$n.doclens.internal openssl x509 -req -in $n.csr -CA ca.crt -CAkey ca.key \
  -set_serial "0x$(openssl rand -hex 16)" -days 365 -sha256 \
  -extfile "$REPO/deploy/aws/tls/leaf.cnf" -extensions v3_leaf -out $n.crt
openssl verify -CAfile ca.crt $n.crt && scp $n.crt ubuntu@$ip:
cd "$REPO"
```

```bash
# VMn ubuntu
sudo install -o root -g root -m 0644 ~/$n.crt /etc/doclens/tls/ && rm ~/$n.crt ~/$n.csr
```

Check: `openssl x509 -in /etc/doclens/tls/$n.crt -noout -pubkey | cmp - <(sudo openssl pkey -in /etc/doclens/tls/$n.key -pubout)` prints nothing; `sudo ls -l /etc/doclens/tls` shows `$n.key` as `-rw------- root root` (`pg.key`: `-rw-r----- root postgres`).

## R4. VM3 (VM3 ubuntu)

1. PostgreSQL 17 (PGDG) and Java, Java held:

   ```bash
   # VM3 ubuntu
   sudo apt install -y postgresql-common && sudo /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y
   sudo apt install -y postgresql-17 postgresql-17-pgvector openjdk-21-jre-headless
   sudo apt-mark hold openjdk-21-jre-headless
   ```

   Check: `apt-mark showhold` lists `openjdk-21-jre-headless`; `java -version 2>&1 | head -1` goes into the operations log next to the SHA.
2. `pg` leaf ([Leaf certificate](#leaf-certificate) with `n=pg`), then configuration:

   ```bash
   # VM3 ubuntu
   sudo install -o postgres -g postgres -m 0644 "$R/deploy/aws/postgres/doclens.conf" /etc/postgresql/17/main/conf.d/doclens.conf
   sudo install -o postgres -g postgres -m 0640 pg_hba.conf /etc/postgresql/17/main/pg_hba.conf && rm pg_hba.conf
   sudo systemctl restart postgresql@17-main
   ```

   Check: `sudo -u postgres psql -XAt -c 'SHOW ssl' -c 'SHOW listen_addresses' -c 'SHOW max_connections' -c 'SELECT count(*) FROM pg_hba_file_rules WHERE error IS NOT NULL'` prints `on`, `*`, `40`, `0`.
3. Bootstrap and passwords (typed at the `\password` prompts):

   ```bash
   # VM3 ubuntu
   sudo -u postgres psql -X -f "$R/deploy/aws/postgres/bootstrap.sql"
   sudo -u postgres psql -X -d doclens -f "$R/deploy/aws/postgres/ops-ro-grant.sql"
   sudo -u postgres psql -X -d doclens
   #   \password doclens_migrator
   #   \password collector_app
   #   \password scheduler_app
   #   \password pipeline_app
   #   \password doclens_ops_ro
   ```

   Check: `sudo -u postgres psql -XAt -d doclens -c "SELECT rolname, rolpassword LIKE 'SCRAM%' FROM pg_authid WHERE rolname IN ('doclens_migrator','collector_app','scheduler_app','pipeline_app','doclens_ops_ro')"` shows five `t`. On an existing deployment: re-render and install `pg_hba.conf` (R1-5, R4-2), `sudo systemctl reload postgresql@17-main`, then run `ops-ro-grant.sql` (idempotent) and set the password.
4. Users `doclens-migrate` and `doclens-tunnel`:

   ```bash
   # VM3 ubuntu
   sudo useradd --system --no-create-home --shell /usr/sbin/nologin doclens-migrate
   sudo useradd --system --create-home --shell /usr/sbin/nologin doclens-tunnel
   sudo install -d -o doclens-tunnel -g doclens-tunnel -m 0700 /home/doclens-tunnel/.ssh
   sudo install -o doclens-tunnel -g doclens-tunnel -m 0600 doclens-tunnel.pub /home/doclens-tunnel/.ssh/authorized_keys
   sudo install -o root -g root -m 0644 "$R/deploy/aws/ssh/99-doclens-tunnel.conf" /etc/ssh/sshd_config.d/99-doclens-tunnel.conf
   sudo sshd -t && sudo systemctl reload ssh
   ```

   Check: `sudo sshd -T -C user=doclens-tunnel,host=pc,addr=203.0.113.1 | grep -E '^(allowtcpforwarding|permitopen|forcecommand|permittty|passwordauthentication|x11forwarding) '` shows `local`, `pipeline.doclens.internal:8080`, `/bin/false`, `no`, `no`, `no`; the R3-8 `user=ubuntu` check still shows `no` for all eight.
5. `migrate.env`, then migrations into the new release with pipeline and scheduler stopped (first deploy: nothing runs yet). Define `migrate` from [Migrate](#migrate) in this shell first.

   ```bash
   # VM3 ubuntu
   sudo install -o root -g root -m 0600 migrate.env /etc/doclens/migrate.env && rm migrate.env
   sudoedit /etc/doclens/migrate.env   # SPRING_DATASOURCE_PASSWORD
   migrate "$R" collector collector/db/migration
   migrate "$R" scheduler scheduler-server/src/main/resources/db/migration
   migrate "$R" pipeline  pipeline/src/main/resources/db/migration
   ```

   Check: each call returns 0 (`echo $?`) and logs `Successfully applied … migrations` (or `is up to date`); `sudo grep -c '=$' /etc/doclens/migrate.env` is `0`.
6. Switch `current`, `pipeline.env`, unit:

   ```bash
   # VM3 ubuntu
   sudo ln -s "$R" /opt/doclens/current.new && sudo mv -T /opt/doclens/current.new /opt/doclens/current
   sudo install -o root -g root -m 0600 pipeline.env /etc/doclens/pipeline.env && rm pipeline.env
   sudoedit /etc/doclens/pipeline.env   # password, both tokens' hashes, doclens-pipeline access key
   sudo install -o root -g root -m 0644 /opt/doclens/current/deploy/aws/systemd/doclens-pipeline.service /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemd-analyze verify /etc/systemd/system/doclens-pipeline.service
   sudo systemctl enable --now doclens-pipeline
   ```

   Check: `sudo grep -c '=$' /etc/doclens/pipeline.env` is `0`; hardened-unit check; `curl -fsS --cacert /etc/doclens/tls/ca.crt https://pipeline.doclens.internal:8080/actuator/health` returns `UP`; `sudo -u doclens-pipeline test -w "$(systemctl show -p WorkingDirectory --value doclens-pipeline)" && echo FAIL` prints nothing.
7. S3 reach with the pipeline key (AWS CLI only during tests) and the processing config hash:

   ```bash
   # VM3 ubuntu
   sudo snap install aws-cli --classic
   s3as /etc/doclens/pipeline.env head-bucket --bucket "$DOCLENS_S3_BUCKET"
   sudo journalctl -u doclens-pipeline | grep -o 'processing config sha256:[0-9a-f]*' | tail -1
   ```

   Check: `head-bucket` exits 0; write the `sha256:…` down for R6.

## R5. VM1 (VM1 ubuntu)

1. uv 0.13.5 (same as `collector/Dockerfile`), Python 3.13 under `/opt/doclens/python`, PostgreSQL client. The expected sha256 comes from the official release asset `uv-x86_64-unknown-linux-gnu.tar.gz.sha256` of uv 0.13.5 on GitHub (read 2026-12-01):

   ```bash
   # VM1 ubuntu
   U=uv-x86_64-unknown-linux-gnu
   curl -fLO https://github.com/astral-sh/uv/releases/download/0.13.5/$U.tar.gz
   echo "f68d291c75783122dad58ab77def0e13f3233f358731db5d6d7e8715603b928f  $U.tar.gz" | sha256sum -c -
   tar -xzf $U.tar.gz && sudo install -m 0755 $U/uv /usr/local/bin/uv && rm -r $U $U.tar.gz
   sudo env UV_PYTHON_INSTALL_DIR=/opt/doclens/python uv python install 3.13
   sudo apt install -y postgresql-common && sudo /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y
   sudo apt install -y postgresql-client-17
   ```

   Check: `sha256sum -c` prints `OK`; `uv --version` is `0.13.5`; `ls /opt/doclens/python`; `psql --version` is 17.
2. venv inside the new release (editable install kept, no source builds), then switch:

   ```bash
   # VM1 ubuntu
   (cd "$R/collector" && sudo env UV_PYTHON_INSTALL_DIR=/opt/doclens/python uv sync --locked --no-dev --no-build --compile-bytecode)
   sudo ln -s "$R" /opt/doclens/current.new && sudo mv -T /opt/doclens/current.new /opt/doclens/current
   ```

   Check: `sudo -u doclens-collector /opt/doclens/current/collector/.venv/bin/python -m collector --help` prints usage.
3. `collector.env` and units:

   ```bash
   # VM1 ubuntu
   sudo install -o root -g root -m 0600 collector.env /etc/doclens/collector.env && rm collector.env
   sudoedit /etc/doclens/collector.env   # DB URL with password, doclens-collector access key, scheduler token hash
   sudo install -o root -g root -m 0644 /opt/doclens/current/deploy/aws/systemd/doclens-collector-{api,worker}.service /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemd-analyze verify /etc/systemd/system/doclens-collector-{api,worker}.service
   sudo systemctl enable --now doclens-collector-api doclens-collector-worker
   ```

   Check: `sudo grep -c '=$' /etc/doclens/collector.env` is `0`; hardened-unit check for both units (the worker restarts after its first DB connection when something is wrong, so look 60 s after start, not right away); `curl -fsS --cacert /etc/doclens/tls/ca.crt https://collector.doclens.internal:8000/healthz` returns `{"status":"UP"}`.
4. Registry and request template, run as the service user:

   ```bash
   # VM1 ubuntu
   col() { sudo systemd-run --wait --pipe -p User=doclens-collector -p WorkingDirectory=/opt/doclens/current \
     -p EnvironmentFile=/etc/doclens/collector.env \
     -p NoNewPrivileges=yes -p ProtectSystem=strict -p ProtectHome=tmpfs -p PrivateTmp=yes \
     /opt/doclens/current/collector/.venv/bin/python -m collector "$@"; }
   col registry import /opt/doclens/current/collector/registry/spring-boot-4.1.2.json
   col registry probe <sourceId>
   col registry approve <sourceId> --by <name> --parser-profile <id@ver>
   col request <sourceId>... > ~/collection-request.json
   ```

   Check: `python3 -m json.tool ~/collection-request.json > /dev/null` succeeds. Copy it through the PC to VM2: `scp ubuntu@$VM1_STATIC_IP:collection-request.json ~/doclens-ops/ && scp ~/doclens-ops/collection-request.json ubuntu@$VM2_STATIC_IP:` (PC).
5. `sudo snap install aws-cli --classic` (only until R7 ends).

## R6. VM2 (VM2 ubuntu)

```bash
# VM2 ubuntu
sudo apt install -y openjdk-21-jre-headless && sudo apt-mark hold openjdk-21-jre-headless
sudo apt install -y postgresql-common && sudo /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y
sudo apt install -y postgresql-client-17
sudo ln -s "$R" /opt/doclens/current.new && sudo mv -T /opt/doclens/current.new /opt/doclens/current
sudo install -o root -g root -m 0644 collection-request.json /etc/doclens/collection-request.json && rm collection-request.json
sudo install -o root -g root -m 0600 scheduler.env /etc/doclens/scheduler.env && rm scheduler.env
sudoedit /etc/doclens/scheduler.env   # password, raw scheduler token, processing config hash from R4
sudo install -o root -g root -m 0644 /opt/doclens/current/deploy/aws/systemd/doclens-scheduler.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemd-analyze verify /etc/systemd/system/doclens-scheduler.service
sudo systemctl enable --now doclens-scheduler
```

Check: `apt-mark showhold`; `sudo grep -c '=$' /etc/doclens/scheduler.env` is `0`; hardened-unit check; `curl -fsS http://127.0.0.1:8081/actuator/health` returns `UP`; both TLS peers verify:

```bash
# VM2 ubuntu
for t in collector.doclens.internal:8000 pipeline.doclens.internal:8080; do
  openssl s_client -verify_return_error -CAfile /etc/doclens/tls/ca.crt -servername "${t%:*}" -connect "$t" </dev/null 2>&1 | grep 'Verify return code'
done   # 0 (ok) twice
```

## R7. Security checks (T-A1 to T-A6, T-A14)

Any mismatch: stop here, do not go to R8.

- **T-A1** (PC): `nmap -Pn -p 1-65535 $VM1_STATIC_IP $VM2_STATIC_IP $VM3_STATIC_IP` shows only `22/tcp open`; from another network (phone tethering) 22 is filtered too. Each VM: `ip -6 addr show scope global` prints nothing.
- **T-A2** (each VM ubuntu):

  ```bash
  for t in collector.doclens.internal:8000 scheduler.doclens.internal:8081 pipeline.doclens.internal:8080 \
           pg.doclens.internal:5432 $VM1_PRIVATE_IP:22 $VM2_PRIVATE_IP:22 $VM3_PRIVATE_IP:22; do
    nc -vz -w 3 "${t%:*}" "${t##*:}"; done
  ```

  Expected: VM1 reaches 8000 (itself) and 5432; VM2 reaches 8000, 8080 and 5432; VM3 reaches 8080 and 5432 (itself). `scheduler.doclens.internal:8081` is reachable from nowhere (loopback bind), and 22 of the other two VMs times out everywhere.
- **T-A3** (VM2 ubuntu): R6 `s_client` loop returns 0; `openssl s_client -starttls postgres -verify_return_error -CAfile /etc/doclens/tls/ca.crt -servername pg.doclens.internal -connect pg.doclens.internal:5432 </dev/null` verifies; `curl -s -o /dev/null -w '%{http_code}\n' http://pipeline.doclens.internal:8080/actuator/health` is `400`; `psql "host=pg.doclens.internal dbname=doclens user=scheduler_app sslmode=disable"` fails with `no pg_hba.conf entry`.
- **T-A4** (VM2 ubuntu; copy `~/doclens-ops/operator.header` to VM2 for this test only and delete it after):

  ```bash
  (umask 077; printf 'Authorization: Bearer %s\n' "$(sudo sed -n 's/^DOCLENS_SCHEDULER_TOKEN=//p' /etc/doclens/scheduler.env)" > ~/scheduler.header)
  c() { curl -s -o /dev/null -w '%{http_code}\n' --cacert /etc/doclens/tls/ca.crt "$@"; }
  P=https://pipeline.doclens.internal:8080/internal/v1; C=https://collector.doclens.internal:8000/internal/v1
  c "$P/publications/latest?project=spring-boot&exactVersion=4.1.2"                           # 401
  c -H @"$HOME/operator.header" -X POST -H 'Content-Type: application/json' -d '{}' "$P/processing-jobs"   # 403
  c -H @"$HOME/operator.header" "$C/collection-jobs/00000000-0000-0000-0000-000000000000"   # 401
  c -H @"$HOME/scheduler.header" "$C/collection-jobs/00000000-0000-0000-0000-000000000000"  # 404 (authorized)
  rm -f ~/scheduler.header ~/operator.header
  ```

- **T-A5** (VM1 with `/etc/doclens/collector.env`, VM3 with `/etc/doclens/pipeline.env`, PC with `--profile doclens-backup` and `doclens-mcp`): walk this matrix with `s3as` or `aws s3api --profile`. Test keys only under `raw/_conformance/<date>/`, `packs/_conformance/<date>/`, `backups/postgres/_conformance/`. Expected:

  | Key | `raw/` Put | `raw/` Get | `discovery/`, `manifests/` Get | `packs/` Put | `packs/` Get | `backups/` Put, Get | any Delete | missing key HEAD | other IP |
  |---|---|---|---|---|---|---|---|---|---|
  | collector | allow | allow | allow | deny | deny | deny | deny | 404 | deny (simulate) |
  | pipeline | deny | allow | allow | allow | allow | deny | deny | 404 | deny (simulate) |
  | backup | deny | deny | deny | deny | deny | allow | deny | 403 | n/a |
  | mcp | deny | deny | deny | deny | allow | deny | deny | 403 | n/a |

  Every PUT without `--if-none-match '*'` is denied, even in an allow cell. Example on VM1:

  ```bash
  B=$DOCLENS_S3_BUCKET; E=/etc/doclens/collector.env; k=raw/_conformance/$(date -u +%F)/t; echo x > /tmp/t
  s3as $E put-object --bucket "$B" --key "$k" --body /tmp/t --if-none-match '*' --checksum-algorithm SHA256   # ok
  s3as $E put-object --bucket "$B" --key "$k" --body /tmp/t --if-none-match '*'          # 412 PreconditionFailed
  s3as $E put-object --bucket "$B" --key "$k.2" --body /tmp/t                           # AccessDenied (DenyOverwrite)
  s3as $E get-object --bucket "$B" --key "$k" /tmp/t.out                                # ok
  s3as $E head-object --bucket "$B" --key "$k.none"                                     # 404
  s3as $E delete-object --bucket "$B" --key "$k"                                        # AccessDenied
  s3as $E put-object --bucket "$B" --key "packs/_conformance/$(date -u +%F)/t" --body /tmp/t --if-none-match '*'   # AccessDenied
  ( export AWS_ACCESS_KEY_ID="$(sudo sed -n 's/^DOCLENS_S3_ACCESS_KEY=//p' $E)" AWS_SECRET_ACCESS_KEY="$(sudo sed -n 's/^DOCLENS_S3_SECRET_KEY=//p' $E)" \
    AWS_DEFAULT_REGION=ap-northeast-2; aws --endpoint-url http://s3.ap-northeast-2.amazonaws.com s3api head-bucket --bucket "$B" )   # 403
  ```

  Other-IP denial without moving a VM key (PC, admin):

  ```bash
  ARN=$(aws iam get-user --profile "$AWS_ADMIN_PROFILE" --user-name doclens-collector --query User.Arn --output text)
  aws iam simulate-principal-policy --profile "$AWS_ADMIN_PROFILE" --policy-source-arn "$ARN" --action-names s3:GetObject \
    --resource-arns "arn:aws:s3:::$DOCLENS_S3_BUCKET/raw/x" \
    --context-entries "ContextKeyName=aws:SourceIp,ContextKeyValues=$OPERATOR_IP,ContextKeyType=ip" \
    --query 'EvaluationResults[].EvalDecision'   # implicitDeny
  ```

  Required: try `ListBucket` narrowed by `s3:prefix` once, and keep it only if every check passes.

  ```bash
  # PC (admin)
  X=~/doclens-ops/render
  jq '.Statement[0].Condition.StringLike = {"s3:prefix": ["raw/*", "discovery/*", "manifests/*"]}' $X/collector.json > $X/collector-prefix.json
  jq '.Statement[0].Condition.StringLike = {"s3:prefix": ["raw/*", "discovery/*", "manifests/*", "packs/*"]}' $X/pipeline.json > $X/pipeline-prefix.json
  for u in collector pipeline; do
    aws iam put-user-policy --profile "$AWS_ADMIN_PROFILE" --user-name doclens-$u --policy-name doclens-$u-s3 \
      --policy-document file://$X/$u-prefix.json
  done
  ```

  Then VM1 `s3as /etc/doclens/collector.env head-bucket --bucket "$B"` (exit 0) and `head-object --key "$k.none"` (404, not 403); VM3 the same with `/etc/doclens/pipeline.env` and a missing `packs/_conformance/…` key. All pass: keep the `-prefix` policies and record it. Any 403: put back `collector.json` and `pipeline.json` and record that unconditional `ListBucket` stays.
- **T-A6**: VM2 `psql "host=pg.doclens.internal dbname=doclens user=collector_app sslmode=verify-full sslrootcert=/etc/doclens/tls/ca.crt"` → `no pg_hba.conf entry`; as `scheduler_app`, `SELECT 1 FROM pipeline.builds` → permission denied; VM3 as `pipeline_app`: `CREATE TABLE pipeline.x(i int)` and `INSERT INTO pipeline.flyway_schema_history DEFAULT VALUES` → permission denied; VM1 as `doclens_migrator` → `no pg_hba.conf entry`; VM3 `psql "host=127.0.0.1 dbname=doclens user=pipeline_app sslmode=require"` → `no pg_hba.conf entry`. During a migrate run, another VM3 shell: `timeout 120 bash -c 'while :; do ps -o user:20= -C java; sleep 0.2; done' | sort -u` shows `doclens-migrate`. `sudo -u doclens-pipeline touch /opt/doclens/current/.env` and `sudo -u doclens-migrate touch "$R/.env"` both fail.
- **T-A14**: (1) the R4 and R5 health checks over TLS returned 200 (do not `cat` `/run/credentials/…` from the host shell). (2) all `Permission denied`: VM1 `sudo -u doclens-collector cat /etc/doclens/collector.env /etc/doclens/tls/collector.key`; VM3 `sudo -u doclens-pipeline cat /etc/doclens/migrate.env /etc/doclens/tls/pg.key`. (3) rotate the `scheduler` token once with R15-1, then health on all three. (4) each VM: `sudo bash /opt/doclens/current/deploy/aws/check-log-secrets.sh` prints `0`. It scans the whole journal (every unit, `systemd-run` commands, sudo, sshd) and `/var/log/postgresql/*.log` for `*PASSWORD`, `*SECRET_KEY`, `*TOKEN` values and the `COLLECTOR_DB_URL` password; access key IDs are not secret and are left out.

Afterwards: admin deletes every `_conformance/` object (`aws s3api delete-object --profile "$AWS_ADMIN_PROFILE" ...`), VM1 and VM3 run `sudo snap remove aws-cli`, and every VM runs `rm ~/doclens-local.env`.

## R8. First collect-now (VM2 ubuntu, then VM3)

```bash
# VM2 ubuntu
sudo systemd-run --wait --pipe \
  -p User=doclens-scheduler \
  -p WorkingDirectory=/opt/doclens/current \
  -p EnvironmentFile=/etc/doclens/scheduler.env \
  -p NoNewPrivileges=yes -p ProtectSystem=strict -p ProtectHome=tmpfs -p PrivateTmp=yes \
  /usr/bin/java -XX:+UseSerialGC -Xmx128m -XX:TieredStopAtLevel=1 \
    -jar /opt/doclens/current/scheduler-server.jar \
    --spring.profiles.active=command collect-now <label>
```

Check: the output has `{"result":"CREATED",…}` and exit code 0; keep the systemd-run resource summary for T-A10. After about 46 minutes:

```bash
# VM3 ubuntu
sudo -u postgres psql -X -d doclens \
  -c "SELECT run_id, state, last_error FROM scheduler.runs ORDER BY created_at DESC LIMIT 5" \
  -c "SELECT state, count(*) FROM collector.jobs GROUP BY state" \
  -c "SELECT status, publication_sequence FROM pipeline.builds"
```

Expected: run `DONE`, one job, one `SUCCEEDED` Build with publication 1, no `transport CONNECT`. Compare documents, chunks and Pack size with the Phase 1 measurement in the root README (89, 710, 8,216,576 B). Then one backup (§ Backup).

## R9. Restart convergence (T-A8)

After each step, VM3 `sudo -u postgres psql -XAt -d doclens -c "SELECT (SELECT count(*) FROM collector.jobs) || ' ' || (SELECT count(*) || ' ' || max(publication_sequence) FROM pipeline.builds)"` prints `<jobs> <builds> <max publication>` once the run is `DONE` again. Write the values down before step 1. Step 1 starts a new label, so it adds one collection job (a full fetch, about 36 minutes) and one Build with the next publication: after step 1 each value is one higher. Steps 2 to 4 change nothing.

1. VM2, right after a collect-now while `delivery_state = 'SENT'`: `sudo systemctl kill -s KILL doclens-scheduler`; it restarts by itself.
2. Same label again: `DUPLICATE_SLOT`.
3. Forced resends (the CI e2e steps), VM3, `RUN` = the run's `run_id`, waiting for `DONE` after each:

   ```bash
   # VM3 ubuntu: processing response lost, the fixed body goes to the pipeline again
   sudo -u postgres psql -X -d doclens -v ON_ERROR_STOP=1 -c "UPDATE scheduler.runs SET state = 'PROCESSING', delivery_state = 'PENDING', result = null, next_attempt_at = now(), lease_until = null WHERE run_id = '$RUN'"
   # collection response lost, the stored request goes to collector-api again and replays the same job
   sudo -u postgres psql -X -d doclens -v ON_ERROR_STOP=1 -c "UPDATE scheduler.runs SET state = 'COLLECTING', delivery_state = 'PENDING', ready_run_ref = null, process_request = null, result = null, next_attempt_at = now(), lease_until = null WHERE run_id = '$RUN'"
   ```

4. `sudo reboot` on all three (VM3 first). Check within 15 minutes of the last boot: `getent hosts pg.doclens.internal` still resolves on every VM, `systemctl list-units --state=activating,failed` empty, `systemctl show -p ActiveEnterTimestamp -p NRestarts <unit>` for each unit, VM3 `journalctl -u postgresql@17-main -b` without errors. Over 15 minutes: set `RestartMaxDelaySec=5min` and measure again.

## R10. Measurement (T-A10, during R8 and R9)

```bash
# VM3 ubuntu (use the unit under test on each VM)
while sleep 1; do echo "$(date +%T) $(grep MemAvailable /proc/meminfo) $(grep '^anon ' /sys/fs/cgroup/system.slice/doclens-pipeline.service/memory.stat)"; done | tee ~/mem.log
```

Also record `free -m` (swap), `memory.peak` of each unit, `VmHWM` of the pipeline after a Build, the Build time from the pipeline log, `df -h`, the Lightsail CPU and burst graphs, and OOM lines since the start:

```bash
{ journalctl -u doclens-pipeline --since "<start>"; journalctl -k --since "<start>"; } | grep -cE 'oom-kill|Out of memory|OutOfMemoryError'
```

Upgrade gates: VM3 to 4 GB if `anon` peak > 700 MiB, `MemAvailable` minimum < 500 MiB, swap used > 100 MiB, or any OOM; VM2 to 2 GB if `MemAvailable` minimum < 100 MiB during collect-now, swap > 200 MiB after a command, or any OOM (tune the JVM first).

## R11. Restore drill (T-A11, PC)

```bash
# PC
TS=<the backup's TS>; D=~/doclens-ops/backup
A="$D/drill-$TS-$(date -u +%Y%m%dT%H%M%SZ)"; mkdir "$A"   # this attempt's own directory
docker run -d --name doclens-drill --network none --tmpfs /var/lib/postgresql/data -e POSTGRES_HOST_AUTH_METHOD=trust pgvector/pgvector:0.8.7-pg17-trixie
until docker exec doclens-drill pg_isready -q -h 127.0.0.1 -U postgres; do sleep 1; done   # TCP: skips the init-time server
docker exec -i doclens-drill psql -X -v ON_ERROR_STOP=1 -U postgres < deploy/aws/postgres/bootstrap.sql
docker cp "$D/doclens-$TS.dump" doclens-drill:/tmp/doclens.dump
for s in collector scheduler pipeline; do
  docker exec doclens-drill pg_restore -U postgres -d doclens --no-owner --role=doclens_migrator --schema=$s /tmp/doclens.dump
  echo "$s exit $?"
done
docker exec -i doclens-drill psql -X -At -U postgres -d doclens < deploy/aws/drill-compare.sql > "$A/drill.txt"
ssh ubuntu@$VM3_STATIC_IP 'sudo -u postgres psql -X -At -d doclens -f /opt/doclens/current/deploy/aws/drill-compare.sql' > "$A/prod.txt"
diff "$A/prod.txt" "$A/drill.txt" && echo MATCH
docker rm -f doclens-drill
```

The drill needs no passwords: `trust` is safe because the container has no network. Each `pg_restore` must exit 0 (one "schema already exists" error is the only accepted failure). Check: `MATCH`, the highest publication equals `GET publications/latest` (R12), and the elapsed time is recorded (target under 4 hours). The drill must be compared with a fresh backup taken before any later collect-now. Every attempt starts from `docker run` in a new `$A`; never continue in a leftover container or compare files of an earlier attempt ([Out of supported scope](#out-of-supported-scope), K8 and K14).

## R12. MCP path (T-A9, PC)

```bash
# PC
cd ~/doclens-ops/mcp
ssh -N -L 127.0.0.1:18080:pipeline.doclens.internal:8080 -i ~/.ssh/doclens-tunnel doclens-tunnel@$VM3_STATIC_IP & TUN=$!
sleep 2
curl --cacert ~/doclens-ops/tls/ca.crt --resolve pipeline.doclens.internal:18080:127.0.0.1 \
  -H @"$HOME/doclens-ops/operator.header" \
  "https://pipeline.doclens.internal:18080/internal/v1/publications/latest?project=spring-boot&exactVersion=4.1.2" > manifest.json
aws s3api get-object --profile doclens-mcp --region ap-northeast-2 --bucket "$DOCLENS_S3_BUCKET" --key "$(jq -r .objectKey manifest.json)" pack.bin
shasum -a 256 pack.bin
aws s3api get-object --profile doclens-mcp --region ap-northeast-2 --bucket "$DOCLENS_S3_BUCKET" --key raw/x x   # AccessDenied
kill $TUN
# forwarding is denied for ubuntu and for any other target of doclens-tunnel
ssh -N -L 127.0.0.1:18081:pipeline.doclens.internal:8080 ubuntu@$VM3_STATIC_IP & U=$!
ssh -N -L 127.0.0.1:18082:collector.doclens.internal:8000 -i ~/.ssh/doclens-tunnel doclens-tunnel@$VM3_STATIC_IP & V=$!
sleep 2
curl -s --max-time 5 --cacert ~/doclens-ops/tls/ca.crt --resolve pipeline.doclens.internal:18081:127.0.0.1 \
  https://pipeline.doclens.internal:18081/actuator/health || echo "18081 refused (expected)"
curl -s --max-time 5 --cacert ~/doclens-ops/tls/ca.crt --resolve collector.doclens.internal:18082:127.0.0.1 \
  https://collector.doclens.internal:18082/healthz || echo "18082 refused (expected)"
kill $U $V; cd "$REPO"
```

Check: the sha256 equals the manifest `checksum`; both `refused (expected)` lines appear. Install the Pack as in the root README (`packs/<packId>/<buildId>/<sha256>.pack` under `DOCLENS_CACHE`), then delete `~/doclens-ops/mcp/*`. When T-A7 and T-A11 have passed, ask for the release decision.

Automatic update (server `v0.3.0` or later, or built from source): register the server with the S3 settings from the root README (`DOCLENS_S3_BUCKET`, `DOCLENS_S3_REGION=ap-northeast-2`, `DOCLENS_S3_PROFILE=doclens-mcp`, `DOCLENS_PACKS=spring-boot-4.1.2`) and restart the agent. Check: `get_status` reaches `READY` and `CURRENT`, and `installedBuilds[0].publicationSequence` equals the `publicationSequence` of `manifest.json` above. A second start downloads nothing. The manual install above stays the fallback when updates are off.

## MCP Pack rollback (PC)

For a published Pack that passes every check but answers badly (wrong content, broken parse). Each PC rolls back its own cache; nothing is deleted on the server side and there is no rollback publication.

1. Quit every agent session that runs the DocLens MCP server (the server is a STDIO child process of the agent).
2. Turn updates off: register the server again without `DOCLENS_S3_BUCKET`, `DOCLENS_S3_REGION`, `DOCLENS_S3_PROFILE` and `DOCLENS_S3_ENDPOINT` (`claude mcp remove doclens`, then `claude mcp add` with `DOCLENS_CACHE` and `DOCLENS_PACKS` only). Without this step the next start installs the bad publication again.
3. Move the bad Build out of the cache into a quarantine folder (moved, not deleted, so it stays as evidence):

   ```bash
   # PC
   P=spring-boot-4.1.2; B=<bad buildId>
   mkdir -p ~/doclens-ops/quarantine
   mv "$DOCLENS_CACHE/packs/$P/$B" ~/doclens-ops/quarantine/"$P-$B-$(date -u +%Y%m%dT%H%M%SZ)"
   ```

4. Start the agent. The server opens the newest remaining Build of the Pack.

Check: `get_status` is `READY` and no entry of `installedBuilds` has `buildId` `$B`; `search_docs` results cite another `buildId`. If no earlier Build is left in the cache, install an earlier Pack by hand (R12) before step 4.

Turn updates back on only after a publication newer than the bad one exists (`packs/<packId>/publications/<n+1>.json`). With updates on and no newer publication, the next start installs the bad Pack again.

## R13. Budget and monthly checks

- Seven days after creation (T-A12): Cost Explorer with charge type Credit excluded (or instance hours × price): Lightsail 5.2 to 7.0, S3 under 0.10.
- On the 1st of each month: cost with and without tax; `aws lightsail get-instances`, `get-instance-snapshots`, `get-static-ips` (no detached IPs, no leftover instance or snapshot); `openssl x509 -checkend 2592000 -noout -in <crt>` for each certificate; IAM last used per key; `df -h`; reboot required; `apt list --upgradable 2>/dev/null | grep -E 'postgresql|openjdk'`; `systemctl list-units --state=activating,failed` and `NRestarts`; newest `backups/` key.
- OpenJDK update, right before a collect-now: `sudo apt-mark unhold openjdk-21-jre-headless && sudo apt install --only-upgrade openjdk-21-jre-headless && sudo apt-mark hold openjdk-21-jre-headless`, restart the service, record `java -version`, then compare that collect-now's documents, chunks and Pack size with T-A7. Any difference: record it and hold further JDK updates until decided.

## R14. Stop paying (shutdown) and restore

Backup (§ Backup) and check its S3 object and checksum → delete the three instances → release the three static IPs → deactivate the `doclens-collector` and `doclens-pipeline` access keys. Keep S3, IAM and Budgets.

Resume from R2-3. A new VM3 gets a new private IP: update `VM3_PRIVATE_IP` in `local.env`, re-render `pg_hba.conf` and `vm.env` (R1-5), and fix `/etc/hosts` (and the cloud-init template, R3-4) on all three VMs; ufw rules only name the VM1 and VM2 addresses. Then restore on the new VM3 after R3, R4-1 to R4-4:

```bash
# PC
scp ~/doclens-ops/backup/doclens-$TS.dump ubuntu@$VM3_STATIC_IP:
# VM3 ubuntu
for s in collector scheduler pipeline; do
  sudo -u postgres pg_restore -d doclens --no-owner --role=doclens_migrator --schema=$s < ~/doclens-$TS.dump; echo "$s exit $?"
done
rm ~/doclens-$TS.dump
```

Then R4-5 (migrate validates and REVOKEs) and `maint check acl` ([Maintenance CLI](#maintenance-cli-vm3)). Before starting any service: compare the highest number under S3 `packs/<packId>/publications/` with `SELECT max(publication_sequence) FROM pipeline.builds` (lower in the database: stop and decide), and check `collector.host_states` and the budget rows before the first collect-now.

## R15. Rotation without downtime

Check health and the next call after each step.

1. Bearer token: add the new hash as a second entry for the same caller in `DOCLENS_CALLER_TOKENS` (VM1 `collector.env`, VM3 `pipeline.env`) → restart receivers → replace the token in `scheduler.env` → restart the scheduler → next call 200 → remove the old hash → restart receivers.
2. IAM key: create a second key → replace it in the env file → restart → `head-bucket` → deactivate the old key → delete it 7 days later.
3. PG password: `\password <role>` on VM3 → replace it in the env file → restart that service.
4. TLS leaf expiry: run [Leaf certificate](#leaf-certificate) with the key written to `/etc/doclens/tls/$n.key.new` (and `-key` pointing at it) → install the new `$n.crt` → `sudo mv /etc/doclens/tls/$n.key.new /etc/doclens/tls/$n.key` (for `pg`, `chgrp postgres` and `chmod 0640` first) → restart the service (PostgreSQL: `sudo systemctl reload postgresql@17-main`).
5. Leaf key leaked: new CA (R1-1) and all three leaves ([Leaf certificate](#leaf-certificate), new keys) → replace `ca.crt` and the leaves on all VMs → restart every service, reload PostgreSQL → T-A3.

## Backup

Right after a collect-now or requeue finishes (DONE or FAILED). No copy stays on the VM.

```bash
# PC
TS=$(date -u +%Y%m%dT%H%M%SZ); D=~/doclens-ops/backup
(umask 077; ssh ubuntu@$VM3_STATIC_IP 'sudo -u postgres pg_dump -Fc doclens' > "$D/doclens-$TS.dump")
docker run --rm --network none -v "$D":/b:ro postgres:17 pg_restore --list "/b/doclens-$TS.dump" > /dev/null
aws s3api put-object --profile doclens-backup --region ap-northeast-2 --bucket "$DOCLENS_S3_BUCKET" \
  --key "backups/postgres/$TS/doclens.dump" --body "$D/doclens-$TS.dump" --if-none-match '*' --checksum-algorithm SHA256
```

Check: `aws s3api head-object --profile doclens-backup --region ap-northeast-2 --bucket "$DOCLENS_S3_BUCKET" --key "backups/postgres/$TS/doclens.dump" --checksum-mode ENABLED --query ChecksumSHA256` equals `openssl dgst -sha256 -binary "$D/doclens-$TS.dump" | base64`. On 412 pick a new `TS`; never overwrite. Keep the two newest dumps locally.

## Upgrade and rollback

1. PC: artifacts for the new commit (R1-4) → copy → on each VM extract into `/opt/doclens/releases/<new>` (R3-5). VM1 runs the venv sync in the new release **before** switching; if it fails, stop, `current` is unchanged.
2. VM2: `sudo systemctl stop doclens-scheduler`.
3. VM3, once on a deployment built before R4-1 installed `postgresql-17-pgvector` (`dpkg -s postgresql-17-pgvector` fails): `sudo apt install -y postgresql-17-pgvector` while services run; after the pipeline stops, `sudo -u postgres psql -X -d doclens -c 'CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA pipeline'` (the `bootstrap.sql` line; `doclens_migrator` is not a superuser, so V004 cannot create it). No PostgreSQL restart. Check: `sudo -u postgres psql -XAt -d doclens -c "SELECT extversion, extnamespace::regnamespace FROM pg_extension WHERE extname = 'vector'"` shows a version and `pipeline`.
   VM3: `sudo systemctl stop doclens-pipeline` → `migrate` three times with the new release path (expand-only migrations) → switch `current` → `sudo systemctl start doclens-pipeline` → `curl --cacert /etc/doclens/tls/ca.crt https://pipeline.doclens.internal:8080/actuator/health`.
4. VM1: switch → `sudo systemctl restart doclens-collector-api doclens-collector-worker` → `/healthz`.
5. VM2: switch → `sudo systemctl start doclens-scheduler` → `curl http://127.0.0.1:8081/actuator/health` → R6 `s_client` loop. After the next collect-now: `SELECT last_error FROM scheduler.runs ORDER BY created_at DESC LIMIT 5` has no `transport CONNECT`.
6. Failure: switch `current` back to the old release and restart. Migrations are never rolled back; contract migrations ship only after no old jar remains. If step 7 changed the processing config hash, also put the **old** hash back in `DOCLENS_SCHEDULER_PROCESSING_CONFIG_HASH` in `/etc/doclens/scheduler.env` (`sudoedit`) and restart the scheduler; with only the jar rolled back, the pipeline rejects every processing request.
7. A changed processing config hash (a parser, profile or fixed legal text change): before the upgrade, start the new pipeline jar once locally and read the new hash from the `processing config` startup line; write the old and the new hash in the upgrade record. After the switch, check the new hash on VM3 with the R4 step 7 `journalctl` command, put it in `DOCLENS_SCHEDULER_PROCESSING_CONFIG_HASH` in `/etc/doclens/scheduler.env` (`sudoedit`), restart the scheduler. Until then the pipeline rejects each processing request with a `processingConfigHash` mismatch. The release that adds Pack source records (`sources`, `licenses`, `legalDigest`, `modifications`, `disclaimer` in `pack_meta`) changes the hash, so it needs this step. So did every release up to `1.3.0` that added a source version's pinned copies or a parser profile: the release with Spring Boot 3.5.16 and 4.0.9 and the enabled 3.x profile changes the embedding-off hash from `sha256:9345fa1a66f9b170517114de493f851cfac31b667f1e83fd90c0dbf95f697bd3` to `sha256:c29cf9e7a193fb3c0a82d29459a58a7ecef2e4af25ed9de5829630840decbf02`. The release with Spring Boot 4.0.10, 4.1.3 and 4.2.0 changes it from `sha256:c29cf9e7a193fb3c0a82d29459a58a7ecef2e4af25ed9de5829630840decbf02` to `sha256:d2d0b16abd986be261806fe265d15df15bd4ef59c982a4c8e791c82436d97e23`. Release `1.2.0`, with the Spring Framework profiles and the 7.1.0, 7.0.11, 6.2.19 and 5.3.39 copies and with Spring Boot 4.2.1, 4.1.4, 4.0.11, 3.5.15 and 3.5.14, changes it from `sha256:d2d0b16abd986be261806fe265d15df15bd4ef59c982a4c8e791c82436d97e23` to `sha256:97bc30cc089445609e4d602a50494368db08e8423d8e8da4840a2b40817138c4`. Release `1.3.0`, with the enabled Spring Boot 2.x profile, its 2.7.18 copy and the Spring Framework 7.1.1 and 7.0.12 copies, changes it from `sha256:97bc30cc089445609e4d602a50494368db08e8423d8e8da4840a2b40817138c4` to `sha256:a33a2f666ce1a034c0027042bf6d321448803a4fb0fa3f6c652f810edf683b88`. The next release takes the pinned copies out of the hash, which changes it from `sha256:a33a2f666ce1a034c0027042bf6d321448803a4fb0fa3f6c652f810edf683b88` to `sha256:846517b1a6acf994cff10702810deb477058c3bd1319cef323aa641d956beb5e`; from then on a release that only adds source versions keeps the hash and does not need this step.

Install changed units with `sudo install … /etc/systemd/system/`, then `sudo systemctl daemon-reload`, `sudo systemd-analyze verify` and the hardened-unit check.

## Migrate

Defined in the VM3 shell (`ubuntu`). Arguments: new release path, schema, migration folder inside the release. Requires `doclens-pipeline` and `doclens-scheduler` stopped; for a new collector migration, no collection may be running (a `lock_timeout` failure can simply be retried). `migrate.env` keeps a pool of 2: Flyway holds one connection and opens a second, so a pool of 1 fails after 30 s.

```bash
# $1 release path (/opt/doclens/releases/<sha12>), $2 schema, $3 migration folder inside the release
migrate() {
  local R=$1
  sudo systemd-run --wait --pipe \
    -p User=doclens-migrate \
    -p WorkingDirectory="$R" \
    -p EnvironmentFile=/etc/doclens/migrate.env \
    -p NoNewPrivileges=yes -p ProtectSystem=strict -p ProtectHome=tmpfs -p PrivateTmp=yes \
    /usr/bin/java -XX:+UseSerialGC -Xmx256m -Dspring.context.exit=onRefresh \
      -jar "$R/pipeline.jar" \
      --spring.main.web-application-type=none \
      "--spring.datasource.hikari.data-source-properties.options=-c lock_timeout=10s" \
      --spring.datasource.hikari.schema="$2" \
      --spring.flyway.schemas="$2" \
      --spring.flyway.default-schema="$2" \
      --spring.flyway.locations="filesystem:$R/$3" \
      --spring.flyway.create-schemas=false \
      --spring.flyway.validate-migration-naming=true || return 1
  want=$(ls "$R/$3" | sed -n 's/^V\([0-9]*\)__.*/\1/p' | sort -n | tail -1)
  got=$(sudo -u postgres psql -d doclens -Atc \
    "SELECT version FROM $2.flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")
  [ "$((10#$want))" -eq "$((10#$got))" ] || { echo "migrate $2: want $want, got $got"; return 1; }
  sudo -u postgres psql -d doclens -v ON_ERROR_STOP=1 \
    -c "REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON $2.flyway_schema_history FROM $2_app"
}
```

Always pass the new release, never `current`: before the switch, `current` still holds the old SQL and would report "up to date". A second run is idempotent ("Schema … is up to date", same version check, same REVOKE). Extract releases with `tar` on Linux only: a release folder with extra files such as macOS `._V001__…sql` fails `validate-migration-naming`.

## Maintenance CLI (VM3)

`maintenance-cli.jar` (spec: `maintenance-cli/README.md`) is part of the VM3 release (R1-4, R3-5) and runs as a one-shot like [Migrate](#migrate), connected as `doclens_ops_ro` (R4-3). Install its env file once (rendered in R1-5, copied in R3-2):

```bash
# VM3 ubuntu
sudo install -o root -g root -m 0600 ops.env /etc/doclens/ops.env && rm ops.env
sudoedit /etc/doclens/ops.env   # DOCLENS_DB_PASSWORD of doclens_ops_ro
```

Defined in the VM3 shell (`ubuntu`):

```bash
# VM3 ubuntu; arguments: the CLI command and options, for example: maint check acl
maint() {
  sudo systemd-run --wait --pipe \
    -p User=doclens-migrate \
    -p EnvironmentFile=/etc/doclens/ops.env \
    -p NoNewPrivileges=yes -p ProtectSystem=strict -p ProtectHome=tmpfs -p PrivateTmp=yes \
    /usr/bin/java -XX:+UseSerialGC -Xmx256m -Duser.timezone=UTC \
      -jar /opt/doclens/current/maintenance-cli.jar "$@"
}
```

- `maint check acl`: exit 0 and `"match": true` when every role has exactly the privileges of `bootstrap.sql`, `ops-ro-grant.sql` and the migrate REVOKE; exit 1 lists the mismatches.
- `maint status --days=7`: Builds, stage receipts, publications and collector runs of the last 7 days as JSON.
- `drill compare` needs the drill database or S3 next to the production database and has no VM path yet; R11 and R14 keep their SQL comparisons.

## Out of supported scope

The run-9 recovery protocol (fenced cutover with owner files, journals and prepared transactions, items K1 to K14 and C1) is not implemented. Recovery here is the simple structure above: restore, migrate, compare, then start. The situations below are either unsupported (stop the business and decide by hand) or guarded by a runbook rule.

| Item | Situation | Status | Guard |
|---|---|---|---|
| K1 | A post-restore check fails after the services were started | Unsupported, no automatic action | After a restore (R14), start services only after migrate, `maint check acl` and the publication comparison pass. A failure after start: stop every service, keep the database as it is, investigate |
| K2 | `migrate` stops between the Flyway commit and the history-table REVOKE | Supported by rerun | Run `migrate` again with the same release; it is idempotent and applies the REVOKE again. Then `maint check acl` is `"match": true` |
| K3 | The old VM3 or its volume comes back after a restore on a new VM3 | Unsupported, business stop | Before opening the restored database: stop the old instance and detach (or delete) its volume. R14 compares S3 publications with the database; a lower number in the database means a stale database: stop |
| K8 | A second restore attempt lands in an existing drill database | Unsupported | Every attempt starts a fresh drill container (R11). If `docker run` fails because `doclens-drill` exists, remove it (`docker rm -f doclens-drill`) and start the attempt from the beginning; never continue in a leftover container |
| K10 | Roles or grants differ from `bootstrap.sql` and `ops-ro-grant.sql` | Detected | `maint check acl` after every migrate and every restore |
| K14 | A second drill attempt reads an earlier attempt's output | Unsupported | Each R11 attempt writes into its own new directory `$A` and compares only files from it |
| K4, K5, K6, K7, K9, K11, K12, K13 | Value injection into a CLI observation, fence or owner-file repair, prepared-transaction order, `UNKNOWN_STOP`, evidence and document leftovers | Not applicable | No fence, owner file, journal, prepared transaction or such state exists |
| C1 (W11, W60, PW-1) | Retention deletion of Builds, Packs or S3 objects | Not applicable | Nothing deletes them (S3 Delete is denied, PostgreSQL triggers block DELETE). These rules are the start gate of the first retention deleter |
