#!/usr/bin/env bash
# Generate an SSH key pair for GitHub Actions to deploy to the acceptance VPS.
# Run this ONCE on the VPS as root:
#
#   bash dev/deployment/setup-acpt-deploy-key.sh
#
# It creates the key pair, installs the public key for root SSH, and prints the private key
# to paste into the GitHub secret ACPT_VPS_SSH_KEY. The private key is then deleted from the
# server (only the public key stays in authorized_keys).
set -euo pipefail

key_file="/root/.ssh/github-actions-deploy"

if [[ -f "$key_file" || -f "$key_file.pub" ]]; then
  echo "Key already exists at $key_file. Remove it first if you want to regenerate." >&2
  exit 1
fi

mkdir -p /root/.ssh
chmod 700 /root/.ssh

ssh-keygen -t ed25519 -C "github-actions-deploy-acpt" -f "$key_file" -N ""

cat "$key_file.pub" >> /root/.ssh/authorized_keys
chmod 600 /root/.ssh/authorized_keys

echo ""
echo "===== COPY THE PRIVATE KEY BELOW INTO GITHUB SECRET: ACPT_VPS_SSH_KEY ====="
echo ""
cat "$key_file"
echo ""
echo "===== END OF PRIVATE KEY ====="
echo ""

rm -f "$key_file"
echo "Private key deleted from server. The public key is in /root/.ssh/authorized_keys."
echo ""
echo "GitHub secrets to set at https://github.com/dkoller/OpenClub/settings/secrets/actions:"
echo "  ACPT_VPS_HOST     = $(curl -4 -fsS --max-time 10 https://api.ipify.org 2>/dev/null || echo '<this server IP>')"
echo "  ACPT_VPS_SSH_KEY  = (the private key printed above)"
