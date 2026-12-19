# SIMHub Reader Agent

[简体中文](README.md) · [Technical analysis (Chinese)](analysis.md) · [Test report (Chinese)](report.md)

An unofficial, experimental Java Agent that makes the active reader limit configurable in SIMHub NAS 1.1.4–1.1.7, 2.0.0 and 2.0.2. It adjusts device selection when the JVM loads a class that matches a tested build and preserves the existing reader ordering and priority rules.

## Compatibility

- **SIMHub NAS.** The reader agent supports the verified target classes in 1.1.4–1.1.7, 2.0.0 and 2.0.2.
- **Java:** OpenJDK 21.
- **Capacity:** `SIMHUB_MAX_READERS` accepts integers from 2 through 16 and defaults to 2. An invalid value or unexpected target class keeps the original limit.
- **Validation:** The automated tests exercise reader selection using synthetic IDs. The test report describes the Synology deployment feedback and remaining hardware verification.

## Install with Docker Compose

The verified amd64 builds of NAS 1.1.6 and Docker 1.1.7 use `simhub-reader-agent-1.1.5.jar`. Build their call allowlist agent with `sh build-call-allowlist.sh 1.1.6`.

1. Build the 2.0.2 agents from source as described below. When upgrading from 2.0.0, replace both JARs. The older agents leave the default reader limit and call policy in effect on 2.0.2. For 1.1.4 and 1.1.5, you can download the published Reader Agent. The 1.1.5 release also includes the Call Allowlist Agent. [1.1.5 downloads](https://github.com/jclime4p/simhub-nas-reader-agent/releases/tag/v1.1.0) · [1.1.4 Reader Agent](https://github.com/jclime4p/simhub-nas-reader-agent/releases/tag/v1.0.0)
2. On the Docker host, run `mkdir -p patches` in the directory containing your Compose file. Put the matching JAR in `patches/`.
3. The following example uses Docker 2.0.2 on x86-64 Linux or Synology. `./data` and `./patches` are relative to the Compose file's project directory. [Official SIMHub installation](https://simhubkit.com/docker.html)

   **For an existing SIMHub deployment, keep the current `/data` mount and USB configuration.** Add `./patches:/patches:ro` and the two Agent environment variables to the existing service. If `SIMHUB_NAS_OPTS` already has a value, append the two JVM options to it. Back up your data and Compose configuration before editing.

   ```yaml
   services:
     simhub:
       image: simhubkit/simhub:2.0.2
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
           -javaagent:/patches/simhub-reader-agent-2.0.2.jar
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

Run the following commands with JDK 21 to build both 2.0.2 JARs in `build/`. The build uses the JDK's internal ASM API.

```sh
sh build.sh 2.0.2
sh build-call-allowlist.sh 2.0.2
```

Pass `1.1.4`, `1.1.5` or `2.0.0` to build those versions. Pass `1.1.6` to build the call allowlist agent for 1.1.6 and 1.1.7.

## Personal-number call allowlist

To enable both agents, merge these settings into the existing service environment. Replace `+861XXXXXXXXXX` with your own number. When upgrading, replace the two older `-javaagent` entries and keep your reader limit, allowlist and other JVM options.

```yaml
environment:
  SIMHUB_MAX_READERS: "4"
  SIMHUB_NAS_OPTS: >-
    --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
    -javaagent:/patches/simhub-reader-agent-2.0.2.jar
    -javaagent:/patches/simhub-call-allowlist-agent-2.0.2.jar
  SIMHUB_CALL_ALLOWLIST: "+861XXXXXXXXXX"
```

For a private deployment, enter up to three complete mainland Chinese mobile numbers in `SIMHUB_CALL_ALLOWLIST`, separated by commas. The agent initializes session state in the mounted data volume. Calls can be made one at a time without a daily limit. Signed mode accepts the number bound to its credential.

After recreating the container, check for `Device selection capacity configured: 4` (with your configured limit) and `2.0.2 adapter initialized` in the logs. Simulated calls and JVM verification passed on 2.0.2. Live calls and carrier billing durations remain unverified. [2.0.2 test report (Chinese)](report.md#9-simhub-nas-202)

After a NAS upgrade, the agent can reuse a verified adapter when the NAS dial, VoWiFi, IMS and SIP classes match. The message `compatible 1.1.6 adapter initialized` identifies the verified adapter used. Unmatched fingerprints leave the original call policy active.

## Acknowledgments

Thanks to SIMHub author [maow318](https://github.com/maow318) for building and maintaining SIMHub NAS.
