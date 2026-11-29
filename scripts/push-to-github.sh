#!/usr/bin/env bash
set -euo pipefail

# Creates a new GitHub repository for RonRemote, pushes the complete Java Android Studio project,
# and triggers the GitHub Actions APK Release workflow.
# Prerequisites: GitHub CLI (`gh auth login`) and `git`.

REPO_NAME="${1:-RonRemote}"
VISIBILITY="${2:---public}" # Pass --private for a private repository

if ! command -v gh >/dev/null 2>&1; then
  echo "Error: GitHub CLI (gh) is not installed. Install from https://cli.github.com/"
  exit 1
fi

if ! gh auth status >/dev/null 2>&1; then
  echo "Error: Not logged into GitHub CLI. Run: gh auth login"
  exit 1
fi

git init -b main
git add .
git commit -m "Initial RonRemote Android Java project with APK release workflow"

gh repo create "$REPO_NAME" "$VISIBILITY" --source=. --remote=origin --push

git tag -a v1.0.0 -m "RonRemote v1.0.0 initial APK release"
git push origin v1.0.0

echo "Repository created and v1.0.0 tag pushed. GitHub Actions is assembling and publishing the APKs."
