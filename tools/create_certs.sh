#!/usr/bin/env bash
# Re-creates the self-signed certificates and keystores used by this library and its tests.
set -euo pipefail

cd "$(dirname "$0")"

# create_certs <target path without extension> <keystore password>
create_certs() {
  local target="$1" password="$2"

  openssl req -new -x509 -sha256 -newkey rsa:2048 -nodes -days 3650 -config req.cnf \
    -keyout "$target.key" -out "$target.crt"

  openssl pkcs12 -export -in "$target.crt" -inkey "$target.key" -out "$target.p12" -passout "pass:$password" \
    -keypbe AES-256-CBC -certpbe AES-256-CBC -macalg sha256

  # JKS is only kept for backward compatibility
  rm -f "$target.jks"
  keytool -importkeystore -noprompt \
    -srckeystore "$target.p12" -srcstoretype PKCS12 -srcstorepass "$password" \
    -destkeystore "$target.jks" -deststoretype JKS -deststorepass "$password"

  # the files get copied into the container and must be readable by the keycloak user
  chmod 644 "$target".{key,crt,p12,jks}
}

create_certs ../src/main/resources/tls changeit
create_certs ../src/test/resources/keycloak keycloak
