# Pristy Search Services ${project.version} Docker Image

FROM almalinux:9@sha256:02df05719ef287ebd0df0a1eedb9172a00bd70703aed7b25660e426b8e0d6047 AS unpack

ARG DIST_DIR=/opt/pristy-search-services
ARG SOLR_ZIP=${project.build.finalName}.zip

COPY "$SOLR_ZIP" /tmp/

RUN dnf -y --setopt=install_weak_deps=False --nodocs install unzip \
   && unzip -q "/tmp/$SOLR_ZIP" -d /opt/ \
   && mkdir -p $DIST_DIR/data $DIST_DIR/solr-defaults $DIST_DIR/keystore \
   && mv $DIST_DIR/solrhome/alfrescoModels $DIST_DIR/data/ \
   && cp $DIST_DIR/solrhome/solr.xml $DIST_DIR/solr-defaults/solr.xml \
   && cp -r $DIST_DIR/solrhome/templates $DIST_DIR/solr-defaults/templates \
   && mv $DIST_DIR/licenses /licenses \
   && echo '#Docker Setup' >> $DIST_DIR/solr.in.sh \
   && echo "SOLR_OPTS=\"\$SOLR_OPTS -Dsolr.data.dir.root=\$SOLR_DATA_DIR_ROOT -Dsolr.solr.model.dir=\$SOLR_SOLR_MODEL_DIR -Dsolr.allowPaths=\$DIST_DIR/solrhome,\$SOLR_BACKUP_DIR\"" >> $DIST_DIR/solr.in.sh \
   && echo '# Solr 9 ships ICU analysis (used by the Alfresco schema) in the analysis-extras module, not on the default classpath' >> $DIST_DIR/solr.in.sh \
   && echo 'SOLR_MODULES=analysis-extras' >> $DIST_DIR/solr.in.sh \
   && echo '# Solr 9 binds to 127.0.0.1 by default; bind to all interfaces so the container is reachable' >> $DIST_DIR/solr.in.sh \
   && echo 'SOLR_JETTY_HOST=0.0.0.0' >> $DIST_DIR/solr.in.sh \
   && echo '# Solr 9 enables the Java SecurityManager by default; the Alfresco plugins need unrestricted file/network access' >> $DIST_DIR/solr.in.sh \
   && echo 'SOLR_SECURITY_MANAGER_ENABLED=false' >> $DIST_DIR/solr.in.sh \
   && echo 'SOLR_MODE="${SOLR_MODE:-user-managed}"' >> $DIST_DIR/solr.in.sh

COPY --chmod=0755 solr-init-core.sh solr-healthcheck.sh $DIST_DIR/


FROM almalinux:9@sha256:02df05719ef287ebd0df0a1eedb9172a00bd70703aed7b25660e426b8e0d6047
LABEL org.opencontainers.image.title="Pristy Search Services"
LABEL org.opencontainers.image.description="Solr 9 search engine for Pristy ECM - community fork of Alfresco Search Services"
LABEL org.opencontainers.image.vendor="Jeci SARL"
LABEL org.opencontainers.image.licenses="LGPL-3.0-or-later"
LABEL org.opencontainers.image.source="https://gitlab.com/pristy-oss/pristy-search-services"

ENV DIST_DIR=/opt/pristy-search-services
ENV LANG=C.UTF-8
ENV JAVA_HOME=/etc/alternatives/jre

# Get values from ENV VARS or use default values if ENV VARS are not specified
ENV SOLR_DATA_DIR_ROOT=$DIST_DIR/data
ENV SOLR_SOLR_MODEL_DIR=$DIST_DIR/data/alfrescoModels
# Dedicated backup location, kept SEPARATE from the index data dir so a full or
# lost data volume does not take the backups with it. Mount a dedicated volume
# here at deploy time. Must be inside solr.allowPaths (set below) for the
# trackers-driven ReplicationHandler backup/restore to be allowed by Solr 9.
ENV SOLR_BACKUP_DIR=/backup/solr

ARG USERNAME=solr
ARG USERID=33007

RUN set -x \
   && useradd \
        -c "Solr" \
        -M \
        -s "/bin/bash" \
        -u "${USERID}" \
        "${USERNAME}" \
   && dnf -y update --security \
   && dnf -y --setopt=install_weak_deps=False --nodocs install java-21-openjdk-headless lsof ca-certificates procps-ng \
   && dnf clean all \
   && rm -rf /var/cache/dnf \
   && mkdir -p $SOLR_BACKUP_DIR \
   && chown ${USERNAME}:${USERNAME} $SOLR_BACKUP_DIR

COPY --from=unpack /licenses /licenses
COPY --from=unpack --chown=${USERID}:${USERID} $DIST_DIR $DIST_DIR

WORKDIR $DIST_DIR

VOLUME $DIST_DIR/data
VOLUME $DIST_DIR/solrhome
# Backup target - mount a DEDICATED volume (separate physical disk) here so
# index backups survive a lost or saturated data volume.
VOLUME $SOLR_BACKUP_DIR
# TLS / mTLS (secureComms=https). Solr's launcher reads these natively.
# Keystores are NOT baked into the image - mount them at runtime into this dir
# (bind mount in dev/compose, orchestrator secret in prod) and set at runtime:
#   SOLR_SSL_KEY_STORE=/opt/pristy-search-services/keystore/solr.p12
#   SOLR_SSL_KEY_STORE_PASSWORD=..., SOLR_SSL_KEY_STORE_TYPE=PKCS12
#   SOLR_SSL_TRUST_STORE=/opt/pristy-search-services/keystore/truststore.p12
#   SOLR_SSL_TRUST_STORE_PASSWORD=..., SOLR_SSL_TRUST_STORE_TYPE=PKCS12
#   SOLR_SSL_NEED_CLIENT_AUTH=true
VOLUME $DIST_DIR/keystore
# Only the non-secret store TYPE is defaulted here; paths/passwords come at runtime.
ENV SOLR_SSL_KEY_STORE_TYPE=PKCS12 \
    SOLR_SSL_TRUST_STORE_TYPE=PKCS12

# SOLR Service Port
EXPOSE 8983

USER ${USERNAME}

# "Up" says nothing about Solr: Jetty keeps serving when the CoreContainer fails to start.
HEALTHCHECK --interval=30s --timeout=10s --start-period=120s --retries=3 \
    CMD $DIST_DIR/solr-healthcheck.sh

CMD ["/opt/pristy-search-services/solr-init-core.sh"]
