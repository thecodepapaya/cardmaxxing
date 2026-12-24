# syntax=docker/dockerfile:1
# The files a VM needs to run the images of one commit: compose.yaml, the Makefile and
# deploy/ (Compose file, scripts, systemd units). No code runs from this image;
# deploy/scripts/deploy.sh pulls it and unpacks /bundle over the deploy directory, so the
# VM needs no git checkout. CD publishes it last, so `deploy:latest` always names a commit
# whose api and scraper images are already on GHCR.
# What can enter it is the allowlist in deploy/bundle.Dockerfile.dockerignore.
FROM scratch
ARG VCS_REF=unknown
ARG SOURCE_URL=
LABEL org.opencontainers.image.title="cardmaxxing-deploy" \
      org.opencontainers.image.description="Compose files and host scripts for the CardMaxxing server" \
      org.opencontainers.image.source="${SOURCE_URL}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.licenses="NOASSERTION"
COPY . /bundle/
