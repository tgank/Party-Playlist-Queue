#!/bin/sh
set -eu

: "${UPNEXT_JDBC_URL:?Set UPNEXT_JDBC_URL in the service runtime variables}"
: "${UPNEXT_DB_USER:?Set UPNEXT_DB_USER in the service runtime variables}"
: "${UPNEXT_DB_PASSWORD:?Set UPNEXT_DB_PASSWORD in the service runtime variables}"

if [ -n "${UPNEXT_DB_CA_PEM:-}" ]; then
    trust_dir=$(mktemp -d)
    printf '%s\n' "$UPNEXT_DB_CA_PEM" > "$trust_dir/mysql-ca.pem"
    keytool -importcert -noprompt -alias upnext-mysql-ca -file "$trust_dir/mysql-ca.pem" \
        -keystore "$trust_dir/mysql-ca.p12" -storetype PKCS12 -storepass changeit >/dev/null
    case "$UPNEXT_JDBC_URL" in
        *\?*) separator='&' ;;
        *) separator='?' ;;
    esac
    UPNEXT_JDBC_URL="${UPNEXT_JDBC_URL}${separator}sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:${trust_dir}/mysql-ca.p12&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit"
    export UPNEXT_JDBC_URL
fi

CATALINA_OPTS="${CATALINA_OPTS:-} -Dorg.apache.tomcat.util.digester.PROPERTY_SOURCE=org.apache.tomcat.util.digester.EnvironmentPropertySource -XX:MaxRAMPercentage=50.0"
export CATALINA_OPTS
exec "$CATALINA_HOME/bin/catalina.sh" run
