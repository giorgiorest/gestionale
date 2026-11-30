#!/usr/bin/env bash
# Pubblica l'APK firmato nel bucket dei rilasci (ADR 0024).
# Uso: pubblica-apk-s3.sh <cartella APK> <commit>
#
# Carica prima il file (releases/android/civilbeefy-<commit>.apk) e solo dopo il manifest
# releases/android/latest.json: il manifest non punta mai a un file che non c'è ancora.
# Variabili: S3_RELEASES_BUCKET, S3_RELEASES_ACCESS_KEY, S3_RELEASES_SECRET_KEY, S3_ENDPOINT,
# S3_REGION. Non stampa mai le chiavi.
set -euo pipefail

src="$1"
commit="$2"

: "${S3_RELEASES_BUCKET:?manca il secret S3_RELEASES_BUCKET}"
: "${S3_RELEASES_ACCESS_KEY:?manca il secret S3_RELEASES_ACCESS_KEY}"
: "${S3_RELEASES_SECRET_KEY:?manca il secret S3_RELEASES_SECRET_KEY}"

apk=$(find "$src" -type f -name '*.apk' ! -name '*-unsigned.apk' -print -quit)
if [ -z "$apk" ]; then
  echo "::error::Nessun APK firmato in $src" >&2
  exit 1
fi

version=$(jq -r .version apps/desktop/src-tauri/tauri.conf.json)
file="civilbeefy-${commit}.apk"
size=$(wc -c < "$apk" | tr -d ' ')
sha=$(sha256sum "$apk" | cut -d ' ' -f 1)

# Chiavi della sola scrittura nei rilasci, mai quelle del server. R2 e gli altri archivi
# compatibili S3 non vogliono i checksum aggiuntivi dell'AWS CLI recente.
export AWS_ACCESS_KEY_ID="$S3_RELEASES_ACCESS_KEY"
export AWS_SECRET_ACCESS_KEY="$S3_RELEASES_SECRET_KEY"
export AWS_DEFAULT_REGION="${S3_REGION:-auto}"
export AWS_REQUEST_CHECKSUM_CALCULATION=when_required
export AWS_RESPONSE_CHECKSUM_VALIDATION=when_required
endpoint=()
if [ -n "${S3_ENDPOINT:-}" ]; then
  endpoint=(--endpoint-url "$S3_ENDPOINT")
fi

aws s3api put-object "${endpoint[@]}" --bucket "$S3_RELEASES_BUCKET" \
  --key "releases/android/$file" --body "$apk" \
  --content-type application/vnd.android.package-archive > /dev/null

manifest=$(mktemp)
jq -n --arg version "$version" --arg commit "$commit" --arg date "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  --arg file "$file" --argjson size "$size" --arg sha "$sha" \
  '{version: $version, commit: $commit, date: $date, file: $file, size: $size, sha256: $sha}' > "$manifest"
aws s3api put-object "${endpoint[@]}" --bucket "$S3_RELEASES_BUCKET" \
  --key releases/android/latest.json --body "$manifest" \
  --content-type application/json --cache-control no-cache > /dev/null

echo "APK $file ($size byte, versione $version) pubblicato nel bucket dei rilasci."
