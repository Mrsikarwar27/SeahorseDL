#!/usr/bin/env bash
set -euo pipefail

# Checks staged files for sensitive filenames and secret patterns.
staged_files=$(git diff --cached --name-only --diff-filter=ACMR)

if [[ -z "$staged_files" ]]; then
    exit 0
fi

blocked_files=()
while IFS= read -r file; do
    case "$file" in
        *.jks|*.keystore|*.p12|*.pem|*.key|*.secret|*.cookies|*.apk|*.aab)
            blocked_files+=("$file")
            ;;
        keystore.properties|*/keystore.properties|signing.properties|*/signing.properties|local.properties|*/local.properties|.env|.env.*|*/.env|*/.env.*|google-services.json|*/google-services.json|cookies.txt|*/cookies.txt)
            blocked_files+=("$file")
            ;;
    esac
done <<< "$staged_files"

if [[ ${#blocked_files[@]} -gt 0 ]]; then
    echo "ERROR: Blocked sensitive or build artifact file(s) staged for commit:"
    printf '  - %s\n' "${blocked_files[@]}"
    echo "Untrack them with: git reset HEAD <file>"
    exit 1
fi

# Check staged diff additions for secret patterns (skip this script itself).
secret_pattern='(storePassword=|keyPassword=|ghp_[A-Za-z0-9_]{10,}|github_pat_[A-Za-z0-9_]{10,})'
matches=$(git diff --cached -U0 -- . ':!check-secrets.sh' | grep -E '^\+[^+]' | grep -E "$secret_pattern" || true)

if [[ -z "$matches" ]]; then
    exit 0
fi

echo "ERROR: Potential secret detected in staged changes:"
echo "$matches"
echo "Remove the secret or move it to keystore.properties / local.properties."
exit 1
