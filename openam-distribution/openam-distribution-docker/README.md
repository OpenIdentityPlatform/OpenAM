<!-- Portions Copyright 2026 3A Systems, LLC. -->

# How-to:
Build docker image:

    docker build . -t openidentityplatform/openam --build-arg VERSION=OPENAM_RELEASE

Run the image with a named volume for the OpenAM configuration. Reuse the same volume and hostname when replacing the container.

    docker run -h openam-01.domain.com -p 8080:8080 --name openam-01 \
        -v openam-data:/usr/openam/config openidentityplatform/openam

See [Persist OpenAM Docker container data](../../openam-documentation/openam-doc-source/src/main/asciidoc/how-to/how-to-persist-openam-docker-container-data-between-restarts.adoc) for bind mounts, custom configuration paths, and the OpenAM 14.6.4 workaround.
