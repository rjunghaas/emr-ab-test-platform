from pyspark.sql import SparkSession
import pyspark.sql.functions as f
from pyspark.sql.types import *
import os
import boto3
import gzip
import json

# ---------------------------------------------------------------------------
# Configuration — set these as environment variables before running.
# For local runs: export S3_BUCKET=my-bucket DB_URL=... etc.
# For EMR: set as Step environment variables or in the bootstrap script.
# ---------------------------------------------------------------------------
S3_BUCKET      = os.environ.get("S3_BUCKET", "snowplow-terraform-sample-bucket-1-rj")
DB_HOST        = os.environ.get("DB_HOST", "sp-pipeline-rds-20260526015631038600000002.coqi2bbokch1.us-west-1.rds.amazonaws.com")
DB_NAME        = os.environ.get("DB_NAME", "snowplow")  # matches Terraform pipeline_db_name default
DB_USERNAME    = os.environ.get("DB_USERNAME", "remote")
DB_PASSWORD    = os.environ.get("DB_PASSWORD", "")
DB_TABLE       = os.environ.get("DB_TABLE", "public.events")
DB_WRITE_MODE  = os.environ.get("DB_WRITE_MODE", "overwrite")  # overwrite | append

schema = StructType([
    StructField("user_id", StringType(), False),
    StructField("timestamp", StringType(), True),
    StructField("event_name", StringType(), True),
    StructField("os", StringType(), True),
    StructField("experiment_id", StringType(), True),
    StructField("variant_id", StringType(), True)]
)

db_url      = f"jdbc:postgresql://{DB_HOST}:5432/{DB_NAME}"
db_table    = DB_TABLE
db_username = DB_USERNAME
db_password = DB_PASSWORD
db_mode     = DB_WRITE_MODE

def write_to_db(df):
    df.write \
    .format("jdbc") \
    .option("url", db_url) \
    .option("dbtable", db_table) \
    .option("user", db_username) \
    .option("password", db_password) \
    .option("driver", "org.postgresql.Driver") \
    .mode(db_mode) \
    .save()

    print("write done!")

def read_file(obj, res_df, spark):
    # Snowplow enriched events are tab-separated (TSV), gzipped.
    # Field indices (0-based) confirmed by inspecting actual S3 output:
    #   1  = platform ("mob")
    #   3  = collector_tstamp
    #  17  = network_userid
    #  52  = contexts JSON  (contains client_session.userId, mobile_context.osType)
    #  58  = unstruct_event JSON (contains variant_id, experiment_id, event)
    with gzip.GzipFile(fileobj=obj.get()["Body"]) as gzipfile:
        content = gzipfile.read()

    text = str(content, 'UTF-8')
    rows = []

    for line in text.strip().split('\n'):
        if not line.strip():
            continue

        fields = line.split('\t')

        if len(fields) < 59:
            print(f"Skipping short line with {len(fields)} fields")
            continue

        timestamp = fields[3]   # collector_tstamp
        platform  = fields[1]   # "mob"

        # Default user_id to network_userid; upgrade to client_session userId if present
        user_id = fields[17] if len(fields) > 17 else ""

        # Parse contexts JSON to pull out userId and osType
        os_type = platform  # fallback
        contexts_raw = fields[52] if len(fields) > 52 else ""
        if contexts_raw:
            try:
                ctx_json = json.loads(contexts_raw)
                for ctx_item in ctx_json.get("data", []):
                    ctx_schema = ctx_item.get("schema", "")
                    data       = ctx_item.get("data", {})
                    if "client_session" in ctx_schema and data.get("userId"):
                        user_id = data["userId"]
                    if "mobile_context" in ctx_schema and data.get("osType"):
                        os_type = data["osType"]
            except (json.JSONDecodeError, KeyError, TypeError) as e:
                print(f"Could not parse contexts: {e}")

        # Parse unstruct_event JSON to pull out custom event fields
        variant_id    = ""
        experiment_id = ""
        event_name    = ""
        unstruct_raw  = fields[58] if len(fields) > 58 else ""
        if unstruct_raw:
            try:
                ue_json    = json.loads(unstruct_raw)
                event_data = ue_json.get("data", {}).get("data", {})
                variant_id    = str(event_data.get("variant_id", ""))
                experiment_id = str(event_data.get("experiment_id", ""))
                event_name    = str(event_data.get("event", ""))  # field key is "event", not "event_name"
            except (json.JSONDecodeError, KeyError, TypeError) as e:
                print(f"Could not parse unstruct_event: {e}")

        rows.append([user_id, timestamp, event_name, os_type, experiment_id, variant_id])

    if rows:
        myrdd  = spark.sparkContext.parallelize(rows)
        new_df = spark.createDataFrame(myrdd, schema)
        res_df = res_df.union(new_df)
    else:
        print(f"No rows parsed from object: {obj.key}")

    return res_df

def main():
    # Add code to instatiate Spark instance
    with SparkSession.builder \
            .appName("Event Reader") \
            .config("spark.driver.host", "127.0.0.1") \
            .config("spark.driver.bindAddress", "127.0.0.1") \
            .config("spark.ui.enabled", "false") \
            .getOrCreate() as spark:
        # Create an empty DataFrame to capture parsed data
        res_df = spark.createDataFrame([], schema)

        s3 = boto3.resource('s3')

        ## Bucket to use — set S3_BUCKET environment variable
        s3_dir = f's3://{S3_BUCKET}/'
        bucket = s3.Bucket(S3_BUCKET)

        ## List objects within a given prefix
        for obj in bucket.objects.filter(Delimiter='', Prefix='enriched/'):
            res_df = read_file(obj, res_df, spark)

        res_df.show()
        write_to_db(res_df)

if __name__ == "__main__":
    main()
