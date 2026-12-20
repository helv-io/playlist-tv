#!/bin/sh
# Build a webOS ipk without the LG SDK. The package is an ar archive of
# debian-binary, control.tar.gz, and data.tar.gz.
#
# Layout (package format 2): the web app under usr/palm/applications, the
# setup service under usr/palm/services, and packageinfo.json listing both so
# Luna registers the service name. dev/install does not run postinst; run the
# service's elevate-service once after installing.
set -eu
cd "$(dirname "$0")"
ID=$(python3 -c 'import json; print(json.load(open("appinfo.json"))["id"])')
VERSION=$(python3 -c 'import json; print(json.load(open("appinfo.json"))["version"])')
VENDOR=$(python3 -c 'import json; print(json.load(open("appinfo.json"))["vendor"])')
TITLE=$(python3 -c 'import json; print(json.load(open("appinfo.json"))["title"])')
SVC="$ID.service"
STAGE=$(mktemp -d)
cleanup() { rm -rf "$STAGE"; }
trap cleanup EXIT
APP="$STAGE/data/usr/palm/applications/$ID"
SVCDIR="$STAGE/data/usr/palm/services/$SVC"
PKG="$STAGE/data/usr/palm/packages/$ID"
mkdir -p "$STAGE/ctrl" "$APP" "$SVCDIR/phone" "$PKG"
cp appinfo.json index.html styles.css icon.png largeIcon.png splash.png "$APP/"
cp -R js lib "$APP/"
# The QR encoder and the phone page live in shared/ so both apps use one copy.
cp ../shared/qr.js "$APP/js/qr.js"
cp ../shared/settings.json ../shared/theme.json ../shared/layouts.json "$APP/"
cp ../shared/grids.js "$APP/js/grids.js"
mkdir -p "$APP/phone"
cp ../shared/phone/index.html ../shared/phone/phone.css ../shared/phone/phone.js "$APP/phone/"
# The service runs from its own directory (jailed or elevated), so it carries
# its own copies of the shared files it reads.
cp "services/$SVC/package.json" "services/$SVC/services.json" "services/$SVC/service.js" "$SVCDIR/"
cp "services/$SVC/elevate-service" "$SVCDIR/"
chmod 755 "$SVCDIR/elevate-service"
cp ../shared/setup-server.js ../shared/channels.js ../shared/grids.js ../shared/settings.json ../shared/theme.json ../shared/layouts.json "$SVCDIR/"
cp ../shared/phone/index.html ../shared/phone/phone.css ../shared/phone/phone.js "$SVCDIR/phone/"
cat > "$PKG/packageinfo.json" << JSON
{
  "id": "$ID",
  "version": "$VERSION",
  "app": "$ID",
  "services": [
    "$SVC"
  ],
  "loc_name": "$TITLE",
  "vendor": "$VENDOR",
  "package_format_version": 2
}
JSON
cat > "$STAGE/ctrl/control" << CTL
Package: $ID
Version: $VERSION
Section: misc
Priority: optional
Architecture: all
Maintainer: $VENDOR
Description: $TITLE
webOS-Package-Format-Version: 2
webOS-Packager-Version: 1.0.0
CTL
cp postinst "$STAGE/ctrl/postinst"
chmod 755 "$STAGE/ctrl/postinst"
tar -C "$STAGE/ctrl" -czf "$STAGE/control.tar.gz" control postinst
tar -C "$STAGE/data" -czf "$STAGE/data.tar.gz" usr
printf '2.0\n' > "$STAGE/debian-binary"
OUT="dist/${ID}_${VERSION}_all.ipk"
mkdir -p dist
rm -f "$OUT"
ar r "$OUT" "$STAGE/debian-binary" "$STAGE/control.tar.gz" "$STAGE/data.tar.gz"
echo "$OUT"
