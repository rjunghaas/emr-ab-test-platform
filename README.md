# A/B Testing and Analytics Platform

A demo full-stack application showing how to set up cheap, production-grade event tracking and A/B testing using open-source and low-cost cloud tools. Built to give entrepreneurs a working reference implementation they can copy and adapt.

The application itself is a baseball stats tool (VORP — Value Over Replacement Player calculator) that serves as a vehicle to demonstrate the platform. The real point is the infrastructure around it.

---

## What This Demonstrates

- **Event tracking** with [Snowplow](https://snowplow.io/) — an open-source analytics platform that gives you full ownership of your data
- **A/B testing** with [Firebase Remote Config](https://firebase.google.com/docs/remote-config) — assign users to experiment variants and fetch the variant flag in-app
- **Data pipeline** from mobile app → Snowplow collector → AWS Kinesis → S3 → EMR (PySpark) → PostgreSQL
- **Visualization** with [Apache Superset](https://superset.apache.org/) — a free, open-source BI tool connected to the analytics database
- **Payment processing** with Stripe (bonus demo of the full app flow)

### Architecture Overview

```
┌──────────────────────────────────────────────────────────────┐
│  Android App (Kotlin)                                        │
│                                                              │
│  1. On launch: fetch experiment_id + variant_id from        │
│     Firebase Remote Config  ───────────────────────────────►│ Firebase Console
│                                                              │  (set up variants here)
│  2. On user action: send Snowplow event with                │
│     experiment_id + variant_id as properties                │
│         │                                                    │
│  3. VORP query: call Go REST API                            │
└──────────────────────┬───────────────────────────────────────┘
                       │
           ┌───────────▼────────────┐
           │  Go REST API (:3308)   │  ◄── docker-compose
           │  + gRPC service        │
           │  + PostgreSQL          │  (player data, 571 MLB players)
           └────────────────────────┘

           ┌────────────────────────┐
           │  Snowplow Collector    │  ◄── Terraform (AWS)
           │  (ALB on AWS)          │
           └───────────┬────────────┘
                       │ HTTP POST
                       ▼
           ┌────────────────────────┐
           │  Kinesis Streams       │  raw → enricher → enriched
           └───────────┬────────────┘
                       │
                       ▼
           ┌────────────────────────┐
           │  S3 Bucket             │  enriched events (gzip TSV)
           └───────────┬────────────┘
                       │
                       ▼
           ┌────────────────────────┐
           │  EMR (PySpark job)     │  parses events, writes to RDS
           └───────────┬────────────┘
                       │
                       ▼
           ┌────────────────────────┐
           │  RDS PostgreSQL        │  analytics database
           └───────────┬────────────┘
                       │
                       ▼
           ┌────────────────────────┐
           │  Apache Superset       │  dashboard + charts
           │  (docker-compose)      │
           └────────────────────────┘
```

---

## Repository Structure

```
EMR A:B Test Platform/
├── .gitignore
├── README.md
├── analytics_db_init.sql          # Creates the public.events table in RDS
├── EMR_Test.py                    # PySpark ETL: S3 → PostgreSQL
├── emr.env.example                # EMR environment variable template
├── config.json                    # Spark/EMR bootstrap configuration
├── iglu-schema/                   # Custom Snowplow event schema
│   └── schemas/com.bignerdranch.android.baseball_kt/
│       └── test_custom_event/jsonschema/1-0-0
├── baseball_go_firebase/          # Go backend (REST API + gRPC service)
│   ├── .env.example               # Template — copy to .env and fill in
│   ├── .env                       # Real credentials (gitignored)
│   ├── docker-compose.yml         # Runs API + gRPC + Postgres + Superset
│   └── src/baseball_pg/
│       ├── api/vorpAPI.go         # REST API server (port 3308)
│       ├── calc/vorpService.go    # gRPC service (port 10000)
│       ├── proto/baseball.proto   # gRPC service definition
│       └── postgres_init.sql      # Baseball player DB schema + seed data
├── baseball_kt_firebase/          # Android app (Kotlin)
│   ├── local.properties.example   # Template — copy to local.properties
│   ├── local.properties           # Per-developer config (gitignored)
│   ├── build.gradle               # Root build config
│   └── app/
│       ├── build.gradle           # App dependencies + BuildConfig fields
│       ├── google-services.json   # Your Firebase config (gitignored)
│       └── src/main/java/com/bignerdranch/android/baseball_kt/
│           ├── BaseballFragment.kt   # Snowplow + Firebase integration
│           ├── BaseballFetchr.kt     # Retrofit API client
│           └── BaseballViewModel.kt
└── snowplow/quickstart-examples/terraform/aws/
    ├── iglu_server/default/
    │   ├── terraform.tfvars.example  # Template — copy to terraform.tfvars
    │   └── terraform.tfvars          # Real values (gitignored)
    └── pipeline/default/
        ├── terraform.tfvars.example  # Template — copy to terraform.tfvars
        └── terraform.tfvars          # Real values (gitignored)
```

---

## Prerequisites

Install these before starting:

| Tool | Purpose | Install |
|------|---------|---------|
| Docker Desktop | Run Go backend + Superset locally | [docs.docker.com](https://docs.docker.com/desktop/) |
| Android Studio | Run the Android app | [developer.android.com](https://developer.android.com/studio) |
| AWS CLI | Interact with AWS resources | `brew install awscli` |
| Terraform | Provision Snowplow infrastructure | `brew install terraform` |
| igluctl | Push schemas to Iglu server | [GitHub releases](https://github.com/snowplow/igluctl/releases) |
| Java | Required for local PySpark | `brew install --cask temurin` (Java 17 LTS) |
| miniforge / miniconda | Python environment for PySpark | [conda-forge.org](https://conda-forge.org/miniforge/) |

---

## Step 1: Run the Go Backend + Superset

The backend is four Docker containers:

| Container | Purpose | Port |
|-----------|---------|------|
| `baseball_db` | PostgreSQL — 571 MLB players | 5432 |
| `vorp_service` | gRPC service — VORP calculation | 10000 (internal) |
| `baseball_api` | REST API | 3308 |
| `superset` | Apache Superset BI dashboard | 8088 |

### Configure your secrets

```bash
cd baseball_go_firebase
cp .env.example .env
```

Edit `.env` and fill in:
- `DB_PASSWORD` — choose any password; must match `DB_URL`
- `DB_URL` — update the password in the connection string to match `DB_PASSWORD`
- `STRIPE_SECRET_KEY` — get from [dashboard.stripe.com/apikeys](https://dashboard.stripe.com/apikeys) (use the test key for demos)
- `SUPERSET_SECRET_KEY` — generate with: `python3 -c "import secrets; print(secrets.token_hex(32))"`

### Start the containers

```bash
docker-compose up -d
```

Verify the API is running:
```bash
curl http://localhost:3308/search/trout
# Expected: {"Name":"Mike Trout","Id":15429}
```

Superset will be available at [http://localhost:8088](http://localhost:8088) (login: `admin` / `admin`).

**REST API endpoints:**
- `GET /search/{playerName}` — fuzzy search for a player by name
- `GET /scrape/{startDate}/{endDate}/{playerID}` — calculate VORP  
  Date format: `MM%2FDD%2FYYYY` (URL-encoded slashes)
- `POST /create-payment-intent/` — create a Stripe PaymentIntent

---

## Step 2: Configure the Android App

### Set your backend URL and collector URL

```bash
cd baseball_kt_firebase
cp local.properties.example local.properties
```

Edit `local.properties`:

```properties
# IP of the machine running docker-compose
# On physical device: use your LAN IP (not localhost — that refers to the phone)
# On emulator: 10.0.2.2 maps to the host machine
API_BASE_URL=http://192.168.1.100:3308/

# DNS name of Snowplow collector ALB (output by Terraform in Step 4)
SNOWPLOW_COLLECTOR_URL=http://sp-collector-lb-xxxxxxxxxx.us-west-1.elb.amazonaws.com
```

These values are injected at build time as `BuildConfig.API_BASE_URL` and `BuildConfig.SNOWPLOW_COLLECTOR_URL`. The defaults (if `local.properties` is missing) are `10.0.2.2:3308` (emulator) and `http://localhost` — so the app builds without configuration, but Snowplow events won't reach AWS until you set the real collector URL.

### Set up your Firebase project

The `google-services.json` in this repo is gitignored — you need your own Firebase project:

1. Go to [console.firebase.google.com](https://console.firebase.google.com)
2. Create a new project
3. Add an Android app with package name `com.bignerdranch.android.baseball_kt`
4. Download `google-services.json` and place it at `baseball_kt_firebase/app/google-services.json`

### Open in Android Studio and run

1. Open Android Studio → **Open** → select the `baseball_kt_firebase/` folder
2. Let Gradle sync complete
3. Run on an emulator or connected device (minSdkVersion 26 / Android 8.0+)

---

## Step 3: Set Up Firebase A/B Testing

### Configure Remote Config

Firebase Remote Config pushes `experiment_id` and `variant_id` to each device. These values get attached to every Snowplow event, letting you split your analytics data by variant.

1. Firebase Console → **Remote Config** → **Create configuration**
2. Add these parameters:

| Parameter | Default value | Description |
|-----------|--------------|-------------|
| `donateText` | `Please donate` | UI text that changes by variant |
| `experiment_id` | `first_ab_test` | Identifies which experiment is running |
| `variant_id` | `baseline` | Which variant the user is in |

3. Publish the configuration

### Create an A/B test

1. Firebase Console → **A/B Testing** → **Create experiment** → **Remote Config**
2. Set **Targeting** (OS, user property, etc.)
3. Set **Goal** — use any Firebase Analytics event; actual outcome tracking happens in Snowplow
4. Set **Variants**:
   - Baseline (50%): `experiment_id = first_ab_test`, `variant_id = baseline`
   - Variant A (50%): `experiment_id = first_ab_test`, `variant_id = test`
5. Click **Start experiment** to activate (Draft state does not serve variants)

### Test a specific variant on your device

1. The app logs its installation auth token to Logcat on startup — filter for `Installations` tag and copy the token
2. Firebase Console → **A/B Testing** → your experiment → **Manage test devices**
3. Paste the token and assign your device to a specific variant

### How A/B data flows

```
App launch
  → Firebase Remote Config fetch
  → experiment_id = "first_ab_test", variant_id = "baseline" (or "test")

User taps Submit
  → Snowplow event fires:
      { "event": "Vorp_submit",
        "experiment_id": "first_ab_test",
        "variant_id": "baseline" }
  → Event lands in your analytics database
  → Query Superset to compare any metric by variant
```

---

## Step 4: Set Up Snowplow Infrastructure on AWS

This provisions the event collection pipeline on AWS. Estimated cost: **$3–8/month** for a demo workload (see cost notes at the bottom).

### Install CLI tools

```bash
# Authenticate AWS CLI
aws configure

# Terraform
brew install terraform

# igluctl — download the jar from:
# https://github.com/snowplow/igluctl/releases
# Add to your PATH
```

### Step 4a: Iglu Schema Registry

Iglu validates your custom event schemas before they enter the pipeline. Set it up first.

```bash
cd snowplow/quickstart-examples/terraform/aws/iglu_server/default
cp terraform.tfvars.example terraform.tfvars
```

Edit `terraform.tfvars` — fill in your AWS VPC ID, subnet IDs, public IP, SSH public key, and choose a database password and Iglu UUID.

```bash
terraform init
terraform plan
terraform apply
```

After a few minutes, Terraform outputs `iglu_server_dns_name`. Save this value.

### Step 4b: Register the custom event schema

The Android app sends events conforming to the schema at `iglu:com.bignerdranch.android.baseball_kt/test_custom_event/jsonschema/1-0-0`. This schema file is already in this repo at:

```
iglu-schema/schemas/com.bignerdranch.android.baseball_kt/test_custom_event/jsonschema/1-0-0
```

Push it (and the base Iglu Central schemas) to your registry:

```bash
# Clone the base schemas that Snowplow itself needs
git clone https://github.com/snowplow/iglu-central

# Push base schemas
igluctl static push --public \
  iglu-central/schemas \
  http://<iglu_server_dns_name> \
  <your-iglu-uuid>

# Push your custom schema
igluctl static push --public \
  iglu-schema/schemas \
  http://<iglu_server_dns_name> \
  <your-iglu-uuid>
```

### Step 4c: Pipeline (Kinesis + Collector + S3 + RDS)

```bash
cd snowplow/quickstart-examples/terraform/aws/pipeline/default
cp terraform.tfvars.example terraform.tfvars
```

Edit `terraform.tfvars` — fill in your VPC/subnets, IP, SSH key, the `iglu_server_dns_name` and UUID from Step 4a, choose an S3 bucket name, and set RDS credentials.

```bash
terraform init
terraform plan
terraform apply
```

Terraform outputs:
- **`collector_dns_name`** — the ALB URL; paste this into `SNOWPLOW_COLLECTOR_URL` in `local.properties`
- **`db_address`** — the RDS endpoint; use this in Step 5

### Step 4d: Create the analytics table in RDS

Before running the PySpark job, create the `events` table in your RDS database:

```bash
psql -h <db_address> -U snowplow -d snowplow -f analytics_db_init.sql
```

---

## Step 5: Run the PySpark ETL Job

The PySpark job reads enriched Snowplow events from S3, parses out the fields you care about, and writes them to the RDS PostgreSQL analytics database.

### Step 5a: Set up environment

```bash
cp emr.env.example emr.env
```

Edit `emr.env` with the S3 bucket name and RDS endpoint from your Terraform outputs.

### Step 5b: Set up local Python environment

```bash
conda create -n pyspark_conda_env -c conda-forge boto3 pyarrow pyspark
conda activate pyspark_conda_env

mkdir -p driver
curl -o ./driver/postgresql-42.2.23.jar \
  https://jdbc.postgresql.org/download/postgresql-42.2.23.jar
```

### Step 5c: Run locally

```bash
conda activate pyspark_conda_env

# --- Java: must be Java 17. macOS may default to Java 8 if multiple JDKs are installed.
export JAVA_HOME=$(/usr/libexec/java_home -v 17)

# --- Spark: unset vars that cause Homebrew Spark to override the conda env's Spark.
# If you have Homebrew Spark installed, these env vars will point spark-submit at the
# wrong pyspark and cause "ModuleNotFoundError: typing.io" or a Java version mismatch.
unset SPARK_HOME
unset PYTHONPATH
unset PYSPARK_DRIVER_PYTHON      # only needed if you previously configured PySpark+Jupyter
unset PYSPARK_DRIVER_PYTHON_OPTS # same — Jupyter notebook integration interferes here

export PYSPARK_PYTHON=python3

# --- DB credentials: use single quotes to prevent shell from interpreting special
# characters (e.g. ! triggers bash/zsh history expansion inside double quotes).
export DB_USERNAME='snowplow'
export DB_PASSWORD='<your pipeline_db_password from terraform.tfvars>'

# --- Run: use the full path to the conda env's spark-submit to be safe.
/path/to/miniforge3/envs/pyspark_conda_env/bin/spark-submit \
  --jars "$(pwd)/driver/postgresql-42.2.23.jar" \
  --driver-class-path "$(pwd)/driver/postgresql-42.2.23.jar" \
  EMR_Test.py
```

> **Tip — verify your spark-submit before running:**
> ```bash
> which spark-submit   # should be under miniforge3/envs/pyspark_conda_env/bin/, not /opt/homebrew/
> java -version        # should say 17.x.x
> echo $DB_PASSWORD    # should print your password exactly — if blank, re-export with single quotes
> ```

> **Common errors on macOS with Homebrew:**
> - `ModuleNotFoundError: typing.io` — `SPARK_HOME` or `PYTHONPATH` is pointing at Homebrew Spark 3.4.x. Run `unset SPARK_HOME && unset PYTHONPATH`.
> - `Cannot run program "jupyter"` — `PYSPARK_DRIVER_PYTHON` is still set from a Jupyter session. Run `unset PYSPARK_DRIVER_PYTHON`.
> - `UnsupportedClassVersionError: class file version 61.0` — Java 8 is active instead of Java 17. Run `export JAVA_HOME=$(/usr/libexec/java_home -v 17)`.
> - `password authentication failed` — password contains `!` or other special chars. Re-export using single quotes.

### Step 5d: Run on EMR

Once local testing works:

1. Upload `EMR_Test.py` to your S3 bucket
2. Create an EMR cluster in the AWS console:
   - Under **Software configuration**, add the bootstrap config from `config.json` to set `spark.driver.extraClassPath` and `spark.executor.extraClassPath`
   - Add a bootstrap action to install `boto3`: `conda install boto3`
   - Add a bootstrap action to download the JDBC driver to all nodes
3. Add the EMR master and core security groups to the RDS security group's inbound rules
4. Add a **Step**: Spark application → point to `EMR_Test.py` in S3 → set the environment variables from `emr.env`

**What the job parses from each Snowplow enriched event (TSV format, 0-indexed):**

| Field | Source in TSV |
|-------|--------------|
| `user_id` | `client_session.userId` from contexts JSON (col 52); falls back to `network_userid` (col 17) |
| `timestamp` | Column 3 (`collector_tstamp`) |
| `event_name` | `data.data.event` inside `unstruct_event` JSON (col 58) |
| `os` | `mobile_context.osType` from contexts JSON (col 52); falls back to platform field (col 1) |
| `experiment_id` | `data.data.experiment_id` inside `unstruct_event` JSON (col 58) |
| `variant_id` | `data.data.variant_id` inside `unstruct_event` JSON (col 58) |

---

## Step 6: Visualize in Superset

Superset is already running in docker-compose on [http://localhost:8088](http://localhost:8088) (login: `admin` / `admin`).

### Connect to the analytics database

1. **Settings** → **Database Connections** → **+ Database**
2. Select **PostgreSQL**
3. Switch to the **SQLAlchemy URI** tab and enter:

```
postgresql+psycopg2://snowplow:<your_password>@<db_address>:5432/snowplow
```

> **Note:** The form-based connection dialog may show "Could not load database driver" even with valid credentials. Using the SQLAlchemy URI tab directly bypasses this. The `psycopg2-binary` driver is installed automatically when the Superset container starts (see `docker-compose.yml`).

### Create charts

1. **Datasets** → **+ Dataset** → select the `public.events` table
2. **Charts** → **+ Chart**

Useful starter charts:

| Chart | Type | Config |
|-------|------|--------|
| Events over time | Time-series bar | x: `timestamp`, y: COUNT |
| A/B split | Bar | GROUP BY `variant_id`, COUNT |
| OS breakdown | Pie | GROUP BY `os` |
| Experiment funnel | Table | FILTER by `experiment_id`, GROUP BY `variant_id` |

---

## How the A/B Test Data Flows End-to-End

1. **App launch** — Firebase Remote Config assigns the device to a variant and returns `experiment_id` + `variant_id`
2. **User action** — the app fires a Snowplow `SelfDescribing` event with those values attached
3. **Collection** — the event hits the Snowplow collector ALB (HTTP POST), is validated against the Iglu schema, and published to Kinesis raw stream
4. **Enrichment** — the Snowplow enricher adds device/session context, publishes to Kinesis enriched stream, and writes gzip TSV files to S3
5. **ETL** — the PySpark job reads S3 files, parses the six fields, and writes rows to RDS
6. **Analysis** — Superset queries `public.events`; filter by `experiment_id`, compare any metric across `variant_id = control` vs `treatment`

---

## Adapting This for Your Own App

This demo uses baseball stats as a vehicle to show the platform. To adapt it:

**Replace the Android app logic** — `BaseballFragment.kt` is where the business logic lives. Swap in your own UI. The Snowplow and Firebase blocks are the same; just change event names and properties to match your use case.

**Change experiment parameters** — update the Remote Config parameter names in Firebase Console and in the app's defaults HashMap in `BaseballFragment.kt`.

**Replace the event schema** — update `iglu-schema/schemas/com.bignerdranch.android.baseball_kt/test_custom_event/jsonschema/1-0-0` with your own properties. Use a new version (`1-0-1`) if modifying an existing schema, or a new vendor/name for a new event type.

---

## Estimated AWS Costs

| Resource | Type | Cost |
|----------|------|------|
| Snowplow collector | EC2 t3.micro | ~$8/month |
| Kinesis (1 shard) | Kinesis Data Streams | ~$11/month |
| S3 (minimal data) | S3 Standard | < $1/month |
| RDS (analytics DB) | db.t3.micro | ~$15/month |
| Iglu server | EC2 t3.micro | ~$8/month |
| EMR (on-demand, run when needed) | t3.xlarge | ~$0.23/hr |
| **Total (always-on)** | | ~$43/month |

**To minimize cost between demos**: run `terraform destroy` on the pipeline when not in use. S3 data persists, so you can re-provision and re-run the ETL job when needed. The whole stack takes about 10 minutes to tear down and re-provision.

---

## Shutting Down and Destroying AWS Resources

Run this sequence to stop everything and avoid ongoing AWS charges.

### Step 1: Empty the S3 bucket

Terraform cannot delete a non-empty bucket. Do this first:

```bash
aws s3 rm s3://<your-s3-bucket-name> --recursive
```

### Step 2: Destroy the pipeline (Kinesis, collector, enricher, S3 loader, RDS)

```bash
cd snowplow/quickstart-examples/terraform/aws/pipeline/default
terraform destroy
```

### Step 3: Destroy the Iglu server

```bash
cd snowplow/quickstart-examples/terraform/aws/iglu_server/default
terraform destroy
```

> **If RDS destroy fails** with a snapshot conflict, wait 60 seconds and re-run `terraform destroy` — automated snapshots need time to clear before the subnet group can be deleted.

### Step 4: Stop the Docker stack

```bash
cd baseball_go_firebase
docker-compose down -v    # -v removes named volumes (including Superset state)
```

### Step 5: Verify all AWS resources are gone

```bash
# EC2 instances
aws ec2 describe-instances --region us-west-1 \
  --filters "Name=instance-state-name,Values=running,pending,stopping" \
  --query "Reservations[].Instances[].[InstanceId,Tags[?Key=='Name'].Value|[0]]" \
  --output table

# RDS instances
aws rds describe-db-instances --region us-west-1 \
  --query "DBInstances[].[DBInstanceIdentifier,DBInstanceStatus]" \
  --output table

# Load balancers
aws elbv2 describe-load-balancers --region us-west-1 \
  --query "LoadBalancers[].[LoadBalancerName,State.Code]" \
  --output table

# Kinesis streams
aws kinesis list-streams --region us-west-1
```

All queries should return empty results.

---

## Known Limitations

- **SQL injection** — the player search in `vorpAPI.go` constructs a query with string concatenation. Fine for a demo with read-only data; use parameterized queries before exposing to untrusted input.
- **HTTP only** — no TLS. Traffic between the app and Go backend, and between the app and Snowplow collector, is unencrypted. Add a certificate if handling real user data.
- **Snowplow event parsing uses fixed column indices** — `EMR_Test.py` splits enriched TSV rows by tab and accesses columns by index (confirmed against actual pipeline output). The custom event fields (`variant_id`, `experiment_id`, `event_name`) are extracted by parsing the `unstruct_event` JSON at column 58, which is more robust than positional parsing. If a future Snowplow enricher version changes the TSV layout, update the index constants at the top of `read_file`. A fully schema-driven alternative is the [Snowplow Analytics SDK for Python](https://github.com/snowplow/snowplow-python-analytics-sdk).
- **Firebase Remote Config fetch interval** — set to 0 seconds in the app for demo convenience. Change to `3600` (1 hour) in production or Firebase will throttle the app.
- **Snowplow Android SDK pinned at `3.+`** — the app uses the v3 `createTracker` API. Snowplow rewrote this API in v6 with a `NetworkConfiguration` builder pattern, which is a breaking change. Upgrading to v6 requires updating the tracker initialization in `BaseballFragment.kt`.
- **Superset first-start takes ~60 seconds** — the `fab create-admin` and `superset init` commands run on every container start but are idempotent after the first run. Wait for the "Running on http://0.0.0.0:8088" log line before opening the browser.
