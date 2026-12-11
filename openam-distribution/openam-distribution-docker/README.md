<!-- Portions Copyright 2026 3A Systems, LLC. -->

# How-to:
Build the Docker image with `Dockerfile` and `Dockerfile-entrypoint.sh` in the same directory.

    docker build . -t openidentityplatform/openam --build-arg VERSION=OPENAM_RELEASE

Run the image with a named volume for the OpenAM configuration. Reuse the same volume and hostname when replacing the container.

    docker run -h openam-01.domain.com -p 8080:8080 --name openam-01 \
        -v openam-data:/usr/openam/config openidentityplatform/openam

See [Persist OpenAM Docker container data](../../openam-documentation/openam-doc-source/src/main/asciidoc/how-to/how-to-persist-openam-docker-container-data-between-restarts.adoc) for bind mounts, custom configuration paths, and the OpenAM 14.6.4 workaround.

## Upgrade a persistent installation

Review the target licenses and back up the configuration and data before replacing the container. Start the new image with the same hostname and volume. When an installed configuration needs migration, the container runs the unattended upgrade tool with license acceptance and then starts OpenAM on the normal HTTP port. The tool has a one-hour timeout by default. Set `OPENAM_AUTO_UPGRADE_TIMEOUT` to a duration such as `2h` for installations that need longer.

For a shared configuration store, stop the other OpenAM nodes and run the migration on the chosen primary only. Set `OPENAM_AUTO_UPGRADE=false` on every peer before starting it with the target image. Follow the [primary-first upgrade procedure](../../openam-documentation/openam-doc-source/src/main/asciidoc/upgrade-guide/chap-upgrade-servers.adoc#upgrade-server) to verify replication and test each peer before restoring traffic.

To migrate manually, set `OPENAM_AUTO_UPGRADE=false` on the primary before starting it with the target image. Then use the Upgrade Wizard or run the upgrade tool on that node.

If the migration fails or is interrupted, the container stops and leaves `.docker-upgrade-pending` in the configuration volume. Follow the [upgrade guide](../../openam-documentation/openam-doc-source/src/main/asciidoc/upgrade-guide/chap-upgrade-servers.adoc) to inspect the logs and restore the pre-upgrade data before retrying.
