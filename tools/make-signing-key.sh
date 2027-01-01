#!/usr/bin/env bash
# Run once: makes the key that signs this fork's releases and stores it as
# secrets of the GitHub repository. Needs keytool (any JDK) and gh, logged in.
#
# Keep the folder it prints. Android only installs an update that is signed
# with the same key, and GitHub never gives a secret back.
set -euo pipefail
repo="${1:-AnalogEnby/yume}"
dir="${XDG_DATA_HOME:-$HOME/.local/share}/yume-signing"

command -v keytool >/dev/null || { echo "keytool is missing (install a JDK)."; exit 1; }
command -v gh >/dev/null || { echo "gh is missing (install github-cli)."; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "gh is not logged in: run gh auth login."; exit 1; }

umask 077
mkdir -p "$dir"
if [ ! -f "$dir/yume.jks" ]; then
  head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' > "$dir/password"
  # An interrupted run must not leave a key that looks finished.
  rm -f "$dir/new.jks"
  keytool -genkeypair -keystore "$dir/new.jks" -alias yume -keyalg RSA -keysize 4096 -validity 20000 \
    -dname "CN=Yume Fork" -storepass:file "$dir/password" -keypass:file "$dir/password"
  mv "$dir/new.jks" "$dir/yume.jks"
fi
base64 -w0 "$dir/yume.jks" | gh secret set SIGNING_KEY_BASE64 --repo "$repo"
gh secret set SIGNING_PASSWORD --repo "$repo" < "$dir/password"
echo "Done. Back up this folder: $dir"
