#!/bin/sh
# One-time per clone: enable the AI-policy hooks.
cd "$(git rev-parse --show-toplevel)" || exit 1
git config core.hooksPath .githooks
echo "hooks enabled (core.hooksPath=.githooks)"
