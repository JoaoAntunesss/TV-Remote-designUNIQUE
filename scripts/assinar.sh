#!/usr/bin/env bash
# assinar.sh <apk>: passa o APK da chave antiga (que está neste repositório) para a chave nova (só nos segredos do GitHub).
# Android 9 ou mais recente usa a chave nova; os mais antigos não sabem trocar de chave e continuam com a antiga.
# Sem os segredos (ramos de teste) o APK fica como está; com "exigir" pára, para nunca publicar com a chave antiga.
set -euo pipefail
APK="$1"; ANTIGA="$2"; SENHA_ANTIGA="$3"; MODO="${4:-}"
if [ -z "${CHAVE_NOVA:-}" ]; then
  [ "$MODO" = exigir ] && { echo "::error::Faltam os segredos CHAVE_NOVA, CHAVE_SENHA e CHAVE_PASSAGEM"; exit 1; }
  echo "Sem a chave nova: fica assinado com a antiga (só para testes)"; exit 0
fi
AS=$(ls "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)
limpo() { printf %s "$1" | tr -d '\r\n '; }   # o Windows pode juntar uma mudança de linha
CHAVE_SENHA=$(limpo "$CHAVE_SENHA"); export CHAVE_SENHA
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; umask 077
limpo "$CHAVE_NOVA" | base64 -d > "$T/nova.p12"
limpo "$CHAVE_PASSAGEM" | base64 -d > "$T/passagem.bin"
"$AS" sign --out "$T/pronto.apk" --lineage "$T/passagem.bin" --rotation-min-sdk-version 28 --v4-signing-enabled false \
  --ks "$ANTIGA" --ks-pass "pass:$SENHA_ANTIGA" --next-signer --ks "$T/nova.p12" --ks-pass env:CHAVE_SENHA "$APK"
"$AS" verify --min-sdk-version 28 "$T/pronto.apk"
cp "$T/pronto.apk" "$APK"; echo "Assinado com a chave nova"
