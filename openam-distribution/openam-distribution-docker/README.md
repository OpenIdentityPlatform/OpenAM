<!-- Portions Copyright 2026 3A Systems, LLC. -->

# How-to:
Build the Docker image with `Dockerfile` and `Dockerfile-entrypoint.sh` in the same directory.

    docker build . -t openidentityplatform/openam --build-arg VERSION=OPENAM_RELEASE

Run the image with a named volume for the OpenAM configuration. Reuse the same volume and hostname when replacing the container.

    docker run -h openam-01.domain.com -p 8080:8080 --name openam-01 \
        -v openam-data:/usr/openam/config openidentityplatform/openam

See [Persist OpenAM Docker container data](../../openam-documentation/openam-doc-source/src/main/asciidoc/how-to/how-to-persist-openam-docker-container-data-between-restarts.adoc) for bind mounts, custom configuration paths, and the OpenAM 14.6.4 workaround.

## Upgrade a persistent installation

Review the target licenses and back up the configuration and data before replacing the container. Start the new image with the same hostname and volume. When an installed configuration needs migration, the container runs the unattended upgrade tool with license acceptance and then starts OpenAM in the selected HTTP or HTTPS mode. The tool has a one-hour timeout by default. Set `OPENAM_AUTO_UPGRADE_TIMEOUT` to a duration such as `2h` for installations that need longer.

For a shared configuration store, stop the other OpenAM nodes and run the migration on the chosen primary only. Set `OPENAM_AUTO_UPGRADE=false` on every peer before starting it with the target image. Follow the [primary-first upgrade procedure](../../openam-documentation/openam-doc-source/src/main/asciidoc/upgrade-guide/chap-upgrade-servers.adoc#upgrade-server) to verify replication and test each peer before restoring traffic.

To migrate manually, set `OPENAM_AUTO_UPGRADE=false` on the primary before starting it with the target image. Then use the Upgrade Wizard or run the upgrade tool on that node.

If the migration fails or is interrupted, the container stops and leaves `.docker-upgrade-pending` in the configuration volume. Follow the [upgrade guide](../../openam-documentation/openam-doc-source/src/main/asciidoc/upgrade-guide/chap-upgrade-servers.adoc) to inspect the logs and restore the pre-upgrade data before retrying.

## Start a node with a self-signed HTTPS certificate

The image includes a Tomcat configuration for direct HTTPS on port 8443. Build the image as shown above and set `image` to its tag. For a local test node, choose the FQDN clients will use and include it in the certificate's DNS subject alternative name (SAN).

```sh
image=openidentityplatform/openam
fqdn=openam-01.example.test
tls_dir=$(mktemp -d "${TMPDIR:-/tmp}/openam-tls.XXXXXX")

openssl req -x509 -newkey rsa:3072 -nodes -days 30 \
    -subj "/CN=$fqdn" -addext "subjectAltName=DNS:$fqdn" \
    -addext "basicConstraints=critical,CA:FALSE" -addext "extendedKeyUsage=serverAuth" \
    -keyout "$tls_dir/tls.key" -out "$tls_dir/tls.crt"
```

Install the files in a Docker volume with the private key readable by the `openam` user. Use a separate volume for the OpenAM configuration.

```sh
docker run --rm --user 0 \
    --mount "type=bind,source=$tls_dir,target=/tls-source,readonly" \
    --mount type=volume,source=openam-01-tls,target=/run/openam-tls \
    "$image" sh -ec '
        install -o openam -g root -m 0400 /tls-source/tls.key /run/openam-tls/tls.key
        install -m 0444 /tls-source/tls.crt /run/openam-tls/tls.crt
    '

docker run -d --name openam-01 --hostname "$fqdn" -p 127.0.0.1:8443:8443 \
    --mount type=volume,source=openam-01-tls,target=/run/openam-tls,readonly \
    --mount type=volume,source=openam-01-data,target=/usr/openam/config \
    "$image" openam-https.sh
```

The HTTPS configuration binds HTTP to container loopback for the health check. Startup fails if Tomcat cannot load the TLS files. After Tomcat starts, verify the certificate and hostname from the host.

```sh
curl --fail --show-error --silent --output /dev/null --write-out 'HTTP %{http_code}\n' \
    --cacert "$tls_dir/tls.crt" --resolve "$fqdn:8443:127.0.0.1" \
    "https://$fqdn:8443/openam/"
```

To configure the new instance in a browser, resolve the FQDN to `127.0.0.1`, trust the test certificate in the client, and open `https://openam-01.example.test:8443/openam/`. Select **Create Default Configuration** and follow the setup wizard. A redirect to the setup page is expected on a new node.

To use a CA-issued certificate, supply its PEM private key as `tls.key` and the leaf certificate followed by the intermediate certificates as `tls.crt`. Reuse the same configuration when mounting these files from a Kubernetes Secret. Tomcat checks for renewed certificates as the loaded certificate nears expiry. Restart the container when a replacement must take effect immediately.
