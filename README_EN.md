# SIMHub Reader Agent

[简体中文](README.md) · [Technical analysis (Chinese)](analysis.md) · [Test report (Chinese)](report.md)

An unofficial, experimental Java Agent that makes the active reader limit configurable in SIMHub NAS 1.1.4 and 1.1.5. It adjusts device selection when the JVM loads a class that matches a tested build and preserves the existing reader ordering and priority rules.

## Compatibility

- **SIMHub NAS.** The reader agent supports the verified target classes in 1.1.4 and 1.1.5.
- **Java:** OpenJDK 21.
- **Capacity:** `SIMHUB_MAX_READERS` accepts integers from 2 through 16 and defaults to 2. An invalid value or unexpected target class keeps the original limit.
- **Validation:** The automated tests exercise reader selection using synthetic IDs. The test report describes the Synology deployment feedback and remaining hardware verification.

## Install with Docker Compose

1. Download the Reader Agent JAR for your SIMHub NAS version. The 1.1.5 release also includes the Call Allowlist Agent. [1.1.5 downloads](https://github.com/jclime4p/simhub-nas-reader-agent/releases/tag/v1.1.0) · [1.1.4 Reader Agent](https://github.com/jclime4p/simhub-nas-reader-agent/releases/tag/v1.0.0)
2. On the Docker host, run `mkdir -p patches` in the directory containing your Compose file. Put the matching JAR in `patches/`.
3. The following example uses 1.1.4 on x86-64 Linux or Synology. For 1.1.5, use the corresponding image tag and Agent filename. `./data` and `./patches` are relative to the Compose file's project directory.

   **For an existing SIMHub deployment, keep the current `/data` mount and USB configuration.** Add `./patches:/patches:ro` and the two Agent environment variables to the existing service. If `SIMHUB_NAS_OPTS` already has a value, append the two JVM options to it. Back up your data and Compose configuration before editing.

   ```yaml
   services:
     simhub:
       image: ghcr.io/maow318/simhub-docker:1.1.4
       platform: linux/amd64
       pull_policy: missing
       restart: unless-stopped
       network_mode: host
       volumes:
         - ./data:/data
         - /dev/bus/usb:/dev/bus/usb
         - ./patches:/patches:ro
       device_cgroup_rules:
         - "c 189:* rmw"
       environment:
         TZ: "${TZ:-UTC}"
         SIMHUB_MAX_READERS: "4"
         SIMHUB_NAS_OPTS: >-
           --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
           -javaagent:/patches/simhub-reader-agent-1.1.4.jar
   ```

4. Recreate the service from the Compose directory or redeploy it in Synology Container Manager. If your existing service uses a different name, replace `simhub` in both commands.

   ```sh
   docker compose up -d --force-recreate simhub
   docker compose logs --no-log-prefix simhub 2>&1 | grep -F '[simhub-reader-agent]'
   ```

   For the example configuration, look for `Device selection capacity configured: 4`. Then check that the expected readers are active in SIMHub. The Agent reports when it skips a class with an unexpected hash.

## Roll back

Remove `SIMHUB_MAX_READERS` and this Agent's `-javaagent` and `--add-exports` options from `SIMHUB_NAS_OPTS`, keeping any options your deployment already used. Remove the `/patches` mount if it is no longer needed, then recreate the service.

## Build from source

Run `sh build.sh 1.1.5` with JDK 21 to generate `build/simhub-reader-agent-1.1.5.jar`. Pass `1.1.4` to build the corresponding package. The build uses the JDK's internal ASM API.

## Personal-number call allowlist

Build the separate experimental call allowlist agent with `sh build-call-allowlist.sh 1.1.5` or pass `1.1.4` for that release. For a private deployment, enter up to three complete mainland Chinese mobile numbers in `SIMHUB_CALL_ALLOWLIST`, separated by commas. The agent initializes session state in the mounted data volume. Calls can be made one at a time without a daily limit. Signed mode accepts the number bound to its credential. The integration has passed simulated call-control and native class-loading tests. Live calls and carrier billing durations remain unverified. [Setup and compatibility notes (Chinese)](analysis-call-allowlist.md#10-114-独立-agent-接入)

## Acknowledgments

Thanks to SIMHub author [maow318](https://github.com/maow318) for building and maintaining SIMHub NAS.
